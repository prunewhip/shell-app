"""Tests with the real Claude Code (small model) that Yolo asks nothing, and that Ask first does ask, also right after Yolo."""
import json,os,subprocess,sys,tempfile,threading,time,urllib.request
SHARE=os.path.dirname(os.path.abspath(__file__))+'/../overlay/share/shell/'; OUT=os.environ.get('SHELL_TEST') or tempfile.gettempdir()
D=tempfile.mkdtemp(dir=OUT); PORT='8854'; W=D+'/work'; os.mkdir(W); env=dict(os.environ,SHELL_CHAT_CONF=D+'/conf',SHELL_CHAT_PORT=PORT)
p=subprocess.Popen([sys.executable,'-I',SHARE+'chat.py','serve'],env=env,stderr=open(D+'/err','w')); B=f'http://127.0.0.1:{PORT}'; bad=0; T0=time.time()
def ok(n,v,x=''):
    global bad; bad+=not v; print(f'{time.time()-T0:5.1f} '+('ok  ' if v else 'FAIL'),n,'' if v else str(x)[:900],flush=True)
def call(path,b=None,raw=False):
    r=urllib.request.urlopen(urllib.request.Request(B+path,data=None if b is None else json.dumps(b).encode(),headers={'X-Key':K}),timeout=100); return r if raw else json.load(r)
for _ in range(80):
    if os.path.exists(D+'/conf/tools.json'): break
    time.sleep(.1)
time.sleep(.3); K=open(D+'/conf/key').read()
def turn(text,mode,chat=None):
    r=call('/send',{'model':'haiku','cwd':W,'text':text,'mode':mode,'chat':chat}); asks=[]; end=None
    for l in call(f"/events?run={r['run']}&after={r['after']}",raw=True):
        e=json.loads(l) if l.strip() else {}
        if e.get('t')=='ask': asks.append(e['name']); call('/answer',{'run':r['run'],'rid':e['rid'],'allow':False,'answers':None})
        if e.get('t') in('end','gone'): end=e; break
    return r,asks,end
made=lambda n:os.path.exists(f'{W}/{n}')
def one():
    r,asks,end=turn('Use Bash once to run exactly: touch one.txt && mkdir sub','yolo'); ok('Yolo runs a command and asks nothing',made('one.txt') and made('sub') and not asks and end and end.get('ok'),(asks,end))
    r,asks,end=turn('Use Bash once to run exactly: touch two.txt   Do not try anything else if it is refused.','default',r['chat']); ok('the same chat on Ask first asks, and a no counts','Bash' in asks and not made('two.txt'),(asks,end))
def two():
    r,asks,end=turn('Use the AskUserQuestion tool to ask me: tea or coffee? Then stop.','yolo'); ok('a question still comes to the person',asks==['AskUserQuestion'],(asks,end))
def three():
    r,asks,end=turn('Use Bash once to run exactly: touch three.txt   Do not try anything else if it is refused.','nonsense'); ok('a mode it does not know asks','Bash' in asks and not made('three.txt'),(asks,end))
T=[threading.Thread(target=f) for f in (one,two,three)]; [t.start() for t in T]; [t.join(110) for t in T]
p.terminate(); print('FAILED' if bad else 'ALL GOOD')
