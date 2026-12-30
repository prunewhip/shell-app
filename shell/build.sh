#!/usr/bin/env bash
# build.sh [GRADLE TASK...]: builds the app on an x86-64 Linux with git, curl, Java 17 or newer, Python 3, gcc, bison and patch.
# GitHub does it with this script as well. What else it needs is fetched once: Android's SDK and NDK, Vox, and the programs
# that come with the app. The result is out/shell-unsigned.apk; shell/sign.py signs it.
set -euo pipefail
cd "$(dirname "$0")/.."
export ANDROID_HOME=${ANDROID_HOME:-$HOME/Android/Sdk}
sdk=$ANDROID_HOME/cmdline-tools/latest/bin/sdkmanager
if [ ! -x "$sdk" ]; then
	mkdir -p "$ANDROID_HOME/cmdline-tools"; t=$(mktemp -d)
	curl -fsSL -o "$t/tools.zip" https://dl.google.com/android/repository/commandlinetools-linux-13114758_latest.zip
	python3 -I -m zipfile -e "$t/tools.zip" "$t"; chmod 755 "$t"/cmdline-tools/bin/*
	mv "$t/cmdline-tools" "$ANDROID_HOME/cmdline-tools/latest"; rm -rf "$t"
fi
need=("platforms;android-34" "platforms;android-36" "build-tools;35.0.0")
[ $# -gt 0 ] || need+=("ndk;29.0.14206865" "cmake;3.22.1") # tasks that were asked for are checks: nothing native
miss=(); for p in "${need[@]}"; do [ -d "$ANDROID_HOME/${p//;//}" ] || miss+=("$p"); done
[ ${#miss[@]} = 0 ] || { (yes || true) | "$sdk" --install "${miss[@]}" > /dev/null; }

shell/get-vox.sh
boot=app/src/main/cpp/bootstrap-aarch64.zip
if [ $# -gt 0 ]; then
	[ -e $boot ] || touch $boot
	exec ./gradlew --no-daemon --continue "$@"
fi
[ -s $boot ] || shell/build-bootstrap.sh
git submodule update --init --recursive --depth 1
./gradlew --no-daemon :app:assembleRelease
mkdir -p out; cp app/build/outputs/apk/release/*.apk out/shell-unsigned.apk
"$ANDROID_HOME/build-tools/35.0.0/zipalign" -c -P 16 4 out/shell-unsigned.apk && echo "aligned"
"$ANDROID_HOME/build-tools/35.0.0/aapt2" dump badging out/shell-unsigned.apk | grep -E '^package|Sdk|launchable'
ls -l out
