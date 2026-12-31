# Small apps

Apps of their own, each for one thing, made from the same code as Shell: they have their own small Termux inside and start
what they are for as soon as they are opened. `make.py NAME` turns a checkout into one (GitHub does that in `apps.yml`).

- `NAME/app.json`: its id (ten letters, as long as `com.termux`, because that name is inside Termux's programs), its name, its colours
  and drawing, and the packages it needs.
- `NAME/index.html`: its one page.
- What is the person's own (programs, the TV's code, the link to the phone) is not in the app and not in this repository. The app
  fetches it once from this phone (`own.txt`, put in when it is signed).
