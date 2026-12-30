"""Who keeps unfinished changes of the app's screens (chat.py, without a Claude)."""
import os,tempfile; SHARE=os.path.dirname(os.path.abspath(__file__))+'/../overlay/share/shell/'; OUT=os.environ.get('SHELL_TEST') or tempfile.gettempdir()
import importlib.util,os,sys,tempfile
D=tempfile.mkdtemp(dir=OUT); os.environ['SHELL_CHAT_CONF']=D; sys.dont_write_bytecode=True
f=importlib.util.spec_from_file_location('chat',SHARE+'chat.py'); m=importlib.util.module_from_spec(f); f.loader.exec_module(m); S=m.SCREENS; bad=0
def ok(n,v,x=''):
    global bad; bad+=not v; print('ok  ' if v else 'FAIL',n,'' if v else x)
def edit(t): open(m.UI+'/a.html','w').write(t)
class R: busy=True
ok('pages are given',S.put({'a.html':'1','b.css':'x','../bad.html':'no'}) is True and sorted(os.listdir(m.UI))==['CLAUDE.md','a.html','b.css'],os.listdir(m.UI))
edit('2'); S.chat='x'; ok('a change is seen',S.changed()=={'a.html':'2'}); S.settle('x'); ok('its own chat goes on with it',S.changed()=={'a.html':'2'}); S.settle('y'); ok('for another chat it goes',S.changed()=={} and open(m.UI+'/a.html').read()=='1')
edit('3'); m.RUNS['z']=R(); S.settle('y'); ok('not while a Claude works',S.changed()=={'a.html':'3'}); ok('new pages wait too',S.put({'a.html':'9'}) is False and S.changed()=={'a.html':'3'}); ok('unless it shall go',S.put({'a.html':'9'},True) is True and S.changed()=={} and not os.path.exists(m.UI+'/b.css'))
m.RUNS.clear(); edit('4'); ok('new pages when nobody works',S.put({'a.html':'5'}) is True and open(m.UI+'/a.html').read()=='5'); ok('the same again changes nothing',S.put({'a.html':'5'}) is True)
print('FAILED' if bad else 'ALL GOOD')
