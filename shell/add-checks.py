#!/usr/bin/env python3
"""add-checks.py generate-bootstraps.sh: puts verify.sh's two checks into Termux's script."""
import sys

path = sys.argv[1]
s = open(path).read()


def add(line, more, before=False):
    global s
    assert s.count(line) == 1, "generate-bootstraps.sh changed, look at: " + line
    s = s.replace(line, more + "\n" + line if before else line + "\n" + more)


add('\t\t\techo >> "${BOOTSTRAP_TMPDIR}/packages.${architecture}"',
    '"$VERIFY" list "${BOOTSTRAP_TMPDIR}/packages.${architecture}" "$architecture" "$REPO_BASE_URL" || exit 1', before=True)
add('\t\t\tcurl --fail --location --output "$package_tmpdir/package.deb" "$package_url"',
    'echo "${PACKAGE_METADATA[${package_name}]}" | "$VERIFY" package "$package_tmpdir/package.deb" || exit 1')
open(path, "w").write(s)
