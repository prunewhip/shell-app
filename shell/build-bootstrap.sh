#!/bin/bash
# Makes app/src/main/cpp/bootstrap-aarch64.zip: Termux's official packages (theirs, from their repository) plus the
# ones below, with the app name inside them changed to home.shell (convert.py).
set -euo pipefail
cd "$(dirname "$(realpath "$0")")"
PACKAGES=termux-am-socket,mesa-vulkan-icd-freedreno,vulkan-loader-generic,vulkan-tools,openssh,android-tools,rsync,proot,proot-distro,python,git,tmux,jq,zip,wget,x11-repo,xkeyboard-config
work=${WORK:-$(mktemp -d)}
[ -d "$work/termux-packages" ] || git clone -q --depth 1 https://github.com/termux/termux-packages "$work/termux-packages"
git -C "$work/termux-packages" log -1 --format='termux-packages %h %cs'
# Their script takes what it downloads on trust: verify.sh checks the package list against Termux's signature, and
# every package against that list.
export VERIFY="$PWD/verify.sh" KEYS="$work/termux-packages/packages/termux-keyring"
python3 -I add-checks.py "$work/termux-packages/scripts/generate-bootstraps.sh"
(cd "$work" && termux-packages/scripts/generate-bootstraps.sh --architectures aarch64 --add "$PACKAGES")
zip=$(find "$work" -name bootstrap-aarch64.zip -print -quit)
chmod +x overlay/bin/* overlay/libexec/*
python3 -I convert.py "$zip" ../app/src/main/cpp/bootstrap-aarch64.zip overlay
ls -l ../app/src/main/cpp/bootstrap-aarch64.zip
