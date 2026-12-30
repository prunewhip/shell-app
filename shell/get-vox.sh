#!/usr/bin/env bash
# get-vox.sh: puts Vox into vox-src as a part of this app: its sources, made ready by prepare-vox.py, and its native part (glasses,
# speech, the small language model) as Vox's own build compiled it from the same commit, which saves half an hour.
# To compile that here instead: delete vox-src/examples/ssh/native/ready and run the scripts in native/third_party before Gradle.
set -euo pipefail
cd "$(dirname "$0")/.."
. shell/vox/version
FROM=https://github.com/prunewhip/scouter_kit
if [ ! -e vox-src/.git ]; then
	git clone -q --filter=blob:none --no-checkout --single-branch --branch phone-termux-screen $FROM vox-src
	git -C vox-src sparse-checkout set examples/ssh third_party/departure_mono_nerd third_party/sherpa_onnx_kotlin go/examples/term/fonts
fi
git -C vox-src cat-file -e "$COMMIT^{commit}" 2>/dev/null || git -C vox-src fetch -q origin
git -C vox-src checkout -qf "$COMMIT"
git -C vox-src clean -fdq examples/ssh/app
python3 shell/prepare-vox.py vox-src/examples/ssh

ready=vox-src/examples/ssh/native/ready
if [ "$(cat $ready/from 2>/dev/null)" != "$APK" ]; then
	rm -rf $ready; mkdir -p $ready
	curl -fsSL --retry 3 -o $ready/vox.apk $FROM/releases/download/scouter-phone-latest/scouter-phone.apk
	echo "$APK  $ready/vox.apk" | sha256sum -c --status || {
		echo "Vox has published another app since: put its commit and checksum into shell/vox/version." >&2; rm -rf $ready; exit 1; }
	python3 -I - $ready <<-'P'
		import os, sys, zipfile
		z = zipfile.ZipFile(sys.argv[1] + "/vox.apk"); os.mkdir(sys.argv[1] + "/arm64-v8a")
		for n in z.namelist():
		    if n.startswith("lib/arm64-v8a/"):
		        with open(f"{sys.argv[1]}/arm64-v8a/{os.path.basename(n)}", "wb") as f: f.write(z.read(n))
	P
	rm $ready/vox.apk; echo "$APK" > $ready/from
fi
ls $ready/arm64-v8a
