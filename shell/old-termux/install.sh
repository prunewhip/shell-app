#!/bin/bash
# Run inside the Ubuntu of an existing Termux: gives that Termux the `chats` command, so that Shell can use the Claude there
# until this Ubuntu has moved into Shell. Again, it brings the newest version.
set -e
here=$(dirname "$(realpath "$0")") P=/data/data/com.termux/files/usr/bin S=/root/.local/share/shell
mkdir -p $S /root/.local/bin
cp "$here"/../overlay/share/shell/{chat.py,chats,ui-guide.md} $S/
printf '#!/bin/bash\nexec bash %s/chats "$@"\n' $S > /root/.local/bin/chats
cp "$here/chats" $P/chats
cp "$here/../overlay/share/shell/move.py" $P/../libexec/shell-move.py
chmod 755 /root/.local/bin/chats $P/chats
rc=/data/data/com.termux/files/home/.bashrc
grep -q "chats wake" $rc 2>/dev/null || cat >> $rc <<'E'

# Shell (the all-in-one app): once it is linked to the Claude here, opening Termux is enough to wake that Claude for it.
command -v chats >/dev/null && chats wake
E
echo "Type in Termux:  chats link"
