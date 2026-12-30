"""tidy.py FOLDER   removes a test's folder and the chats it had: Claude Code keeps them by the folder they were in, and each test makes a new one."""
import os,re,shutil,sys
d=os.path.realpath(sys.argv[1]); chats=os.path.join(os.environ.get('CLAUDE_CONFIG_DIR') or os.path.expanduser('~/.claude'),'projects')
if not re.fullmatch(r'(tmp|e2e)\w{6,}',os.path.basename(d)): sys.exit('not a folder of a test: '+d)
for sub in ('work','conf/ui'): shutil.rmtree(os.path.join(chats,re.sub('[^A-Za-z0-9]','-',f'{d}/{sub}')),ignore_errors=True)
shutil.rmtree(d,ignore_errors=True)
