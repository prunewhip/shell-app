# Shell

One app for everything on this phone: a Termux terminal with tabs, a home screen that can be edited, web tools in
panels, the Linux screen (X11), Vox, and the Litter Box.

- `app/` Termux ([termux-app](https://github.com/termux/termux-app) e61a5be) as `home.shell`; `app/home/HomePanel.java` is the home screen, panels and tabs
- `app/src/main/assets/ui/index.html` the home screen; a copy at `~/ui/index.html` on the phone replaces it, icons are in `~/ui/tiles.json`
- `lorie/` the X11 display (from linux-phone, a fork of [Termux:X11](https://github.com/termux/termux-x11))
- `litter/` the Litter Box screen
- `shell/` Vox as a module (`prepare-vox.py`, `vox.gradle.kts`; its sources come from scouter_kit) and the programs that come with the app (`build-bootstrap.sh`)

**Packages.** Termux's official packages are compiled for `/data/data/com.termux`. `home.shell` has the same length, so
`shell/convert.py` (at build time) and `shell-rename` (on the phone, run by apt before each install) swap the name in place.

**Security.** Other apps cannot run commands here unless `allow-external-apps` is turned on and the person grants the
permission; sshd and the X server listen on 127.0.0.1 only, sshd takes keys only; packages are checked against Termux's
signature; the page that can run commands cannot load anything from the network.

**Builds** come out unsigned; the APK is signed on the phone with a key that stays there.

GPLv3, like Termux (see LICENSE.md and the notices in each part).
