# Shell

One app for everything on this phone: Claude, a real Termux terminal, an editable home screen, files of every kind, Vox
(glasses, podcasts, lessons), the Linux screen, the Litter Box, and any web tool or command as an icon.

## Where things are

| Folder | What it is |
|---|---|
| `app/src/main/assets/ui/` | the screens: HTML, with `shell.css` and `shell.js` as the shared look and parts |
| `app/src/main/java/com/termux/app/home/` | what the screens can do on the phone (see below) |
| `shell/overlay/` | programs and settings that come with the terminal (`bin/`, `share/shell/chat.py` runs Claude, `move.py` brings an Ubuntu in) |
| `shell/vox/`, `shell/prepare-vox.py` | Vox as a part of this app; its sources come from scouter_kit |
| `shell/old-termux/` | the `chats` command for a Termux whose Ubuntu has not moved in yet |
| `shell/test/` | tests of all of it: `shell/test/run.sh` |
| `shell/test/tour.py` | the finished app on an emulated phone: each screen, the terminal; pictures in the build's `tour` |
| `lorie/`, `litter/` | the X11 screen (from [Termux:X11](https://github.com/termux/termux-x11)) and the Litter Box |
| the rest | [termux-app](https://github.com/termux/termux-app) e61a5be |

In `home/`: `HomePanel` holds the screens and shows one; `OwnPage` is one of them, `Screens` their files with the person's
changes and the way back, `Bridge` the calls they can make (`window.Android`); `WebPanel` shows everything else and has no
calls. `ChatLink` is the line to `chat.py`, `Tools` does what Claude asks the app for, `Changer` lets Claude change the app,
`Now` is what plays or works with pause, play and stop. `Parts` opens icons and ends what is not used, `Viewer` reads files,
`Voice` listens and speaks, `PhoneLink` is adb to the phone itself, `Commands` runs programs.

## Changing it

- **By asking:** the wand on every screen, “make the text bigger”. Claude edits the screens' files, they are tried out of
  sight, and Undo is beside the result.
- **By hand:** a file in `~/ui/` on the phone goes before the one that comes with the app: `tiles.json` are the icons,
  `mine.css` and `mine.js` belong to every screen, `NAME.html` is a new one. `shell/overlay/share/shell/ui-guide.md` says
  what a screen can use.
- **A new icon** needs no code: a command, a web page, a tool on this phone (with what starts and stops it), another app.
- **A new thing Claude can do:** an entry in `TOOLS` of `chat.py` and a case in `Tools.java`.
- **A new part:** a module with its own Activity and `android:process`, and an icon of kind `screen`.

## Rules it keeps

- Opening the app starts nothing but the screen. Claude starts with the first message and ends 15 minutes after the last;
  Vox, the Linux screen and web tools start with their icon and end when they are not used. Voices are downloaded when asked for.
- Everything that plays or works is in `Now`, on every screen and in the notifications, with pause, play and stop.
- All that was said is kept as text (`text.db`), so that finding and reading it costs nothing.

**Packages.** Termux's official packages are compiled for `/data/data/com.termux`. `home.shell` has the same length, so
`shell/convert.py` (at build time) and `shell-rename` (on the phone, run by apt before each install) swap the name in place.

**Security.** Only the app's own screens can make calls, and they cannot load anything from the network. Claude's line
listens on 127.0.0.1 with a key that no page sees, and each side proves that it has it. Claude asks before it runs a command,
looks at the screen or taps; a change of the app has neither commands nor internet. Other apps cannot run commands here
unless `allow-external-apps` is on and the person grants the permission. sshd and the X server listen on 127.0.0.1 only, sshd
takes keys only, adb is a socket of this app's own, and packages are checked against Termux's signature.

**Builds.** `shell/build.sh` builds the app on any x86-64 Linux with Java 17, Python 3, gcc and bison, and fetches the rest itself; GitHub
Actions uses it too. The APK comes out unsigned; `shell/sign.py` signs it on the phone, with a key that stays there. A newer Vox: put its
commit and the checksum of its published app into `shell/vox/version`.

GPLv3, like Termux (see LICENSE.md and the notices in each part).
