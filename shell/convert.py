#!/usr/bin/env python3
"""convert.py in.zip out.zip OVERLAY: turns an official Termux bootstrap into one for home.shell and adds our own files."""
import hashlib, os, re, sys, zipfile
OLD, NEW = b"com.termux", b"home.shell"
assert len(OLD) == len(NEW)
KEEP = re.compile(rb"com\.termux(?!\.app\.[A-Z]|\.(?:termuxam|x11|shared|terminal|view))")
src, dst, overlay = sys.argv[1:4]
STATUS = "var/lib/dpkg/status"
swapped = 0


def settings(status, read):
    """dpkg shall know the settings files as they come with the app (Termux's own bootstrap leaves them out): it replaces those
    nobody changed at an upgrade, and does not ask about them."""
    def package(m):
        try:
            files = [f for f in read(f"var/lib/dpkg/info/{m[1].decode()}.conffiles").decode().split("\n") if f.startswith("/")]
        except KeyError:
            return m[0]
        have = [(f, hashlib.md5(read(f.split("/files/usr/", 1)[1])).hexdigest()) for f in files if f.split("/files/usr/", 1)[1] in names]
        return m[0] + b"\nConffiles:" + b"".join(f"\n {f} {h}".encode() for f, h in have) if have else m[0]
    return re.sub(rb"^Package: (\S+)$", package, status, flags=re.M)


with zipfile.ZipFile(src) as a, zipfile.ZipFile(dst, "w", zipfile.ZIP_DEFLATED, compresslevel=9) as b:
    mine = {os.path.relpath(os.path.join(d, f), overlay) for d, _, fs in os.walk(overlay) for f in fs}
    names, done = set(a.namelist()) - mine, {}
    for i in sorted(a.infolist(), key=lambda i: i.filename == STATUS):
        if i.filename in mine:
            continue
        data, n = KEEP.subn(NEW, a.read(i))
        assert len(data) == i.file_size
        swapped += n
        if i.filename.startswith("etc/") or i.filename.endswith(".conffiles"):
            done[i.filename] = data
        if i.filename == STATUS:
            data = settings(data, done.__getitem__)
        b.writestr(i, data, zipfile.ZIP_DEFLATED)
    for name in sorted(mine):
        b.write(os.path.join(overlay, name), name)
print(f"{swapped} names swapped, {len(mine)} own files")
