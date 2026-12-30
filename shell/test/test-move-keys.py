"""move.py take in a real terminal: what it shows, pause, go on, stop."""
import os,tempfile; SHARE=os.path.dirname(os.path.abspath(__file__))+'/../overlay/share/shell/'; OUT=os.environ.get('SHELL_TEST') or tempfile.gettempdir()
import os,pty,re,select,signal,subprocess,sys,tempfile,threading,time,shutil
M=SHARE+'move.py'; S=OUT; D=tempfile.mkdtemp(dir=S); BOX='usr/var/lib/proot-distro/containers/ubuntu'; bad=0
def ok(n,v,x=''):
    global bad; bad+=not v; print('ok  ' if v else 'FAIL',n,'' if v else str(x)[-600:],flush=True)
R=f'{D}/old/{BOX}/rootfs/root'; os.makedirs(R+'/.config/shell-chat'); os.makedirs(D+'/old/home'); open(R+'/.config/shell-chat/key','w').write('k'*40); os.makedirs(D+'/new/home/.config/shell-chat'); open(D+'/new/home/.config/shell-chat/key','w').write('k'*40)
for i in range(70): open(f'{R}/big{i:03}','wb').write(os.urandom(5_000_000))
env=dict(os.environ,SHELL_MOVE_PORT='8910',SHELL_MOVE_FROM=D+'/old/',SHELL_MOVE_TO=D+'/new/',TERM='xterm',COLUMNS='50'); seen=''
def take():
    global fd,pid,seen; seen=''; pid,fd=pty.fork()
    if pid==0: os.execvpe(sys.executable,[sys.executable,'-I',M,'take'],env)
def look(t,until=None):
    global seen; end=time.time()+t
    while time.time()<end:
        if select.select([fd],[],[],.1)[0]:
            try: seen+=os.read(fd,65536).decode('utf8','replace')
            except OSError: return True
        if until and until in seen: return True
    return not until
n=lambda: len(os.listdir(f'{D}/new/{BOX}/rootfs/root')) if os.path.isdir(f'{D}/new/{BOX}/rootfs/root') else 0
take(); ok('waits for Termux',look(8,'chats move'),seen); g=subprocess.Popen([sys.executable,'-I',M,'give'],env=env,stdin=subprocess.DEVNULL,stdout=open(D+'/give','w'),stderr=subprocess.STDOUT)
ok('shows how far it is',look(15,' GB') or look(1,'MB'),seen)
while n()<12: look(.1)
os.write(fd,b'p'); ok('p: paused',look(6,'Paused'),seen); look(.6); a=n(); look(1.2); ok('and it rests',n()==a and a<70,(a,n())); os.write(fd,b'p'); t=time.time(); [look(.1) for _ in range(90) if n()<=a]; ok(f'p: it goes on ({time.time()-t:.1f} s)',n()>a,(a,n())); os.write(fd,b'q'); ok('q: stopped, with how to go on',look(8,'move-in'),seen); os.waitpid(pid,0); a=n(); ok('what is there stays',12<a<71,a)
take(); ok('later: to the end',look(40,'Done.'),seen); os.waitpid(pid,0); g.wait(10); ok('all here',n()==71 and not os.path.exists(R),(n(),os.path.exists(R) and os.listdir(R)[:3])); ok('Termux says so too','everything is in Shell' in open(D+'/give').read(),open(D+'/give').read()); print(re.sub(r'\x1b\[[0-9;]*[A-Za-z]','',seen)[-330:]); shutil.rmtree(D); print('FAILED' if bad else 'ALL GOOD')
