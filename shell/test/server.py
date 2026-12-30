"""Tests chat.py against the real Claude Code (small model), with its own settings folder and port."""
import os,tempfile; SHARE=os.path.dirname(os.path.abspath(__file__))+'/../overlay/share/shell/'; OUT=os.environ.get('SHELL_TEST') or tempfile.gettempdir()
import json,os,subprocess,sys,time,urllib.request,urllib.error,threading,hmac,hashlib,tempfile,sqlite3
D=tempfile.mkdtemp(dir=OUT); C=SHARE+'chat.py'; PORT='8849'
env=dict(os.environ,SHELL_CHAT_CONF=D+'/conf',SHELL_CHAT_PORT=PORT,SHELL_CHAT_IDLE='4',SHELL_CHAT_GONE='6'); W=D+'/work'; os.mkdir(W)
p=subprocess.Popen([sys.executable,'-I',C,'serve'],env=env,stderr=open(D+'/err','w')); B=f'http://127.0.0.1:{PORT}'
bad=0
def ok(n,v,x=''):
    global bad; bad+=not v; print('ok  ' if v else 'FAIL',n,'' if v else x,flush=True)
def call(path,b=None,key=None,host=None,raw=False):
    r=urllib.request.Request(B+path,data=None if b is None else json.dumps(b).encode(),headers={'X-Key':K if key is None else key,**({'Host':host} if host else {})})
    try: r=urllib.request.urlopen(r,timeout=70); return (r.status,r if raw else json.load(r))
    except urllib.error.HTTPError as e: return e.code,json.load(e)
def follow(run,after,until,do=None,limit=60):
    ev=[];t=time.time();r=call(f'/events?run={run}&after={after}',raw=True)[1]
    for l in r:
        if l.strip():
            e=json.loads(l); ev.append(e)
            if do: do(e)
            if until(e): break
        if time.time()-t>limit: ev.append({'t':'TIMEOUT'}); break
    r.close(); return ev
for _ in range(50):
    if os.path.exists(D+'/conf/key'): break
    time.sleep(.1)
time.sleep(.5); K=open(D+'/conf/key').read()
try:
    ok('no key refused',call('/chats',key='x')[0]==403); ok('other host name refused',call('/chats',host='evil.example')[0]==403)
    n='ab'*16; ok('server proves itself',call('/hello?n='+n,key='')[1].get('proof')==hmac.new(K.encode(),f'shell-chat {n}'.encode(),hashlib.sha256).hexdigest())
    ok('no code, no key',call('/pair',{'code':'000000'},key='')[0]==403)
    code=subprocess.run([sys.executable,'-I',C,'link'],env=env,capture_output=True,text=True).stdout.split(':')[1].split('(')[0].replace(' ','')
    ok('wrong code refused',call('/pair',{'code':'x'},key='')[0]==403); ok('code gives the key',call('/pair',{'code':code},key='')[1].get('key')==K); ok('code works once',call('/pair',{'code':code},key='')[0]==403)
    ok('odd ids refused',call('/chat?id=../../etc/passwd')[0]==404 and call('/chat?id=')[0]==404)
    M={'model':'haiku','cwd':W}
    def ask_edit():
        s,r=call('/send',{**M,'text':f'Use the Write tool to create {W}/a.txt containing hi. Then reply with exactly: finished'}); asks=[]
        def do(e):
            if e['t']=='ask': asks.append(e); call('/answer',{'run':r['run'],'rid':e['rid'],'allow':True})
        ev=follow(r['run'],r['after'],lambda e:e['t'] in('end','gone'),do); return r,ev,asks
    def deny():
        s,r=call('/send',{**M,'text':f'Use the Write tool once to create {W}/b.txt containing hi. If refused, do not retry; reply with exactly: refused'})
        ev=follow(r['run'],r['after'],lambda e:e['t'] in('end','gone'),lambda e:e['t']=='ask' and call('/answer',{'run':r['run'],'rid':e['rid'],'allow':False})); return r,ev
    def stop():
        s,r=call('/send',{**M,'text':'Count from 1 to 400 in words, one per line.'}); sent=[]
        def do(e):
            if e['t']=='text' and not sent: sent.append(1); call('/stop',{'run':r['run']})
        ev=follow(r['run'],r['after'],lambda e:e['t'] in('end','gone'),do); s,r2=call('/send',{**M,'chat':r['chat'],'text':'Reply with exactly: still here'}); ev2=follow(r2['run'],r2['after'],lambda e:e['t'] in('end','gone')); return ev,ev2,r,r2
    def meanwhile():
        s,r=call('/send',{**M,'text':'Write the numbers 1 to 60 in words, one per line.'}); sent=[]; ends=[]
        def do(e):
            if e['t']=='text' and not sent: sent.append(call('/send',{**M,'chat':r['chat'],'text':'Then reply with exactly: second'}))
            if e['t']=='end': ends.append(e)
        got=[]
        ev=follow(r['run'],r['after'],lambda e:(got.append(e.get('d','')) or 'second' in ''.join(got).lower()) and e['t']=='end',do); return ev,sent,ends,r
    def question():
        s,r=call('/send',{**M,'text':'Use the AskUserQuestion tool to ask me one question, "Tea or coffee?", header Drink, with options Tea and Coffee. Then reply with exactly my choice.'}); q=[]
        def do(e):
            if e['t']=='ask': q.append(e); call('/answer',{'run':r['run'],'rid':e['rid'],'allow':True,'answers':{e['questions'][0]['question']:'Coffee'} if e.get('questions') else None})
        return follow(r['run'],r['after'],lambda e:e['t'] in('end','gone'),do),q
    def background():
        s,r=call('/send',{**M,'text':'Run `sleep 9; echo woke` with the Bash tool with run_in_background true, then reply with exactly: started. When it has finished reply with exactly: finished.'}); got=[]
        def do(e):
            if e['t']=='ask': call('/answer',{'run':r['run'],'rid':e['rid'],'allow':True})
        return follow(r['run'],r['after'],lambda e:(got.append(e.get('d','')) or 'finished' in ''.join(got).lower()) and e['t']=='end',do,40)
    out={}; th=[threading.Thread(target=lambda f=f:out.__setitem__(f.__name__,f())) for f in (ask_edit,deny,stop,meanwhile,question,background)]
    [t.start() for t in th]; [t.join() for t in th]
    said=lambda ev:''.join(e['d'] for e in ev if e['t']=='text')
    kinds=lambda ev:[e['t'] for e in ev if e['t']!='text']
    r,ev,asks=out['ask_edit']; ok('asked before writing',len(asks)==1 and asks[0]['about'].startswith('Wrote a.txt'),asks); ok('allowed: written, answered',os.path.exists(W+'/a.txt') and 'finished' in said(ev),kinds(ev)); ok('step has its result',any(e['t']=='done' and e['ok'] for e in ev))
    d,dv=out['deny']; ok('refused: not written',not os.path.exists(W+'/b.txt') and 'refused' in said(dv).lower(),said(dv))
    a,b,r1,r2=out['stop']; ok('stop ends the turn',a[-1]['t']=='end' and a[-1].get('stopped') and len(said(a))<6000,a[-1]); ok('same Claude goes on after stop',r1['run']==r2['run'] and 'still here' in said(b).lower(),(said(b),b[-1]))
    m,sent,ends,_=out['meanwhile']; ok('message sent meanwhile is answered','second' in said(m).lower() and m[-1]['t']=='end',(len(ends),said(m)[-80:],m[-1])); print('     ends:',len(ends))
    qv,q=out['question']; ok('question shown and answered',bool(q) and q[0].get('questions') and 'coffee' in said(qv).lower(),(kinds(qv),said(qv)))
    bg=out['background']; ok('a background job outlives the idle limit',[e['left'] for e in bg if e['t']=='tasks']==[1,0] and 'finished' in said(bg).lower(),(kinds(bg),said(bg)))
    time.sleep(1); ok('nothing left running',call('/state')[1]['running']=={},call('/state')[1])
    subprocess.run([sys.executable,'-I',C,'keep'],env=env,capture_output=True)
    c=call('/chat?id='+r['chat'])[1]; ok('chat reads back',[i['k'] for i in c['items']]==['you','step','claude'] and c['items'][1]['ok'] is True and c['run'] is None,c)
    f=call('/find?q=still%20here')[1]; ok('search finds it',any(x['chat']==r1['chat'] for x in f),len(f)); t=call(f"/text?id={r1['chat']}&around={[x for x in f if x['chat']==r1['chat']][0]['at']}")[1]; ok('opens at the place',any('still here' in i['text'].lower() for i in t['items']))
    ok('odd search is safe',call('/find?q=%22%20OR%20*%20)(')[0]==200 and call('/find?q=')[1]==[])
    s,x=call('/send',{**M,'text':'hi','chat':'00000000-0000-4000-8000-000000000000'}); ok('unknown chat refused',s==404)
    end=time.time()+40
    while p.poll() is None and time.time()<end: time.sleep(.5)
    ok('unused: Claude and the server end by themselves',p.poll()==0,p.poll())
finally:
    p.poll() is None and p.terminate(); p.wait(5); e=open(D+'/err').read(); print('server said:',e[-600:] or 'nothing')
    json.dump([out[k][0]['chat'] for k in ('ask_edit','deny') if k in out],open(D+'/made','w'))
print('FAILED' if bad else 'ALL GOOD',bad,D); bad or subprocess.run([sys.executable,'-I',os.path.dirname(os.path.abspath(__file__))+'/tidy.py',D])
