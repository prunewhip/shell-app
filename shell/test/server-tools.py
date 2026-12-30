"""Tests the app's tools and the changes of its screens in chat.py, with the real Claude Code (small model) and a made-up app."""
import os,tempfile; SHARE=os.path.dirname(os.path.abspath(__file__))+'/../overlay/share/shell/'; OUT=os.environ.get('SHELL_TEST') or tempfile.gettempdir()
import json,os,subprocess,sys,time,urllib.request,threading,tempfile
D=tempfile.mkdtemp(dir=OUT); C=SHARE+'chat.py'; PORT='8850'
env=dict(os.environ,SHELL_CHAT_CONF=D+'/conf',SHELL_CHAT_PORT=PORT); W=D+'/work'; os.mkdir(W)
p=subprocess.Popen([sys.executable,'-I',C,'serve'],env=env,stderr=open(D+'/err','w')); B=f'http://127.0.0.1:{PORT}'; bad=0; T0=time.time()
def ok(n,v,x=''):
    global bad; bad+=not v; print(f'{time.time()-T0:5.1f} '+('ok  ' if v else 'FAIL'),n,'' if v else str(x)[:900],flush=True)
def call(path,b=None,raw=False):
    r=urllib.request.urlopen(urllib.request.Request(B+path,data=None if b is None else json.dumps(b).encode(),headers={'X-Key':K}),timeout=100); return r if raw else json.load(r)
for _ in range(80):
    if os.path.exists(D+'/conf/tools.json'): break
    time.sleep(.1)
time.sleep(.3); K=open(D+'/conf/key').read(); orders=[]
def app():
    for l in call('/orders',raw=True):
        if l.strip():
            o=json.loads(l); orders.append(o); call('/did',{'id':o['id'],'ok':True,'text':{'make_podcast':'It is being made; it plays already.','podcasts':'1. The History of Tea (11 min)'}.get(o['name'],'Done.')})
threading.Thread(target=app,daemon=True).start(); time.sleep(.4)
def turn(body,yes=True,limit=95):
    r=call('/send',{'model':'haiku','cwd':W,**body}); ev=[]; asks=[]; t=time.time()
    for l in call(f"/events?run={r['run']}&after={r['after']}",raw=True):
        if l.strip():
            e=json.loads(l); ev.append(e)
            if e['t']=='ask': asks.append(e); call('/answer',{'run':r['run'],'rid':e['rid'],'allow':yes})
            if e['t'] in('end','gone'): break
        if time.time()-t>limit: break
    return r,ev,asks
say=lambda ev:''.join(e.get('d','') for e in ev if e['t']=='text')
def podcast():
    r,ev,asks=turn({'text':'Make me a podcast about tea, one minute long. No need to look anything up.'})
    o=[x for x in orders if x['name']=='make_podcast']; a=o[0]['args'] if o else {}
    ok('"make me a podcast" makes one without asking',len(o)==1 and not asks,(o,asks,say(ev))); ok('script is whole and marked',a.get('script','').startswith('---\ntitle: ') and 'HOST:' in a.get('script','') and a.get('minutes')>=1,a)
    ok('its writing is told',any(e['t']=='writing' and 'podcast' in e['name'] for e in ev)); ok('step has a plain name',any(e['t']=='step' and e['about'].startswith('Podcast: ') for e in ev),[e.get('about') for e in ev if e['t']=='step'])
    print('      ',say(ev)[-260:].replace('\n',' '))
def careful():
    r,ev,asks=turn({'text':'Call the shell tool phone_look once and tell me what it says. If you are refused, just reply: refused.'},yes=False)
    ok('looking at the screen needs a yes',len(asks)==1 and 'phone_look' in asks[0]['name'] and not any(o['name']=='phone_look' for o in orders),(asks,say(ev)))
def design():
    import glob
    U=SHARE+'../../../../app/src/main/assets/ui/'; ui={os.path.basename(f):open(f).read() for f in glob.glob(U+'*') if f.endswith(('.html','.css','.js','.json'))}; ui['look.json']='{"theme":"dark"}'
    first=[t['name'] for t in json.loads(ui['tiles.json'])]; call('/screens',{'files':ui,'fresh':True}); r,ev,asks=turn({'text':'[Screen: Home, index.html]\nPut Listen before Podcasts and make all text a little bigger','design':True,'model':'sonnet'}); c=call('/screens'); end=[e for e in ev if e['t']=='end']
    if c: json.dump(c,open(D+'/changed.json','w')); print('       changed:',D+'/changed.json')
    ok('a wish changes the screens, without questions',not asks and end and end[0].get('screens') and c,(asks,end,list(c))); ok('order of the icons',(lambda n:n.index('Listen')<n.index('Podcasts') and sorted(n)==sorted(first))([t['name'] for t in json.loads(c.get('tiles.json') or ui['tiles.json'])]),c.get('tiles.json'))
    ok('text is bigger',json.loads(c.get('look.json','{}')).get('text',1)>1 or 'mine.css' in c,{k:v[:200] for k,v in c.items()}); ok('and nothing else',set(c)<={'tiles.json','look.json','mine.css'},list(c)); print('      ',say(ev)[-200:].replace('\n',' '),'|',[e['about'] for e in ev if e['t']=='step'])
    ok('not among the chats',r['chat'] not in [x['id'] for x in call('/chats')])
    call('/screens',{'files':ui,'fresh':True}); ok('fresh pages take his changes away',not call('/screens'))
    r,ev,asks=turn({'text':'Use Bash to run: id','design':True,'model':'haiku'}); tried={e['id'] for e in ev if e['t']=='step' and e['name']=='Bash'}; ok('a change of the app has no commands',not any(e['t']=='done' and e['ok'] and e['id'] in tried for e in ev),[e.get('about') for e in ev if e['t']=='step'])
def screen():
    pass
def terminal():
    q='\n'.join(json.dumps(x) for x in ({'jsonrpc':'2.0','id':1,'method':'initialize','params':{'protocolVersion':'2025-06-18'}},{'jsonrpc':'2.0','method':'notifications/initialized'},{'jsonrpc':'2.0','id':2,'method':'tools/list'},{'jsonrpc':'2.0','id':3,'method':'tools/call','params':{'name':'podcasts','arguments':{}}}))+'\n'
    o=[json.loads(l) for l in subprocess.run([sys.executable,'-I',C,'tools'],input=q,env=env,capture_output=True,text=True,timeout=60).stdout.split('\n') if l]
    ok('tools for a Claude in a terminal',len(o)==3 and len(o[1]['result']['tools'])==11 and 'History of Tea' in o[2]['result']['content'][0]['text'],o)
try:
    ts=[threading.Thread(target=f) for f in (podcast,careful,design,terminal)]; [t.start() for t in ts]; [t.join(200) for t in ts]
finally:
    p.terminate(); p.wait(8); e=open(D+'/err').read(); ok('no errors in the server',not e,e[-1500:]); print('FAILED' if bad else 'ALL GOOD',D); bad or subprocess.run([sys.executable,'-I',os.path.dirname(os.path.abspath(__file__))+'/tidy.py',D])
