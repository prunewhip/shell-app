#!/usr/bin/env python3
"""make.py NAME: turns this checkout of Shell into the small app in shell/apps/NAME. Run it on a copy: it changes the files."""
import json
import re
import shutil
import subprocess
import sys
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]
HERE = ROOT / "shell/apps" / sys.argv[1]
app = json.loads((HERE / "app.json").read_text())
OLD, NEW = "home.shell", app["id"]
assert re.fullmatch(r"home\.[a-z]{5}", NEW) and NEW != OLD, "the id has to be as long as com.termux"


def change(path, *pairs):
    p = ROOT / path
    s = p.read_text()
    for old, new in pairs:
        assert s.count(old) == 1, f"{path}: {old!r} is there {s.count(old)} times"
        s = s.replace(old, new)
    p.write_text(s)


# Without the Linux screen, Vox and the Litter Box, and without the commands that are about Ubuntu and Claude.
for d in ("lorie", "shell-loader", "litter", "shell/vox", "shell/old-termux"):
    shutil.rmtree(ROOT / d, ignore_errors=True)
s = (ROOT / "settings.gradle").read_text()
(ROOT / "settings.gradle").write_text(s.split("include ':lorie'")[0])
change("app/build.gradle", ("    implementation project(':lorie')\n", ""), ("    implementation project(':litter')\n", ""),
       ('TERMUX_APP_NAME = "Shell"', f'TERMUX_APP_NAME = "{app["name"]}"'))
change("app/src/main/java/com/termux/app/TermuxApplication.java", ("extends com.termux.x11.LorieApp", "extends android.app.Application"))
change("app/src/main/java/com/termux/app/home/HomePanel.java", ('CLAUDE = "claude.html"', 'CLAUDE = "index.html"'))
change("shell/build.sh", ("\nshell/get-vox.sh\n", "\n"), ("git submodule update --init --recursive --depth 1\n", ""))
s = (ROOT / "shell/build-bootstrap.sh").read_text()
s, n = re.subn(r"^PACKAGES=.*$", "PACKAGES=" + app["packages"], s, flags=re.M)
assert n == 1
(ROOT / "shell/build-bootstrap.sh").write_text(s)
over = ROOT / "shell/overlay"
keep = {"am", "adb-on", *app.get("keep", [])}
for p in (over / "bin").iterdir():
    if p.name not in keep:
        p.unlink()
shutil.rmtree(over / "share", ignore_errors=True)
for n in ("shell-gpu.sh", "shell-claude.sh"):
    (over / "etc/profile.d" / n).unlink(missing_ok=True)
for p in (HERE / "bin").glob("*"):
    shutil.copy(p, over / "bin")
    (over / "bin" / p.name).chmod(0o755)

# Its one page.
ui = ROOT / "app/src/main/assets/ui"
for n in ("claude.html", "files.html", "tiles.json"):
    (ui / n).unlink()
(ui / "tiles.json").write_text("[]\n")
shutil.copy(HERE / "index.html", ui)

# Its name and its icon.
for p in ROOT.glob("*/src/main/res/values/strings.xml"):
    s = p.read_text()
    p.write_text(re.sub(r'(<!ENTITY TERMUX_APP_NAME ")[^"]*"', rf'\g<1>{app["name"]}"', s))
res = ROOT / "app/src/main/res"
for p in res.glob("mipmap-*dpi/ic_launcher*.png"):
    p.unlink()
xml = '<?xml version="1.0" encoding="utf-8"?>\n'
a, b = app["colors"]
(res / "drawable/ic_background.xml").write_text(xml + f'''<shape xmlns:android="http://schemas.android.com/apk/res/android">
    <gradient android:angle="270" android:startColor="{a}" android:endColor="{b}"/>
</shape>
''')
paths = "".join(f'    <path android:pathData="{d}" android:strokeColor="#FFFFFF" android:strokeWidth="4" android:strokeLineCap="round" android:strokeLineJoin="round" android:fillColor="#00000000"/>\n' for d in app["drawing"])
(res / "drawable/ic_foreground.xml").write_text(xml + f'''<vector xmlns:android="http://schemas.android.com/apk/res/android" android:width="108dp" android:height="108dp" android:viewportWidth="108" android:viewportHeight="108">
{paths}</vector>
''')

# The name inside everything, the programs as well (convert.py).
n = 0
for f in subprocess.run(["git", "ls-files", "-co", "--exclude-standard"], cwd=ROOT, stdout=subprocess.PIPE, text=True, check=True).stdout.split("\n"):
    p = ROOT / f
    if not f or f.startswith("shell/apps/") or not p.is_file():
        continue
    try:
        s = p.read_text()
    except UnicodeDecodeError:
        continue
    if OLD in s:
        p.write_text(s.replace(OLD, NEW))
        n += 1
print(f"{app['name']} ({NEW}): {n} files renamed")
