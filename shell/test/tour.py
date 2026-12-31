#!/usr/bin/env python3
"""tour.py APK FOLDER: the app on a phone that adb reaches (the build's emulated one), used as a person would: the first start,
the pages, the keyboard, the terminal, the parts. Pictures and the log go to FOLDER, to be looked at.

It fails when something of the app crashed, one of its pages has an error, or the terminal does not work. The emulated phone
translates the app's arm64 code, but not that of the X server, which is a program of its own: `linux` needs a real phone."""
import glob
import os
import re
import subprocess
import sys
import tempfile
import time
import xml.etree.ElementTree as ET

APK, OUT = sys.argv[1:3]
APP, FILES = "home.shell", "/data/data/home.shell/files"
T0, bad, shots = time.time(), 0, 0
PARTS = (("vox", "scouterkit.ssh.MainActivity"), ("podcasts", "scouterkit.ssh.PodcastActivity"), ("learn", "scouterkit.ssh.LearnActivity"),
         ("listen", "scouterkit.ssh.ListenActivity"), ("japanese", "scouterkit.ssh.KiriActivity"), ("litter", "home.litterbox.MainActivity"),
         ("linux", "com.termux.x11.MainActivity"), ("terminal-settings", "com.termux.app.activities.SettingsActivity"))


def run(*a, t=90):
    try:
        r = subprocess.run(a, capture_output=True, timeout=t)
        return r.stdout + (r.stderr if r.returncode else b"")
    except subprocess.TimeoutExpired:
        return b"(no answer)"


def sh(c, t=90):
    return run("adb", "shell", c, t=t).decode(errors="replace").replace("\r", "").strip()


def ok(what, good, why=""):
    global bad
    bad += not good
    print(f"{time.time() - T0:6.1f} {'ok  ' if good else 'FAIL'} {what}" + ("" if good else f"  {str(why)[:900]}"), flush=True)
    return good


def until(f, s):
    end = time.time() + s
    while time.time() < end:
        if f():
            return True
        time.sleep(1)
    return False


def shot(name, wait=1.5):
    global shots
    time.sleep(wait)
    shots += 1
    with open(f"{OUT}/{shots:02}-{name}.png", "wb") as f:
        f.write(run("adb", "exec-out", "screencap", "-p"))


def seen():
    """What is on the screen: (text, middle)."""
    sh("rm -f /data/local/tmp/ui.xml; uiautomator dump /data/local/tmp/ui.xml", 40)
    x = run("adb", "exec-out", "cat", "/data/local/tmp/ui.xml")
    try:
        nodes = list(ET.fromstring(x[x.index(b"<"):]).iter("node"))
    except (ValueError, ET.ParseError):
        return []
    out = []
    for n in nodes:
        l, t, r, b = map(int, re.findall(r"-?\d+", n.get("bounds")))
        out.append(((n.get("text") or n.get("content-desc") or n.get("hint") or "").strip(), ((l + r) // 2, (t + b) // 2)))
    return out


def tap(text):
    for _ in range(4):
        all_ = seen()
        for t, (x, y) in all_:
            if t == text:
                sh(f"input tap {x} {y}")
                return True
        time.sleep(1)
    return ok(f"“{text}” is on the screen", False, [t for t, _ in all_ if t][:40])


def processes():
    return [p for p in sh("ps -A -o NAME").split("\n") if p.startswith(APP)]


def install():
    tools = sorted(glob.glob(os.environ["ANDROID_HOME"] + "/build-tools/*"))[-1]
    with tempfile.TemporaryDirectory() as d:  # a key for this test only
        run("keytool", "-genkeypair", "-keystore", d + "/key", "-storepass", "only-a-test", "-alias", "t", "-dname", "CN=t", "-keyalg", "RSA", "-validity", "9")
        said = run(tools + "/apksigner", "sign", "--ks", d + "/key", "--ks-pass", "pass:only-a-test", "--out", d + "/t.apk", APK)
        said += run("adb", "install", "-r", d + "/t.apk", t=300)
    # what a person allows; not what only a computer can give an app, such as everybody's log, for which Android asks each time
    wants = set(re.findall(r"^ +(android\.permission\.\w+)", sh(f"dumpsys package {APP}"), re.M)) - {f"android.permission.{x}" for x in
            ("READ_LOGS", "DUMP", "WRITE_SECURE_SETTINGS", "PACKAGE_USAGE_STATS")}
    sh("; ".join(f"pm grant {APP} {x} 2>/dev/null" for x in sorted(wants)))
    return ok("it installs", b"Success" in said, said.decode(errors="replace"))


def write(name, text):
    """A file in the app's home folder."""
    with tempfile.NamedTemporaryFile("w", delete=False) as f:
        f.write(text)
    run("adb", "push", f.name, "/data/local/tmp/given")
    os.unlink(f.name)
    sh(f"cd {FILES}/home && mkdir -p $(dirname {name}) && cat /data/local/tmp/given > {name} && chown -R $(stat -c %u:%g .) {name.split('/')[0]}"
       f" && chcon -R $(ls -dZ . | cut -d' ' -f1) {name.split('/')[0]}")


def start():
    sh(f"monkey -p {APP} -c android.intent.category.LAUNCHER 1")


def first_start():
    start()
    shot("first-start", 1.2)
    shot("first-start", 1)
    ok("its programs are unpacked", until(lambda: sh(f"[ -x {FILES}/usr/bin/bash ] && echo yes") == "yes", 180))
    shot("claude", 5)
    ok("no keyboard before it is wanted", "mInputShown=true" not in sh("dumpsys input_method"))
    heavy = [p for p in processes() if ":" in p]
    ok("nothing heavy runs after the start", not heavy, heavy)
    print(sh(f"dumpsys meminfo {APP} | grep -E 'TOTAL PSS|Native Heap|Dalvik Heap'"))


def pages():
    for name in ("Home", "Files"):
        if tap(name):
            shot(name.lower(), 3)
    sh("input swipe 540 1700 540 700 300")
    shot("files-further")
    if tap("Claude"):
        shot("claude-again", 2)
    found = seen()
    box = next(((x, y) for t, (x, y) in found if t.startswith("Ask Claude")), None)
    if ok("the box to write in is there", box, found):
        sh(f"input tap {box[0]} {box[1]}")
        shot("keyboard", 3)
        sh("input keyevent BACK")


def terminal():
    # The emulator's translator only starts programs that are called by their whole path ("Unable to get realpath"): r does that.
    write("tour.sh", """r() { local p; p=$(command -v "$1") || return 127; shift; (exec -a "$p" "$p" "$@"); }
{ echo "home $HOME"; echo "machine $(r uname -m)"; echo "python $(r python3 -c 'print(6*7)')"; r git --version; echo "greek αβγ"
r termux-am-socket "startservice --user 0 -a home.shell.service_wake_lock home.shell/com.termux.app.TermuxService"; echo "am says $?"; } > ~/tour.out 2>&1
r cat ~/tour.out; r ls --color=auto $PREFIX/etc
""")
    if not tap("Terminal"):
        return
    shot("terminal", 3)
    sh("input text '.%s./tour.sh'; input keyevent ENTER")
    until(lambda: "am says" in sh(f"cat {FILES}/home/tour.out"), 90)
    said = sh(f"cat {FILES}/home/tour.out")
    ok("the terminal runs programs", f"home {FILES}/home" in said and "python 42" in said and "git version" in said and "greek αβγ" in said, said)
    ok("am reaches the app", "am says 0" in said and "service-wakelock" in sh("dumpsys power"), said)
    shot("terminal-used", 3)
    sh(f"am start -W -a android.intent.action.RUN -f 0x10008000 -n {APP}/com.termux.app.TermuxActivity")  # how Shell wakes the old Termux
    until(lambda: any(t == "Terminal 2" for t, _ in seen()), 12)
    ok("a new session begins in an open terminal", any(t == "Terminal 2" for t, _ in seen()) and any(t == "Terminal 1" for t, _ in seen()), seen())
    shot("second-session", 1)
    sh("input keyevent BACK")
    shot("back-to-the-page", 1)


def parts():
    for name, what in PARTS:
        said = sh(f"am start -W -n {APP}/{what}")
        ok(f"{name} opens", "Status: ok" in said, said)
        shot(name, 4)
        sh("input keyevent HOME")
    start()
    shot("back", 2)


def light():
    write("ui/look.json", '{"theme":"light"}')
    sh(f"am force-stop {APP}")
    start()
    shot("light", 6)
    if tap("Home"):
        shot("light-home", 2)
    sh(f"am start -W -n {APP}/com.termux.app.activities.SettingsActivity")
    shot("light-settings", 2)


def main():
    os.makedirs(OUT, exist_ok=True)
    run("adb", "wait-for-device")
    run("adb", "root")
    time.sleep(3)
    run("adb", "wait-for-device")
    # a screen as that of a Galaxy S25, with gestures; boxes of other apps that do not answer stay away
    for c in ("settings put global hide_error_dialogs 1", "wm size 1080x2340", "wm density 480", "settings put secure show_ime_with_hard_keyboard 1",
              "cmd overlay enable-exclusive --category com.android.internal.systemui.navbar.gestural", "logcat -G 16M", "logcat -c", "input keyevent WAKEUP", "wm dismiss-keyguard"):
        sh(c)
    if install():
        for part in (first_start, pages, terminal, parts, light):
            try:
                part()
            except Exception as e:  # the others still tell something
                ok(part.__name__, False, repr(e))
    log = run("adb", "logcat", "-d", "-v", "threadtime").decode(errors="replace")
    with open(f"{OUT}/log.txt", "w") as f:
        f.write(log)
    crashes = run("adb", "logcat", "-b", "crash", "-d", "-v", "brief").decode(errors="replace")
    ours = [c for c in re.split(r"(?=^.*(?:FATAL EXCEPTION|\*\*\* \*\*\* \*\*\*))", crashes, flags=re.M) if f"Process: {APP}" in c or f">>> {APP}" in c]
    ok("nothing crashed", not ours, "\n".join(ours[:3]))
    ok("every part answers", f"ANR in {APP}" not in log, [x for x in log.split("\n") if "ANR in" in x][:3])
    wrong = [x for x in log.split("\n") if "chromium" in x and "Uncaught" in x and "/pages/" in x]
    ok("no page has an error", not wrong, wrong[:5])
    print("FAILED" if bad else "ALL GOOD")
    return bool(bad)


if __name__ == "__main__":
    sys.exit(main())
