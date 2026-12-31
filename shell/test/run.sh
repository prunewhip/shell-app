#!/bin/bash
# Tests of the screens, Claude's side and the mover: about half a minute. They need python3, node and playwright (PLAYWRIGHT: the
# folder it is installed in).  run.sh claude  also runs those with the real Claude Code, signed in; they use a few tokens.
cd "$(dirname "$(realpath "$0")")" || exit 1
export SHELL_TEST=${SHELL_TEST:-${TMPDIR:-/tmp}/shell-test}; mkdir -p "$SHELL_TEST"; bad=0
group() { # these at the same time; what went wrong is shown
	local f all=()
	for f; do case $f in *.py) python3 -I "$f" ;; *) node "$f" ;; esac > "$SHELL_TEST/$f.log" 2>&1 & all+=($f); done; wait
	for f in "${all[@]}"; do
		if [ "$(grep -c 'ALL GOOD' "$SHELL_TEST/$f.log")" = 1 ]; then echo "ok    $f ($(grep -c 'ok  ' "$SHELL_TEST/$f.log"))"
		else bad=1; echo "FAIL  $f"; grep -vE '^( *[0-9.]+ )?ok  ' "$SHELL_TEST/$f.log"; fi
	done
}
group claude-cmd.py test-key.py screens.py home.mjs car.mjs files.mjs link.mjs wake.mjs test-move.py test-move-keys.py
[ "$1" = claude ] && { group claude.mjs no-commands.py; group server.py server-bg.py server-tools.py server-yolo.py; }
exit $bad
