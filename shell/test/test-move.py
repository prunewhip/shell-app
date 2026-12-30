"""Moves made-up Ubuntus with move.py: whole, cut off at many points, paused, with odd names and modes."""
import os,socket,tempfile; SHARE=os.path.dirname(os.path.abspath(__file__))+'/../overlay/share/shell/'; OUT=os.environ.get('SHELL_TEST') or tempfile.gettempdir()
import hashlib,json,os,random,shutil,signal,stat,subprocess,sys,tempfile,time,threading
M=SHARE+'move.py'; S=OUT; bad=0; T0=time.time(); OLD='/data/data/com.termux/files/'; NEW='/data/data/home.shell/files/'; BOX='usr/var/lib/proot-distro/containers/ubuntu'
def ok(n,v,x=''):
    global bad; bad+=not v; print(f'{time.time()-T0:5.1f} '+('ok  ' if v else 'FAIL'),n,'' if v else str(x)[:700],flush=True)
def make(D,seed,n):
    r=random.Random(seed); a=D+'/old'; R=f'{a}/{BOX}/rootfs'; os.makedirs(R+'/root/.config/shell-chat'); os.makedirs(R+'/usr/bin'); os.makedirs(a+'/home/.ssh'); open(R+'/root/.config/shell-chat/key','w').write('k'*40); open(a+'/home/notes.txt','w').write('my notes'); open(f'{a}/{BOX}/manifest.json','w').write('{}')
    dirs=[R+'/root',R+'/usr/bin']
    for i in range(n//12): d=r.choice(dirs)+'/'+r.choice(['proj','a b','ü','x\udcff','.git','-n'])+str(i); os.mkdir(d); dirs.append(d)
    for i in range(n):
        p=r.choice(dirs)+'/'+r.choice(['f','ö ','.h','q"\'','n\nl','\udcfe'])+str(i); k=r.random()
        if k<.08: os.symlink(r.choice([OLD+BOX+'/rootfs/hard/perl0001','/usr/bin/x','../y','/nowhere\udcff']),p); os.utime(p,ns=(10**18+i,10**18+i),follow_symlinks=False); continue
        with open(p,'wb') as f: f.write(r.randbytes(r.choice([0,1,900,5000,70000]) if k<.985 else 3_000_000))
        os.chmod(p,r.choice([0o644,0o755,0o600,0o4755,0o400])); os.utime(p,ns=(10**18+i*7,10**18+i*7))
    with open(R+'/root/holes','wb') as f: f.write(b'x'*10); f.seek(9_000_000); f.write(b'y'); f.truncate(12_000_000)
    os.chmod(dirs[-1],0o555); os.chmod(dirs[-2],0o1777); [os.utime(d,ns=(10**18+5,10**18+5)) for d in dirs[2:]]
    return a
def tree(root):
    out={}
    for p,ds,fs in os.walk(root):
        for x in ds+fs+['']:
            q=os.path.join(p,x) if x else p; s=os.lstat(q); k=os.path.relpath(q,root); t=s.st_mtime_ns
            if stat.S_ISLNK(s.st_mode): out[k]=('l',os.readlink(q).replace(OLD,NEW),t)
            elif stat.S_ISDIR(s.st_mode): out[k]=('d',s.st_mode&0o7777,t)
            else: out[k]=('f',s.st_mode&0o7777,t,s.st_size,hashlib.md5(open(q,'rb').read()).hexdigest())
    return out
def run(what,D,port): return subprocess.Popen([sys.executable,'-I',M,what],env=dict(os.environ,SHELL_MOVE_PORT=str(port),SHELL_MOVE_FROM=D+'/old/',SHELL_MOVE_TO=D+'/new/'),stdin=subprocess.DEVNULL,stdout=open(D+'/'+what,'a'),stderr=subprocess.STDOUT,start_new_session=True)
def new(D,k='k'*40): os.makedirs(D+'/new/home/.config/shell-chat'); open(D+'/new/home/.config/shell-chat/key','w').write(k)
def same(n,D,want,home):
    got=tree(D+'/new/'+BOX); no={'.'} # its own time changes with the marker
    diff=[(k,want.get(k),got.get(k)) for k in sorted(set(want)|set(got),key=repr) if k not in no and want.get(k)!=got.get(k)]
    ok(n+': all here, the same in every way',not diff,(len(diff),diff[:3])); left=[p for p,d,f in os.walk(D+'/old/'+BOX) for x in f]; ok(n+': gone there, the home folder is a copy',not left and tree(D+'/old/home')==home and tree(D+'/new/home/from-termux').keys()==home.keys(),left[:3]); ok(n+': no marker, no rests',not os.path.exists(f'{D}/new/{BOX}/.moving') and not any('.moving~' in f for p,d,f in os.walk(D+'/new')) and (not os.path.exists(D+'/old/usr/var/shell-move-key') or 'Nothing is left' in open(D+'/give').read()))
def whole(port):
    D=tempfile.mkdtemp(dir=S); a=make(D,1,1000); new(D); want=tree(a+'/'+BOX); home=tree(a+'/home'); t=time.time(); g=run('give',D,port); time.sleep(.6); k=run('take',D,port); r=(k.wait(50),g.wait(50)); print(f'       {len(want)} things in {time.time()-t:.1f} s'); ok('whole: both ended well',r==(0,0),(r,open(D+'/take').read()[-500:],open(D+'/give').read()[-500:])); same('whole',D,want,home); shutil.rmtree(D,onerror=lambda f,p,e:(os.chmod(os.path.dirname(p),0o700),os.chmod(p,0o700),f(p)))
def cut(port,seed):
    D=tempfile.mkdtemp(dir=S); a=make(D,seed,1000); new(D); want=tree(a+'/'+BOX); home=tree(a+'/home'); r=random.Random(seed); cuts=0; g=k=None; end=time.time()+48; whole=lambda: os.path.isdir(f'{D}/new/{BOX}/rootfs/usr') and not os.path.exists(f'{D}/new/{BOX}/.moving')
    while time.time()<end and not whole(): # once it is all here, the other side only clears up
        if g is None or g.poll() is not None: g=run('give',D,port)
        if k is None or k.poll() is not None: k=run('take',D,port)
        time.sleep(r.uniform(.3,.75))
        if cuts<9:
            x=r.choice([g,k]); 
            if x.poll() is None: x.send_signal(r.choice([signal.SIGKILL,signal.SIGKILL,signal.SIGTERM])); x.wait(60); cuts+=1
            # nothing may be in neither place
            here={os.path.relpath(os.path.join(p,f),D+'/new/'+BOX) for p,d,fs in os.walk(D+'/new/'+BOX) for f in fs}; there={os.path.relpath(os.path.join(p,f),a+'/'+BOX) for p,d,fs in os.walk(a+'/'+BOX) for f in fs}; lost=[x for x,v in want.items() if v[0]!='d' and x not in here and x not in there and not os.path.islink(D+'/new/'+BOX+'/'+x) and not os.path.islink(a+'/'+BOX+'/'+x)]
            if lost: ok(f'cut {cuts}: nothing lost',False,lost[:4]); break
    if g.poll(): g=run('give',D,port) # it was cut off while it cleared up
    try: k.wait(30); g.wait(30)
    except subprocess.TimeoutExpired: pass
    ok(f'cut off {cuts} times: nobody sees a traceback','Traceback' not in open(D+'/give').read()+open(D+'/take').read(),open(D+'/give').read()[-600:]); ok(f'cut off {cuts} times: it ends',(g.poll()==0 or 'nothing to move' in open(D+'/give').read()) and k.poll() is not None and whole(),(g.poll(),k.poll(),open(D+'/take').read()[-400:],open(D+'/give').read()[-400:])); same(f'cut ({seed})',D,want,home); [x.kill() for x in (g,k) if x.poll() is None]; shutil.rmtree(D,onerror=lambda f,p,e:(os.chmod(os.path.dirname(p),0o700),os.chmod(p,0o700),f(p)))
def strangers(port):
    D=tempfile.mkdtemp(dir=S); a=make(D,5,60); new(D,'another key'); n=sum(len(f) for _,_,f in os.walk(a)); g=run('give',D,port); k=run('take',D,port); time.sleep(3); ok('another key: nothing goes over, nothing goes away',sum(len(f) for _,_,f in os.walk(a))==n+1 and not os.path.isdir(f'{D}/new/{BOX}/rootfs'),os.listdir(D+'/new')); g.kill(); k.kill()
    os.makedirs(f'{D}/new/{BOX}/rootfs/usr'); k=run('take',D,free()); ok('an Ubuntu that is there stays as it is',k.wait(9)==1 and 'already' in open(D+'/take').read(),open(D+'/take').read()[-300:]); shutil.rmtree(D,onerror=lambda f,p,e:(os.chmod(os.path.dirname(p),0o700),os.chmod(p,0o700),f(p)))
def closed(port): # "Done" in Shell, Termux closed at once, and `chats move` typed there again
    D=tempfile.mkdtemp(dir=S); a=make(D,7,30); new(D); g=run('give',D,port); k=run('take',D,port); k.wait(30); g.wait(20); os.makedirs(f'{a}/{BOX}/rootfs/x/y'); open(a+'/usr/var/shell-move-key','w').write('k'*40); g=run('give',D,port); ok('nothing left there: it says so and ends',g.wait(9)==0 and 'Nothing is left here' in open(D+'/give').read(),open(D+'/give').read()[-500:])
    open(f'{a}/{BOX}/rootfs/x/late','w').write('1'); g=run('give',D,port); time.sleep(2.5); ok('something left there: it waits for Shell',g.poll() is None,open(D+'/give').read()[-300:]); g.kill(); shutil.rmtree(D,onerror=lambda f,p,e:(os.chmod(os.path.dirname(p),0o700),os.chmod(p,0o700),f(p)))
def free():
    with socket.socket() as x: x.bind(('127.0.0.1',0)); return x.getsockname()[1]
def safe(f,*a):
    try: f(*a)
    except Exception as e: ok('CRASH '+f.__name__,False,repr(e))
ts=[threading.Thread(target=safe,args=x) for x in ((whole,free()),(cut,free(),2),(cut,free(),3),(strangers,free()),(closed,free()))]; [t.start() for t in ts]; [t.join() for t in ts]; print('FAILED' if bad else 'ALL GOOD')
