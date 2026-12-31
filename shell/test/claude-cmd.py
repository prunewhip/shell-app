#!/usr/bin/env python3
"""The command `claude` of Shell's terminal, and that a new terminal opens it, with a made-up Ubuntu."""
import json
import os
import shutil
import subprocess
import sys
import tempfile

HERE = os.path.dirname(os.path.realpath(__file__))
OWN, BASH = "/data/data/home.shell/files/usr", shutil.which("bash")
T = tempfile.mkdtemp()
U = f"{T}/usr"
BOX = f"{U}/var/lib/proot-distro/containers/ubuntu"
bad = 0


def put(name, text):
    os.makedirs(os.path.dirname(f"{U}/{name}"), exist_ok=True)
    with open(f"{U}/{name}", "w") as f:
        f.write(text)
    os.chmod(f"{U}/{name}", 0o755)


def own(name):
    with open(f"{HERE}/../overlay/{name}") as f:
        put(name, f.read().replace(f"{OWN}/bin/bash", BASH).replace(OWN, U).replace("sleep 3", "sleep 0.1"))


own("bin/claude")
own("etc/profile.d/shell-claude.sh")
put("var/run/.keep", "")
put("var/lib/proot-distro/containers/ubuntu/rootfs/root/.local/bin/claude", "")
put("bin/termux-wake-lock", f"#!{BASH}\n")
put("bin/termux-wake-unlock", f"#!{BASH}\n")
put("bin/am", f"#!{BASH}\n")
# says what it was called with, and ends as the next word of PLAN says
put("bin/ubuntu", f"""#!{BASH}
shift 4; n=$(cat {T}/n 2>/dev/null || echo 0); echo $((n + 1)) >{T}/n; plan=($PLAN)
echo "open[$*]"
case ${{plan[n]:-ok}} in kill) kill -9 $$ ;; none) exit 1 ;; mark) touch {BOX}/rootfs/root/.claude-running; exit 1 ;; clean) rm -f {BOX}/rootfs/root/.claude-running ;; esac
""")


def claude(plan="ok", *words, auto=False, app="77", held=None):
    if os.path.exists(f"{T}/n"):
        os.unlink(f"{T}/n")
    env = {"PATH": f"{U}/bin:{os.environ['PATH']}", "HOME": T, "PLAN": plan, "TERMUX_APP__PID": app, **({"SHELL_AUTO": "1"} if auto else {})}
    cmd = [f"{U}/bin/claude", *words]
    r = subprocess.run(["flock", held, *cmd] if held else cmd, env=env, stdin=subprocess.DEVNULL, capture_output=True, text=True, timeout=30)
    return [x for x in r.stdout.replace("\033c", "").splitlines() if x.startswith(("open[", "Opening", "Claude ends"))]


def check(what, is_, want):
    global bad
    bad += is_ != want
    print("ok  " if is_ == want else "BAD ", what, "" if is_ == want else f"{is_} instead of {want}")


new, on = "open[]", "open[--continue]"
check("it opens", claude(), [new])
check("left by hand, it stays closed", claude(auto=True), [])
check("until the app starts anew", claude(auto=True, app="78"), [new])
check("killed, it goes on", claude("kill ok"), [new, on])
check("killed inside Ubuntu, too", claude("mark clean"), [new, on])
check("not for ever", claude("kill kill kill kill"), [new, on, on, "Claude ends again and again. To try once more:  claude"])
check("and goes on the next time", claude(), [on])
put("var/run/claude.on", "")
check("with no chat to go on with, a new one", claude("none ok"), [on, new])
check("open in another tab: goes there", claude(held=f"{U}/var/run/claude.lock"), [new])
check("open in another tab: not by itself", claude(auto=True, app="79", held=f"{U}/var/run/claude.lock"), [])
put("var/lib/proot-distro/containers/ubuntu/rootfs/root/.claude-keepalive.lock", "")
check("open in Ubuntu: not by itself", claude(auto=True, app="79", held=f"{BOX}/rootfs/root/.claude-keepalive.lock"), [])
check("with words", claude("ok", "--resume", "abc"), ["open[--resume abc]"])
put("var/lib/proot-distro/containers/ubuntu/.moving", "")
check("Ubuntu has not moved in", claude(), ["Opening the Claude screen."])
os.unlink(f"{BOX}/.moving")

rc = f"{T}/rc"
with open(rc, "w") as f:
    f.write(f'. {U}/etc/profile.d/shell-claude.sh\nclaude() {{ echo "auto=$SHELL_AUTO"; }}\n')
env = {k: v for k, v in os.environ.items() if k not in ("SHELL_OPENED", "PROMPT_COMMAND")} | {"HOME": T}
shell = lambda *a, say: subprocess.run([BASH, *a], env=env, input=say, capture_output=True, text=True, timeout=30).stdout.splitlines()  # noqa: E731
check("a new terminal opens it, once", shell("--rcfile", rc, "-i", say=f"echo a\n{BASH} --rcfile {rc} -i <<<'echo b'\necho c\n"), ["auto=1", "a", "b", "c"])
check("a command alone does not", shell("-c", f". {rc}; echo a", say=""), ["a"])
open(f"{T}/.no-claude", "w").close()
check("nor where it is not wanted", shell("--rcfile", rc, "-i", say="echo a\n"), ["a"])

# what is used of the limits
os.makedirs(f"{T}/.local/bin")
said = ("You are using your subscription\n\nCurrent session: 2% used · 5m of 5h · resets 11:59pm (America/New_York)\n"
        "Current week (all models): 55% used · day 5 of 7 · resets Jan 3, 2099, 2am (America/New_York)\n")
with open(f"{T}/.local/bin/claude", "w") as f:
    f.write(f"#!{BASH}\ncat <<'E'\n{json.dumps({'result': said})}\nE\n")
os.chmod(f"{T}/.local/bin/claude", 0o755)
code = ("import importlib.util as u, sys\ns = u.spec_from_file_location('chat', sys.argv[1]); m = u.module_from_spec(s); s.loader.exec_module(m)\n"
        "m.LIMITS['five_hour'] = {'used': .76, 'resets': 1}\nprint(len(m.fresh()))\n"
        "x = m.usage(); print(x['five_hour']['used'], x['seven_day']['used'], int(x['seven_day']['resets']), 0 < x['five_hour']['resets'] - m.time.time() <= 86400)")
r = subprocess.run([sys.executable, "-I", "-c", code, f"{HERE}/../overlay/share/shell/chat.py"], env={"HOME": T, "PATH": os.environ["PATH"], "SHELL_CHAT_CONF": f"{T}/conf"},
                   capture_output=True, text=True, timeout=30)
check("the limits: old numbers go, the real ones come", r.stdout.splitlines() or r.stderr, ["0", "0.02 0.55 4071106800 True"])
shutil.rmtree(T)
print("ALL GOOD" if not bad else f"{bad} BAD")
sys.exit(bad > 0)
