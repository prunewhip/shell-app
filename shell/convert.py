#!/usr/bin/env python3
"""convert.py in.zip out.zip OVERLAY: turns an official Termux bootstrap into one for home.shell and adds our own files."""
import os, re, sys, zipfile
OLD, NEW = b"com.termux", b"home.shell"
assert len(OLD) == len(NEW)
KEEP = re.compile(rb"com\.termux(?!\.app\.[A-Z]|\.(?:termuxam|x11|shared|terminal|view))")
src, dst, overlay = sys.argv[1:4]
swapped = 0
with zipfile.ZipFile(src) as a, zipfile.ZipFile(dst, "w", zipfile.ZIP_DEFLATED, compresslevel=9) as b:
    mine = {os.path.relpath(os.path.join(d, f), overlay) for d, _, fs in os.walk(overlay) for f in fs}
    for i in a.infolist():
        if i.filename in mine:
            continue
        data, n = KEEP.subn(NEW, a.read(i))
        assert len(data) == i.file_size
        swapped += n
        b.writestr(i, data, zipfile.ZIP_DEFLATED)
    for name in sorted(mine):
        b.write(os.path.join(overlay, name), name)
print(f"{swapped} names swapped, {len(mine)} own files")
