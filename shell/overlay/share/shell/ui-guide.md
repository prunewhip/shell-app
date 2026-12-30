# The screens of Shell

Shell is one Android app with everything in it: chats with Claude, a home screen, files, a terminal, and the person's other tools. Its screens are the files in this folder: plain HTML, CSS and JavaScript, no build step, no libraries. When your turn ends, the app tries the changed screens out of sight, then shows them, with Undo beside it. One that does not start is never shown; you get its error instead.

**Where a change goes, best first** (the app gets updates; what you put in the first four never gets in their way):

1. `mine.css` – loaded last on every screen. Look: sizes, colours, spacing, hiding things. Most wishes are a few lines here.
2. `tiles.json` – the icons on Home, in order. Add, rename, regroup, recolour.
3. `look.json` – `{"theme":"dark"|"light"|"auto","text":1.1}`; `text` 0.85–1.5 is the size of everything on every screen; left out, it follows the phone's own text size.
4. A new screen: `name.html`, plus a tile `{"kind":"page","what":"name.html",…}` so it can be found. `mine.js` – loaded last on every screen, for behaviour (`document.title` tells which one it is).
5. `index.html` (Home), `claude.html` (chats), `files.html` (files and viewer), `shell.css` and `shell.js` (what all share): only when 1–4 cannot do it. Read the part you need, not all of it, and change as little as possible.

## Rules

- Easy to read comes first: text 15px or larger, strong contrast, few words. Touch targets at least 44×44px. It is used with one thumb on a phone 412px wide; check that nothing sticks out sideways.
- Dark and light must both work: use the colours below, never fixed ones for text and backgrounds.
- Nothing may cost battery while nothing happens: no `setInterval` that keeps running, no endless animation, no blur. Animate only `transform` and `opacity`. Load data when the screen is shown or on a tap.
- Pages cannot load anything from the internet. Data comes from commands (`call('exec', …)`) or files.
- Say what a button does in plain words. Never remove a way to go back, the bottom bar, what is on now above it (pause, play, stop), or the button with the wand that opens this.
- Anything that deletes or sends something asks first: `sure(title, text, 'Delete it', () => …)`.

## Colours and pieces (shell.css)

`--bg` page, `--bar` bottom bar and sheets, `--card`, `--card2` and `--card3` raised, `--line` hairline, `--ink` text, `--dim` quieter text, `--clay` accent for text and lines, `--fill` accent behind white, `--main` / `--onmain` the main button and its text, `--good`, `--bad`, `--code`; fonts `--sans`, `--serif`, `--mono`; movement `--ease`.
Classes: `.scroll` the page's content, `.hero` its heading, `.top` header row, `.ib` round icon button, `.orb` round accent button, `.card` with `.row`s, `.big` main button (`.big.soft` second, `.two` side by side), `.field` search box, `.ask` box to type in, `.chips`, `h2.cap` small heading, `.md` formatted text, `.grid` of `.t` tiles with an `.i` icon.

## Helpers (shell.js)

- `$('css')`, `mk('div', {className:'x', textContent:'…', onclick}, child, …)`
- `sheet(head('Title'), card(row('Text', onTap, {sub:'small', g:'icon', end:'right'})), …)`, `shut()`, `note(title, text)`, `sure(title, text, yes, f)`, `typed(title, value, label, f)`, `wrong(error)`
- `askBox('Hint…', text => …)` a box to type or say something in; `chips([[value,'Name'],…], chosen, value => …)`; `tell('…')` starts a chat with Claude
- icons: `glyph('home')`, `ib('gear', 'What it does', onTap)`; names are the keys of `G` in shell.js
- `md(text)` Markdown to HTML; `kept(key, else)` / `keep(key, value)` remember on this phone; `mine('data.json', {})` / `A.write('data.json', text)` a file next to the screens
- `nav('name.html')` the bottom bar; `page.on = {shown() {…}}` each time the screen comes back
- `await call('exec', 'command')` runs in the terminal's shell and gives its output, or throws `{code, text}`. `u '…'` in front runs it in Ubuntu, where the person's projects are (`/root/…`).
- `JSON.parse(await call('list', '/sdcard/Download')).files` = `[{name, path, dir, size, when}]` · `JSON.parse(await call('text', path)).text` · `await call('save', path, text)`
- `A.run('Tab name', 'command')` in a terminal tab · `A.show('files.html', '/path/to/file')` opens any file · `A.show('claude.html', JSON.stringify({ask:'…'}))` asks Claude · `A.web('Name', 'http://127.0.0.1:8000/')` · `A.copy(text)` · `A.play(path, 'Title')` plays sound that goes on when the screen is left · `A.open(JSON.stringify(tile))` what a tap on that tile does

## A tile

`{"name":"Photos","group":"Make and play","kind":"tool","glyph":"photo","color":"green","what":"http://127.0.0.1:8781/","port":8781,"start":"u photo","stop":"u photo stop","u":1}`

`kind`: `run` (what = a command, in a tab) · `quiet` (a command without a tab) · `page` (a screen here) · `web` (an address) · `tool` (a web tool on this phone: started when its `port` is closed, ended after it is left unless `"keep":1`; `"adb":1` when it needs the phone link) · `app` (package name) · `screen` (a part of Shell) · `linux`. `u:1` = needs Ubuntu. `color`: blue green orange red purple pink teal yellow gray ink.

## A new screen

```html
<!doctype html><html lang="en"><head><meta charset="utf-8"><title>Weather</title>
<meta http-equiv="Content-Security-Policy" content="default-src 'none';script-src file: 'unsafe-inline';style-src file: 'unsafe-inline';img-src file: data: blob:;font-src file:">
<meta name="viewport" content="width=device-width,initial-scale=1,viewport-fit=cover,user-scalable=no"><link rel="stylesheet" href="shell.css"></head><body>
<div class="scroll"><header class="hero"><h1>Weather</h1></header><main></main></div>
<script src="shell.js"></script><script>
nav('weather.html')
page.on = { shown() { load() } }
async function load() { try { $('main').replaceChildren(card(row(await call('exec', 'date'), () => {}))) } catch (e) { wrong(e) } }
load()
</script></body></html>
```

`shell.js` adds `mine.css` and `mine.js` by itself.
