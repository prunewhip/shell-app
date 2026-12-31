// What every page of the app shares. A page is one HTML file that loads shell.css and this.
//   call('list', path)       a method of window.Android (Bridge.java) that answers: a promise of text
//   A.show('files.html', m)  one that does not
//   page.on = {shown, ready, sessions, hidden, behind}   what the app tells the page
// A changed page is first tried out of sight (#test, OwnPage.test): it may look, and do nothing
const A = location.hash == '#test' ? new Proxy({}, { get: (_, k) => (...a) => ['state', 'read', 'original', 'now', 'sessions'].includes(k) ? Android[k](...a) : '' }) : window.Android, $ = s => document.querySelector(s)
const mk = (t, p = {}, ...k) => { const e = Object.assign(document.createElement(t), p); e.append(...k.filter(x => x != null && x !== false)); return e }
const waiting = {}; let asked = 0
const call = (name, ...a) => new Promise((ok, no) => { const id = 'r' + ++asked; waiting[id] = [ok, no]; A[name](id, ...a) })
window.reply = (id, code, text) => { const w = waiting[id]; delete waiting[id]; if (w) code >= 200 && code < 300 ? w[0](text) : w[1]({ code, text }) }
const page = { on: {} }
window.onShell = what => { if (what == 'now') return now.draw(); if (what == 'shown') { look(); now.draw(); document.body.animate([{ opacity: .35, transform: 'translateY(9px)' }, { opacity: 1, transform: 'none' }], { duration: 230, easing: 'cubic-bezier(.2,.85,.25,1)' }) } if (what == 'hidden' || what == 'behind') { ears.off(); now.rest() } page.on[what] && page.on[what]() }
const kept = (k, d) => { try { return JSON.parse(localStorage[k]) ?? d } catch { return d } }, keep = (k, v) => { localStorage[k] = JSON.stringify(v) }
const state = () => JSON.parse(A.state())
const mine = (f, d) => { try { return JSON.parse(A.read(f)) || d } catch { return d } }

// ---- drawings (24x24 lines)
const G = {
  menu: 'M4 7h16M4 12h11M4 17h16', pen: 'M12 20H5V6h8M9.500 14.500l1-3.500L18 3.500l2.500 2.500-7.500 7.500Z', plus: 'M12 5v14M5 12h14', minus: 'M5 12h14', x: 'm6 6 12 12M18 6 6 18', up: 'M12 19V5M6 11l6-6 6 6', down: 'M12 5v14M6 13l6 6 6-6', back: 'm15 5-7 7 7 7', next: 'm9 5 7 7-7 7', stop: 'M7 7h10v10H7Z', dots: 'M5 12h.01M12 12h.01M19 12h.01',
  car: 'M5 17v2M19 17v2M3.500 17h17v-4.500L18.500 11 17 6.500A1.500 1.500 0 0 0 15.600 5.500H8.400A1.500 1.500 0 0 0 7 6.500L5.500 11l-2 1.500ZM5.500 11h13M7 14h1.500M15.500 14H17', mic: 'M12 3a3 3 0 0 0-3 3v5a3 3 0 0 0 6 0V6a3 3 0 0 0-3-3ZM5.500 11a6.500 6.500 0 0 0 13 0M12 17.500V21', wave: 'M4 10v4M8 7v10M12 4v16M16 8v8M20 10.500v3', search: 'M11 4a7 7 0 1 0 0 14 7 7 0 0 0 0-14ZM20 20l-4-4', copy: 'M9 9h11v11H9ZM5 15H4V4h11v1', say: 'M4 9.500v5h4l5 4v-13l-5 4ZM16.500 9a4.500 4.500 0 0 1 0 6', pin: 'M9 4h6l-1 6 3 3H7l3-3ZM12 13v7', share: 'M12 15V4M8 8l4-4 4 4M5 13v7h14v-7', ok: 'm5 12.500 4.500 4.500L19 7.500', edit: 'M4 20h4L19 9l-4-4L4 16Z', eye: 'M2.500 12C6 6.500 18 6.500 21.500 12 18 17.500 6 17.500 2.500 12ZM12 14.500a2.500 2.500 0 1 0 0-5 2.500 2.500 0 0 0 0 5Z', play: 'M8 5v14l11-7Z', doc: 'M6 3h8l4 4v14H6ZM14 3v4h4', zip: 'M6 3h12v18H6ZM12 3v3M12 8v2M12 12v5',
  term: 'm5 7 5 5-5 5M12.500 17.500H19', glasses: 'M3 10h18M5 10v3a3.500 3.500 0 0 0 7 0 3.500 3.500 0 0 0 7 0v-3', ear: 'M12 3v18M8 7v10M16 7v10M4 10v4M20 10v4', pod: 'M12 14a3 3 0 1 0 0-6 3 3 0 0 0 0 6ZM10.500 17h3l-.6 4h-1.800ZM6.500 16.500a7.500 7.500 0 1 1 11 0',
  pause: 'M8.500 5.500v13M15.500 5.500v13', back15: 'M4.500 12a7.500 7.500 0 1 0 2.600-5.700M4.500 3.500V8H9M10 10.500v5M13.500 15.200c2 .8 3-.4 3-1.500 0-1.300-1.500-1.900-2.800-1.200l.3-2h2.200', on30: 'M19.500 12a7.500 7.500 0 1 1-2.600-5.700M19.500 3.500V8H15M8.300 10.700c1.600-.8 2.700.2 2.300 1.300-.2.600-.8.900-1.500.9.900 0 1.700.4 1.700 1.300 0 1.300-1.500 1.700-2.700 1M14.800 10.300c-1.100 0-1.600 1.200-1.600 2.600s.5 2.600 1.600 2.600 1.600-1.200 1.600-2.600-.5-2.600-1.600-2.600Z', wand: 'm4 20 10.500-10.500M12.500 7.500l4 4M17 3v4M15 5h4M7 4v3M5.500 5.500h3M19.500 13.500v3M18 15h3', undo: 'M9 5 4.500 9.500 9 14M5 9.500h9a5 5 0 0 1 0 10h-3',
  learn: 'm2.500 9 9.500-5 9.500 5-9.500 5ZM6.500 11.500V16c3 2.700 8 2.700 11 0v-4.500', chat: 'M4 5h16v11H11l-5 4v-4H4Z', music: 'M9 18V6l10-2v12M9 18a2.500 2.500 0 1 1-5 0 2.500 2.500 0 0 1 5 0ZM19 16a2.500 2.500 0 1 1-5 0 2.500 2.500 0 0 1 5 0Z',
  tv: 'M3 6h18v11H3ZM8.500 20.500h7', cast: 'M7 3h10v18H7ZM11 18h2', remote: 'M8 3h8v18H8ZM12 7h.01M11 11h.01M13 11h.01M11 14h.01M13 14h.01', globe: 'M12 3a9 9 0 1 0 0 18 9 9 0 0 0 0-18ZM3 12h18M12 3c5 5.500 5 12.500 0 18-5-5.500-5-12.500 0-18Z',
  cat: 'M5 20V6l4 3h6l4-3v14ZM9.500 14h.01M14.500 14h.01M11 17h2', speaker: 'M4 9.500v5h4l5 4v-13l-5 4ZM16.500 9a4.500 4.500 0 0 1 0 6M19 6.500a8 8 0 0 1 0 11', screen: 'M3 5h18v12H3ZM12 17v3M8 20h8M7 9l2.500 2L7 13',
  box: 'm12 3 8.500 4.500v9L12 21l-8.500-4.500v-9ZM3.500 7.500 12 12l8.500-4.500M12 12v9', spark: 'M12 3v6M12 15v6M3 12h6M15 12h6M5.600 5.600l4.300 4.300M14.100 14.100l4.300 4.300M18.400 5.600l-4.300 4.300M9.900 14.100l-4.300 4.300', film: 'M3 5h18v14H3ZM7.500 5v14M16.500 5v14M3 12h18',
  photo: 'M3 5h18v14H3ZM8.500 11a1.500 1.500 0 1 0 0-3 1.500 1.500 0 0 0 0 3ZM4 18l5.500-5 4 3.500L17 13l4 4', game: 'M6 8h12a4 4 0 0 1 4 4.500c-.3 3-2 5-4 5-1.500 0-2-2-3.500-2h-5c-1.500 0-2 2-3.500 2-2 0-3.700-2-4-5A4 4 0 0 1 6 8ZM8 10.500v3M6.500 12h3M16 11.500h.01M17.500 13h.01',
  chart: 'M4 20V4M4 20h16M8 16v-4M12.500 16V8M17 16v-6', key: 'M14 14a5 5 0 1 0-4.500-3L3 17.500V21h4v-2.500h2.500V16l1.500-1.500c.9.300 1.900 0 3-.5ZM15.500 8.500h.01', home: 'm4 11 8-7 8 7v9h-5.500v-5.500h-5V20H4Z', gear: 'M12 15a3 3 0 1 0 0-6 3 3 0 0 0 0 6ZM12 2.500v3M12 18.500v3M2.500 12h3M18.500 12h3M5.300 5.300l2.100 2.100M16.600 16.600l2.100 2.100M18.700 5.300l-2.100 2.100M7.400 16.600l-2.100 2.100', star: 'm12 3.500 2.600 5.400 5.900.8-4.300 4.100 1 5.900-5.200-2.800-5.200 2.800 1-5.900L3.500 9.700l5.900-.8Z', folder: 'M3 6h6l2 2.500h10V19H3Z', chip: 'M7 7h10v10H7ZM10 3v4M14 3v4M10 17v4M14 17v4M3 10h4M3 14h4M17 10h4M17 14h4' }
const svg = g => `<svg class="g" viewBox="0 0 24 24" aria-hidden="true"><path d="${G[g] || G.star}"/></svg>`
const glyph = g => mk('i', { innerHTML: svg(g) }).firstChild
const ib = (g, says, f, cls = '') => mk('button', { className: 'ib ' + cls, innerHTML: svg(g), ariaLabel: says, onclick: f })

// ---- sheets
document.body.append(mk('div', { id: 'shade', onclick: () => shut() }), mk('div', { id: 'sheet', role: 'dialog' }))
const shut = () => { ears.off(); document.body.classList.remove('up'); page.sheet = '' }
const sheet = (...k) => { page.sheet = ''; $('#sheet').replaceChildren(...k.filter(Boolean)); $('#sheet').scrollTop = 0; document.body.classList.add('up') }
const head = t => mk('h3', { textContent: t }), card = (...k) => mk('div', { className: 'card' }, ...k), cap = t => mk('h2', { className: 'cap', textContent: t })
const row = (t, f, o = {}) => mk('button', { className: 'row ' + (o.cls || ''), onclick: f }, o.g ? glyph(o.g) : null, mk('span', {}, t, o.sub ? mk('small', { textContent: o.sub }) : ''), o.end ? mk('em', { textContent: o.end, className: o.good ? 'ok' : '' }) : null)
const big = (t, f, cls = '') => mk('button', { className: 'big ' + cls, textContent: t, onclick: f })
const chips = (all, now, f, cls = '') => { const w = mk('div', { className: 'chips ' + cls }); for (const [v, t] of all) w.append(mk('button', { textContent: t, className: v === now ? 'on' : '', onclick: e => { w.querySelectorAll('.on').forEach(x => x.classList.remove('on')); e.target.classList.add('on'); f(v) } })); return w }
const note = (h, t, ...more) => sheet(head(h), mk('p', { className: 't', textContent: t }), ...more, more.length ? null : big('OK', shut))
const sure = (h, t, yes, f) => note(h, t, mk('div', { className: 'two' }, big('Cancel', shut, 'soft'), big(yes, () => { shut(); f() })))
const typed = (h, value, label, f) => { const i = mk('input', { value }); sheet(head(h), card(mk('label', {}, label, i)), big('Save', () => { shut(); f(i.value.trim()) })); i.focus() }
const wrong = e => { let t = String(e && e.text || e && e.message || e).trim(); try { t = JSON.parse(t).error || t } catch { } note('That did not work', t.slice(-900) || 'No reason was given.') }

// ---- speaking instead of typing: what is said goes into a field; then() runs when it is all there
const voice = () => ({ voice: '', rate: 1, online: false, ...mine('voice.json', {}) }), setVoice = o => A.write('voice.json', JSON.stringify({ ...voice(), ...o }))
const ears = {
  el: null,
  start(el, btn, then) { if (this.el) return this.off(); Object.assign(this, { el, btn, then, base: el.value.trim() }); btn.classList.add('hears'); A.listen(voice().online) },
  off() { if (!this.el) return; this.btn.classList.remove('hears'); this.el = null; A.enough(); setTimeout(() => this.el || A.hush(), 600) },
  put(t) { this.el.value = (this.base ? this.base + ' ' : '') + t; this.el.dispatchEvent(new Event('input')); this.el.scrollTop = 1e6 },
  heard(what, d) {
    if (!this.el) return
    if (what == 'partial') this.put(d)
    else if (what == 'final') { this.put(d); this.base = this.el.value; if (this.then) { const f = this.then; this.off(); f() } else A.listen(voice().online) }
    else if (what == 'quiet') this.off(); else if (what == 'failed') { this.off(); note('No voice', d) } else if (what == 'pack') { this.off(); pack(d) }
  }
}
window.onVoice = (what, d) => page.voice && page.voice(what, d) || ears.heard(what, d)
const pack = why => note('Speech on this phone', why == 'missing' ? 'Android can understand you without the internet once it has its speech pack. It gets it only if you want it.' : 'This phone cannot do it without the internet. Google’s online service can; it then hears what you say to it.', why == 'missing' ? big('Get the speech pack', () => { setVoice({ online: false }); A.fetchPack(); note('On its way', 'Android is getting its speech pack. Try the microphone again in a minute.') }) : '', mk('div', { style: 'height:10px' }), big('Use Google online', () => { setVoice({ online: true }); shut() }, 'soft'))
/** A field to type or say something in; f gets it. */
const askBox = (hint, f, value = '') => {
  const t = mk('textarea', { rows: 1, placeholder: hint, value, autocapitalize: 'sentences' }), grow = () => { t.style.height = 'auto'; t.style.height = t.scrollHeight + 'px' }
  const send = () => { const v = t.value.trim(); if (v) { ears.off(); t.blur(); f(v) } }, mic = ib('mic', 'Say it', () => ears.start(t, mic))
  t.oninput = grow; t.onkeydown = e => { if (e.key == 'Enter' && !e.shiftKey) { e.preventDefault(); send() } }; setTimeout(grow)
  return Object.assign(mk('div', { className: 'ask' }, t, mic, mk('button', { className: 'orb', ariaLabel: 'Send', innerHTML: svg('up'), onclick: send })), { field: t })
}
const tell = text => { shut(); A.show('claude.html', JSON.stringify({ ask: text })) }  // a new chat that begins with this

// ---- what the app can make for you: a few taps instead of a long sentence
// The Ubuntu of the old Termux moves into this app (share/shell/move.py); waits: Termux has begun already
const moving = waits => sheet(head('Bring everything from Termux'), mk('p', { className: 't', textContent: 'Your Ubuntu moves into this app: Claude with its chats, Linux and all your projects. It takes 10 to 20 minutes, and Claude rests until it is done.\n\nEach file is checked here before the old one goes. You can pause or stop whenever you like and go on later. Best while the phone charges.' + (waits === true ? '' : '\n\nAfter Start, open Termux and type:') }),
  waits === true ? null : mk('pre', { className: 'say', textContent: 'chats move' }), mk('div', { className: 'two' }, big('Not now', shut, 'soft'), big('Start', () => { shut(); A.run('Moving in', 'move-in') })))
const makers = {
  podcast(about = '') { let min = 10, how = ''; sheet(head('Make a podcast'), askBox('What about?', v => tell(`Make me a podcast about: ${v}. About ${min} minutes${how ? ', ' + how : ''}.`), about), cap('How long'), chips([[5, '5 min'], [10, '10 min'], [20, '20 min'], [40, '40 min']], 10, v => min = v), cap('How'), chips([['', 'Two hosts'], ['as an interview with an expert', 'Interview'], ['told as a story', 'Story'], ['as a calm lecture by one voice', 'Lecture'], ['as a short news briefing', 'News']], '', v => how = v)) },
  lesson() { let min = 12; sheet(head('Make a lesson'), mk('p', { className: 't', textContent: 'An episode for the car, with a quiz that is asked aloud.' }), askBox('What do you want to learn?', v => tell(`Make me the next lesson about: ${v}. About ${min} minutes, with its quiz.`)), cap('How long'), chips([[8, '8 min'], [12, '12 min'], [20, '20 min']], 12, v => min = v)) },
  screen() { sheet(head('Make a new screen'), mk('p', { className: 't', textContent: 'Say what it should show or do. It gets its own icon on Home.' }), askBox('A shopping list, a timer for tea…', v => { shut(); A.change(document.title, 'Make a new screen, with its icon on Home: ' + v) })) }
}

// ---- Claude changes the app: say what should be different, see it, take it back
const changer = async () => {
  const ideas = { Home: ['Bigger icons', 'Put what I use most first', 'Lighter colours'], Claude: ['Bigger text', 'Lighter colours'], Files: ['Bigger pictures', 'Show Downloads first'] }[document.title] || ['Bigger text', 'Lighter colours']
  const go = v => { shut(); A.change(document.title, v) }, past = mk('div')
  sheet(head('Change this app'), mk('p', { className: 't', textContent: 'Say what should be different. Claude changes it, and you can take it back.' }), askBox('Make the text bigger…', go), chips(ideas.map(x => [x, x]), 0, go), past)
  const all = JSON.parse(await call('changes')); if (!all.length) return
  past.append(cap('What was changed'), card(...all.slice(0, 12).map(c => row(c.wish, () => sure('Take this back?', `“${c.wish}”\nIt goes back to how it was before${c.later ? ', and so does what was changed after it' : ''}.`, 'Take it back', () => call('undo', c.n).catch(wrong)), { g: 'undo', sub: when(c.when) }))), card(row('Everything as it came', () => sure('Everything as it came?', 'All screens go back to how they were when the app was new. Your chats, files and episodes stay.', 'Yes, all of it', () => call('asItCame', '').catch(wrong)), { cls: 'red' })))
}

// ---- what goes on now, over the bar on every page: with pause, play and stop
const clock = ms => { const s = Math.max(0, Math.round(ms / 1000)), h = Math.floor(s / 3600), m = Math.floor(s / 60) % 60; return (h ? h + ':' + String(m).padStart(2, '0') : m) + ':' + String(s % 60).padStart(2, '0') }
const now = {
  timer: 0,
  all: () => { const own = page.local ? page.local() : []; try { return [...own, ...JSON.parse(A.now())] } catch { return own } },
  do: (x, what, n = 0) => x.do ? x.do(what) : A.control(x.id, what, n),
  at: x => Math.min(x.dur || 1e12, x.pos + (x.on ? Date.now() - x.at : 0)),
  sub(x) {
    const mb = b => Math.round(b / 1e6), left = x.left > 0 ? ` · ${Math.floor(x.left / 6e4) + 1} min left` : ''
    return x.kind == 'play' ? x.wait ? 'Waiting for the next words' : `${clock(this.at(x))} of ${clock(x.dur)}${x.early ? ' so far' : ''}` : x.kind == 'make' ? (x.on ? `Being made · ${Math.round(x.done * 100)}%${left}` : `Paused at ${Math.round(x.done * 100)}%`) + (x.waiting?.length ? ` · ${x.waiting.length} more after it` : '') : x.kind == 'fetch' ? `${mb(x.done)} of ${mb(x.size)} MB, only once` : x.sub || ''
  },
  part: x => x.kind == 'play' ? now.at(x) / (x.dur || 1) : x.kind == 'make' ? x.done : x.kind == 'fetch' ? x.done / x.size : 0,
  keys(x) {
    const b = (g, says, what, cls) => ib(g, says, () => this.do(x, what), cls), go = cls => x.on ? b('pause', 'Pause', 'pause', cls) : b('play', x.kind == 'make' ? 'Go on' : 'Play', 'play', cls)
    return x.kind == 'play' || x.kind == 'make' || x.kind == 'aloud' ? [go, b('stop', 'Stop', 'stop')] : x.kind == 'claude' || x.kind == 'change' && x.on ? [b('stop', 'Stop', 'stop')] : []
  },
  pill(x, more) {
    const say = x.kind == 'note' || x.kind == 'change' && !x.on, k = glyph({ play: 'wave', aloud: 'say', make: 'pod', fetch: 'down', note: 'ear' }[x.kind] || 'spark'); k.classList.add('k')
    const w = mk('div', { className: 'pill' + (say ? ' say' : ' live'.repeat(x.kind == 'claude' || x.kind == 'change')), role: 'status' }, mk('button', { onclick: () => x.ask ? this.question(x) : x.kind == 'claude' ? A.show('claude.html', '') : say ? null : this.open() }, k, mk('span', {}, mk('b', { textContent: x.title }), mk('small', { textContent: x.ask ? 'Claude asks you something: tap here' : this.sub(x) }))))
    if (say) { if (x.undo) w.append(mk('button', { className: 'link', textContent: 'Undo', onclick: () => call('undo', x.undo).catch(wrong) })); if (x.act) w.append(mk('button', { className: 'link', textContent: x.act, onclick: () => A.control(x.id, 'act', 0) })); w.append(ib('ok', 'OK', () => A.control(x.id, 'ok', 0))) }
    else w.append(...this.keys(x).map(f => typeof f == 'function' ? f('') : f), more ? mk('button', { className: 'link', textContent: '+' + more, ariaLabel: `${more} more`, onclick: () => this.open() }) : '')
    if (['play', 'make', 'fetch'].includes(x.kind)) w.append(mk('i')); w.style.setProperty('--p', this.part(x)); return w
  },
  draw() {
    const all = this.all().filter(x => !(x.kind == 'claude' && document.title == 'Claude')), el = $('#now'); if (!el) return
    el.replaceChildren(...(all[0] ? [this.pill(all[0], all.length - 1)] : [])); if (page.sheet == 'now') this.fill()
    clearTimeout(this.timer); if (all.some(x => x.kind == 'play' && x.on)) this.timer = setTimeout(() => document.hidden || this.held || this.draw(), 1000)
  },
  rest() { clearTimeout(this.timer) },
  deck(x) {
    const d = mk('div', { className: 'deck' }, mk('b', { textContent: x.title }), mk('small', { textContent: this.sub(x) })), k = mk('div', { className: 'keys' }), key = (g, says, ms) => ib(g, says, () => this.do(x, 'by', ms))
    if (x.kind == 'play') {
      const r = mk('input', { type: 'range', min: 0, max: x.dur || 1, value: this.at(x), ariaLabel: 'Place in it' }), t = mk('span', { textContent: clock(this.at(x)) }), fill = () => r.style.setProperty('--v', r.value / r.max * 100 + '%'); fill()
      r.oninput = () => { this.held = 1; fill(); t.textContent = clock(r.value) }; r.onchange = () => { this.held = 0; this.do(x, 'seek', Math.round(r.value)) }
      d.append(r, mk('div', { className: 'time' }, t, mk('span', { textContent: clock(x.dur) })))
    } else if (x.kind == 'make' || x.kind == 'fetch') { const b = mk('div', { className: 'bar' }); b.style.setProperty('--p', this.part(x)); d.append(b) }
    const [go, stop] = [...this.keys(x), null, null]
    if (x.kind == 'play') k.append(key('back15', 'Back 15 seconds', -15000), go('go'), key('on30', 'On 30 seconds', 30000), stop); else if (typeof go == 'function') k.append(go('go'), stop); else if (go) k.append(go)
    if (k.children.length) d.append(k)
    if (x.kind == 'make' && x.made > 9000 && !this.all().some(y => y.kind == 'play')) d.append(mk('div', { style: 'height:14px' }), big('Listen while it is made', () => A.play(x.path, x.title), 'soft'))
    return d
  },
  open() { sheet(head('Now'), mk('div', { id: 'decks' }), mk('div', { id: 'progs' })); page.sheet = 'now'; this.fill(); this.programs() },
  fill() { const all = this.all().filter(x => x.kind != 'note' && (x.on !== false || x.kind != 'change')); $('#decks')?.replaceChildren(...(all.length ? all.map(x => card(this.deck(x))) : [mk('p', { className: 't', textContent: 'Nothing is playing or being made.' })])) },
  async programs() {
    const all = JSON.parse(await call('running')).filter(x => x.stop).sort((a, b) => b.mb - a.mb); if (page.sheet != 'now' || !all.length) return
    $('#progs').replaceChildren(cap('Programs that are on'), card(...all.map(x => row(x.name, () => sure('Stop ' + x.name + '?', 'What it is doing now ends.', 'Stop it', async () => { await call('stop', x.stop).catch(wrong); setTimeout(() => this.open(), 900) }), { sub: Math.round(x.mb) + ' MB of memory', end: 'Stop' }))))
  },
  question(x) {
    const got = {}, all = x.ask.questions, next = i => { if (i == all.length) { shut(); A.answer(JSON.stringify({ rid: x.ask.rid, answers: got })); return } const q = all[i], say = v => { got[q.question] = v; next(i + 1) }
    sheet(head(q.question), card(...q.options.map(o => row(o.label, () => say(o.label), { sub: o.description }))), askBox('Something else…', say)) }
    next(0)
  }
}

// ---- the way to everywhere, at the bottom of every page; out of the way while the keyboard is up
const VOX = 'scouterkit.ssh.', NAV = [['Home', 'home', 'index.html'], ['Files', 'folder', 'files.html'], ['Claude', 'spark', 'claude.html'], ['Terminal', 'term', () => A.terminal(-1)], ['Vox', 'glasses', () => A.screen(VOX + 'MainActivity')]]
const nav = here => {
  const n = mk('nav', {}, ...NAV.map(([name, g, to]) => {
    const b = mk('button', { className: (to == here ? 'now ' : '') + (name == 'Claude' ? 'mid' : ''), ariaLabel: name, onclick: () => typeof to == 'function' ? to() : to == here ? page.again && page.again() : A.show(to, '') }, glyph(g), name == 'Claude' ? '' : name)
    let t; if (name == 'Claude') { b.onpointerdown = () => t = setTimeout(() => { t = 0; navigator.vibrate && navigator.vibrate(12); A.show('claude.html', '{"voice":true}') }, 520); b.onpointerup = b.onpointerleave = () => clearTimeout(t); b.oncontextmenu = e => e.preventDefault() } // held: talk
    return b
  }))
  document.body.append(mk('div', { className: 'dock' }), mk('div', { id: 'now' }), n); let tall = innerHeight; addEventListener('resize', () => { tall = Math.max(tall, innerHeight); document.body.classList.toggle('typing', innerHeight < tall * .8) }); now.draw()
}

// ---- dark or light ("auto" follows the phone), and how large everything is
const look = () => {
  const l = mine('look.json', {}), phone = state(), light = l.theme == 'light' || l.theme == 'auto' && !phone.dark
  document.documentElement.classList.toggle('light', light); const size = l.text || Math.min(1.3, Math.max(.95, phone.text || 1)); document.body.style.zoom = size
  document.body.classList.toggle('large', innerWidth / size < 300) // little room: see .large
  for (const e of document.querySelectorAll('[data-hint]')) e.placeholder = e.dataset.hint.split('|')[innerWidth / size < 340 ? 1 : 0]
  paintBars(); return light
}
const paintBars = (v = '--bg') => A.look(getComputedStyle(document.documentElement).getPropertyValue(v).trim(), document.documentElement.classList.contains('light'))
look()

// ---- files: what each kind is
const KINDS = { video: 'mp4 m4v webm mkv mov 3gp', picture: 'jpg jpeg png gif webp svg bmp avif heic heif ico', audio: 'mp3 m4a aac ogg opus flac wav', pdf: 'pdf', md: 'md markdown', sheet: 'csv tsv', page: 'html htm', zip: 'zip apk jar gz tgz xz bz2 zst tar 7z', office: 'docx doc xlsx xls pptx ppt odt ods epub',
  text: 'txt log json jsonl xml yaml yml toml ini conf cfg properties srt vtt ass sh bash py js mjs ts tsx jsx css java kt kts gradle c h cpp hpp cc rs go rb php sql lua r pl diff patch env gitignore service desktop tex' }
const ending = n => (n.match(/\.([^./]+)$/) || [])[1]?.toLowerCase() || '', kind = n => { const e = ending(n); return Object.keys(KINDS).find(k => KINDS[k].split(' ').includes(e)) || (e ? 'other' : 'text') }
const KINDG = { video: 'film', picture: 'photo', audio: 'music', pdf: 'doc', md: 'doc', sheet: 'chart', page: 'globe', zip: 'zip', office: 'doc', text: 'doc', other: 'box' }
const size = b => b > 1e9 ? (b / 1e9).toFixed(1) + ' GB' : b > 1e6 ? (b / 1e6).toFixed(b > 1e7 ? 0 : 1) + ' MB' : b > 1e3 ? Math.round(b / 1e3) + ' KB' : b + ' B'
const when = ms => { const d = new Date(ms), n = new Date, days = Math.round((new Date(n.getFullYear(), n.getMonth(), n.getDate()) - new Date(d.getFullYear(), d.getMonth(), d.getDate())) / 864e5); return days <= 0 ? d.toLocaleTimeString([], { hour: 'numeric', minute: '2-digit' }) : days == 1 ? 'Yesterday' : days < 7 ? d.toLocaleDateString([], { weekday: 'long' }) : d.toLocaleDateString([], { month: 'short', day: 'numeric', ...(d.getFullYear() == n.getFullYear() ? {} : { year: 'numeric' }) }) }
const fileUrl = p => 'file://' + p.split('/').map(encodeURIComponent).join('/')

// ---- Markdown. All of it is escaped before anything becomes HTML.
const esc = s => s.replace(/[&<>"]/g, c => ({ '&': '&amp;', '<': '&lt;', '>': '&gt;', '"': '&quot;' }[c]))
const WORDS = /\b(?:async|await|break|case|catch|class|const|continue|def|del|do|done|elif|else|esac|export|extends|fi|final|finally|for|from|fun|function|if|import|in|interface|let|local|new|not|null|None|override|package|pass|private|public|return|self|static|struct|super|switch|then|this|throw|true|false|True|False|try|val|var|void|when|while|with|yield)\b/
const CODE = new RegExp('((?:^|\\s)(?:\\/\\/|#(?!!)).*$|\\/\\*[\\s\\S]*?\\*\\/|<!--[\\s\\S]*?-->)|("(?:\\\\.|[^"\\\\\\n])*"|\'(?:\\\\.|[^\'\\\\\\n])*\'|`(?:\\\\.|[^`\\\\])*`)|(' + WORDS.source + ')|(\\b\\d[\\w.]*\\b)', 'gm')
const colour = s => s.length > 60000 ? esc(s) : (() => { let h = '', at = 0; for (const m of s.matchAll(CODE)) { h += esc(s.slice(at, m.index)) + `<span class="${m[1] ? 'c' : m[2] ? 's' : m[3] ? 'k' : 'n'}">${esc(m[0])}</span>`; at = m.index + m[0].length } return h + esc(s.slice(at)) })()
const isPath = s => /^(~|\/|file:\/\/)[^\s*?]*[^\s*?/.]\.[A-Za-z0-9]{1,8}(:\d+)?$/.test(s)
function inline(s) {
  const held = [], hold = h => '\u0001' + (held.push(h) - 1) + '\u0002'
  const link = (u, t) => /^(https?:|mailto:|file:|\/|~)/.test(u) ? hold(`<a data-u="${u}">${t}</a>`) : t
  s = s.replace(/[\u0001\u0002]/g, '').replace(/(`+)([^`]|[^`][\s\S]*?[^`])\1(?!`)/g, (m, t, c) => hold(isPath(c.trim()) ? `<code class="path" data-u="${esc(c.trim())}">${esc(c)}</code>` : `<code>${esc(c.trim() ? c.replace(/^ (.*) $/, '$1') : c)}</code>`))
  s = s.replace(/\\([\\`*_{}[\]()#+.!|~>-])/g, (m, c) => hold(esc(c)))
  s = esc(s).replace(/!?\[((?:[^[\]]|\[[^\]]*\])*)\]\(\s*((?:[^()\s]|\([^()\s]*\))+)(?:\s+&quot;.*?&quot;)?\s*\)/g, (m, t, u) => link(u, t || u))
  s = s.replace(/https?:\/\/[^\s<>\u0001\u0002]*[^\s<>\u0001\u0002.,;:!?)\]'"*]/g, u => link(u.replace(/&(gt|lt|quot);.*$/, ''), u))
  s = s.replace(/\*\*(?=\S)([\s\S]*?\S)\*\*/g, '<b>$1</b>').replace(/(^|[^\w*])\*(?=[^\s*])([^*]*?[^\s*])\*(?![\w*])/g, '$1<i>$2</i>').replace(/(^|[^\w])__(?=\S)([\s\S]*?\S)__(?!\w)/g, '$1<b>$2</b>').replace(/(^|[^\w])_(?=[^\s_])([^_]*?[^\s_])_(?!\w)/g, '$1<i>$2</i>').replace(/~~(?=\S)([\s\S]*?\S)~~/g, '<s>$1</s>')
  for (let i = 0; i < 6 && s.includes('\u0001'); i++) s = s.replace(/\u0001(\d+)\u0002/g, (m, n) => held[n] || '')
  return s
}
const codeBox = (text, lang, plain) => `<div class="code"><div class="cap"><span>${esc(lang || 'text')}</span><button data-copy>Copy</button></div><pre class="sel">${plain || /^(text|txt|log)?$/.test(lang) ? esc(text) : colour(text)}</pre></div>`
const cells = l => l.trim().replace(/^\||\|$/g, '').split(/(?<!\\)\|/).map(c => c.trim().replace(/\\\|/g, '|'))
const RULE = /^\s*([-*_])(\s*\1){2,}\s*$/, ITEM = /^(\s*)([-*+]|\d{1,9}[.)])(\s+)(.*)$/, FENCE = /^(\s*)(`{3,}|~{3,})\s*([\w+#.-]*)[^`]*$/, TABLE = /^\s*\|?\s*:?-+:?\s*(\|\s*:?-+:?\s*)*\|?\s*$/
function blocks(L) {
  let h = '', i = 0, m
  while (i < L.length) {
    const l = L[i]
    if (!l.trim()) { i++; continue }
    if (m = l.match(FENCE)) {
      const c = [], end = new RegExp('^\\s*' + (m[2][0] == '`' ? '`' : '~') + '{' + m[2].length + ',}\\s*$')
      for (i++; i < L.length && !end.test(L[i]); i++) c.push(L[i].startsWith(m[1]) ? L[i].slice(m[1].length) : L[i].trimStart())
      i++; h += codeBox(c.join('\n'), m[3]); continue
    }
    if (m = l.match(/^\s{0,3}(#{1,6})\s+(.*?)\s*#*\s*$/)) { h += `<h${Math.min(4, m[1].length)}>${inline(m[2])}</h${Math.min(4, m[1].length)}>`; i++; continue }
    if (RULE.test(l)) { h += '<hr>'; i++; continue }
    if (/^\s*>/.test(l)) { const q = []; while (i < L.length && /^\s*>/.test(L[i])) q.push(L[i++].replace(/^\s*> ?/, '')); h += `<blockquote>${blocks(q)}</blockquote>`; continue }
    if (l.includes('|') && L[i + 1]?.includes('-') && L[i + 1].includes('|') && TABLE.test(L[i + 1])) {
      h += `<div class="tab"><table><tr>${cells(l).map(c => `<th>${inline(c)}</th>`).join('')}</tr>`
      for (i += 2; i < L.length && L[i].includes('|') && L[i].trim(); i++) h += `<tr>${cells(L[i]).map(c => `<td>${inline(c)}</td>`).join('')}</tr>`
      h += '</table></div>'; continue
    }
    if (m = l.match(ITEM)) {
      const base = m[1].length, num = /\d/.test(m[2]), items = []; let loose = false
      while (i < L.length) {
        const t = L[i].match(ITEM)
        if (t && t[1].length <= base + 1 && !RULE.test(L[i])) { if (/\d/.test(t[2]) != num) break; items.push([t[4]]); items.at(-1).w = t[1].length + t[2].length + Math.min(4, t[3].length); i++; continue }
        if (!L[i].trim()) { const n = L[i + 1]; if (n && (n.match(/^\s*/)[0].length > base || ITEM.test(n) && n.match(ITEM)[1].length <= base + 1 && /\d/.test(n.match(ITEM)[2]) == num)) { items.at(-1).push(''); loose ||= !ITEM.test(n); i++; continue } break }
        const pad = L[i].match(/^\s*/)[0].length
        if (pad <= base && (FENCE.test(L[i]) || /^#{1,6}\s|^>/.test(L[i]) || RULE.test(L[i]))) break
        items.at(-1).push(L[i].slice(Math.min(pad, items.at(-1).w))); i++
      }
      const start = num ? parseInt(m[2]) : 1
      h += `<${num ? 'ol' : 'ul'}${num && start != 1 ? ` start="${start}"` : ''}>${items.map(x => { let b = blocks(x); if (!loose || (b.match(/<p>/g) || []).length == 1) b = b.replace(/^<p>([\s\S]*?)<\/p>/, '$1'); return `<li>${b.replace(/^\[( |x|X)\] /, (m, c) => c == ' ' ? '☐ ' : '☑ ')}</li>` }).join('')}</${num ? 'ol' : 'ul'}>`; continue
    }
    const p = [l]
    for (i++; i < L.length && L[i].trim() && !FENCE.test(L[i]) && !/^\s{0,3}(#{1,6}\s|>)/.test(L[i]) && !ITEM.test(L[i]) && !RULE.test(L[i]); i++) p.push(L[i])
    h += `<p>${p.map(x => inline(x.trimEnd())).join('<br>')}</p>`
  }
  return h
}
const md = s => blocks(s.replace(/\r/g, '').split('\n'))
// Copy buttons, links and file names work wherever such text is shown
document.addEventListener('click', e => {
  const b = e.target.closest('[data-copy]'), u = e.target.closest('[data-u]')
  if (b) { A.copy(b.closest('.code').querySelector('pre').textContent); b.textContent = 'Copied'; setTimeout(() => b.textContent = 'Copy', 1500) }
  else if (u) { const t = u.dataset.u; if (/^https?:/.test(t)) A.web(t.replace(/^https?:\/\/(www\.)?/, '').split('/')[0], t); else if (/^mailto:/.test(t)) A.outside(t); else A.show('files.html', t.replace(/^file:\/\//, '').replace(/:\d+$/, '')) }
})
// Marks words in what is shown
function light(el, words) {
  const ws = words.toLowerCase().match(/[\p{L}\p{N}]+/gu) || []; if (!ws.length) return
  const re = new RegExp('(?<![\\p{L}\\p{N}])(' + ws.join('|') + ')[\\p{L}\\p{N}]*', 'giu'), w = document.createTreeWalker(el, 4), all = []; while (w.nextNode()) all.push(w.currentNode)
  for (const n of all) { if (n.parentNode.closest('button')) continue; const t = n.textContent, f = document.createDocumentFragment(); let at = 0; for (const m of t.matchAll(re)) { f.append(t.slice(at, m.index), mk('mark', { textContent: m[0] })); at = m.index + m[0].length } if (at) { f.append(t.slice(at)); n.replaceWith(f) } }
}
// What is read aloud: no code, no addresses, no signs
const spoken = s => s.replace(/(`{3,}|~{3,})[\s\S]*?(\1|$)/g, ' (There is code on the screen.) ').replace(/!?\[([^\]]*)\]\([^)]*\)/g, '$1').replace(/https?:\/\/\S+/g, 'a link').replace(/^\s*\|?[\s:|-]+\|?\s*$/gm, '').replace(/\|/g, ', ').replace(/^\s*(#{1,6}|>|[-*+])\s+/gm, '').replace(/`([^`]*)`/g, '$1').replace(/[*_~]{1,3}(\S.*?\S|\S)[*_~]{1,3}/g, '$1').replace(/\s+/g, ' ').trim()
const sentences = s => (s.match(/[^.!?\n]+(?:[.!?]+(?=\s|$)|\n|$)|[.!?\n]+/g) || []).map(x => x.trim()).filter(x => /[\p{L}\p{N}]/u.test(x))

// ---- your own look and behaviour, over all of the above: mine.css and mine.js
document.head.append(mk('link', { rel: 'stylesheet', href: 'mine.css' })); addEventListener('DOMContentLoaded', () => document.body.append(mk('script', { src: 'mine.js' })))
