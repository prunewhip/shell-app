#!/usr/bin/env python3
"""prepare-vox.py VOX/examples/ssh: makes a checkout of Vox ready to be a part of this app (run on the build's own copy)."""
import re, shutil, sys
from pathlib import Path
ssh = Path(sys.argv[1]); main = ssh / "app/src/main"
shutil.copy(Path(__file__).with_name("vox.gradle.kts"), ssh / "app/shell.gradle.kts")

# The server on this phone is this app's own terminal, not Termux.
for name in ("Termux.kt", "Desktop.kt"):
    p = main / "kotlin/scouterkit/ssh" / name
    s = re.sub(r"com\.termux(?!\.app\.[A-Z]|\.x11)", "home.shell", p.read_text())
    if name == "Termux.kt":
        assert s.count("com.termux.app.RunCommandService") == 1
        s = s.replace("com.termux.app.RunCommandService", "com.termux.app.OwnCommandService")  # not exported
        s, n = re.subn(r"(fun (?:permitted|hasRunCommand)\(c: Context\) = )", r"\1c.packageName == PACKAGE || ", s)
        assert n == 2, "Termux.kt changed: look at permitted() and hasRunCommand()"
    p.write_text(s)

# One icon on the home screen (this app's); Vox's screens keep the theme they had from their own <application>.
p = main / "AndroidManifest.xml"; s = p.read_text()
s = re.sub(r"<intent-filter>\s*<action android:name=\"android\.intent\.action\.MAIN\" />\s*<category android:name=\"android\.intent\.category\.LAUNCHER\" />\s*</intent-filter>", "", s)
head = re.search(r"<application\b[^>]*>", s); theme = re.search(r'android:theme="([^"]+)"', head[0])[1]
s = s.replace(head[0], "<application>")
def themed(m): return m[0] if "android:theme" in m[0] else m[0].replace("<activity", f'<activity android:theme="{theme}"', 1)
s, n = re.subn(r"<activity\b[^>]*>", themed, s)
# A process of its own: closing Vox gives its memory back, and nothing of it starts by itself until it is opened once.
s, m = re.subn(r"<(activity|service|receiver|provider)\b", r'<\1 android:process=":vox"', s)
a = 'android:name=".BluetoothSwitch"'; assert s.count(a) == 1; s = s.replace(a, a + ' android:enabled="false"')
p.write_text(s); print(f"Vox: {n} screens, {m} parts")
