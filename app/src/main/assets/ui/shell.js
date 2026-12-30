// What every page of the app shares. A page is one HTML file that loads shell.css and this; it can be in ~/ui too.
//   call('list', path)       a method of window.Android (Bridge.java) that answers: a promise of text
//   A.show('files.html', m)  one that does not
//   page.on = {shown, ready, sessions, hidden, behind}   what the app tells the page
const A = window.Android, $ = s => document.querySelector(s)
const mk = (t, p = {}, ...k) => { const e = Object.assign(document.createElement(t), p); e.append(...k.filter(x => x != null)); return e }
const waiting = {}; let asked = 0
const call = (name, ...a) => new Promise((ok, no) => { const id = 'r' + ++asked; waiting[id] = [ok, no]; A[name](id, ...a) })
window.reply = (id, code, text) => { const w = waiting[id]; delete waiting[id]; if (w) code >= 200 && code < 300 ? w[0](text) : w[1]({ code, text }) }
const page = { on: {} }
window.onShell = what => page.on[what] && page.on[what]()
const kept = (k, d) => { try { return JSON.parse(localStorage[k]) ?? d } catch { return d } }, keep = (k, v) => { localStorage[k] = JSON.stringify(v) }
const mine = (f, d) => { try { return JSON.parse(A.read(f)) || d } catch { return d } }

// ---- drawings (24x24 lines)
const G = {
  menu: 'M4 7h16M4 12h11M4 17h16', pen: 'M12 20H5V6h8M9.500 14.500l1-3.500L18 3.500l2.500 2.500-7.500 7.500Z', plus: 'M12 5v14M5 12h14', x: 'm6 6 12 12M18 6 6 18', up: 'M12 19V5M6 11l6-6 6 6', down: 'M12 5v14M6 13l6 6 6-6', back: 'm15 5-7 7 7 7', next: 'm9 5 7 7-7 7', stop: 'M7 7h10v10H7Z', dots: 'M5 12h.01M12 12h.01M19 12h.01',
  mic: 'M12 3a3 3 0 0 0-3 3v5a3 3 0 0 0 6 0V6a3 3 0 0 0-3-3ZM5.500 11a6.500 6.500 0 0 0 13 0M12 17.500V21', wave: 'M4 10v4M8 7v10M12 4v16M16 8v8M20 10.500v3', search: 'M11 4a7 7 0 1 0 0 14 7 7 0 0 0 0-14ZM20 20l-4-4', copy: 'M9 9h11v11H9ZM5 15H4V4h11v1', say: 'M4 9.500v5h4l5 4v-13l-5 4ZM16.500 9a4.500 4.500 0 0 1 0 6', pin: 'M9 4h6l-1 6 3 3H7l3-3ZM12 13v7', share: 'M12 15V4M8 8l4-4 4 4M5 13v7h14v-7', ok: 'm5 12.500 4.500 4.500L19 7.500', edit: 'M4 20h4L19 9l-4-4L4 16Z', eye: 'M2.500 12C6 6.500 18 6.500 21.500 12 18 17.500 6 17.500 2.500 12ZM12 14.500a2.500 2.500 0 1 0 0-5 2.500 2.500 0 0 0 0 5Z', play: 'M8 5v14l11-7Z', doc: 'M6 3h8l4 4v14H6ZM14 3v4h4', zip: 'M6 3h12v18H6ZM12 3v3M12 8v2M12 12v5',
  term: 'm5 7 5 5-5 5M12.500 17.500H19', glasses: 'M3 10h18M5 10v3a3.500 3.500 0 0 0 7 0 3.500 3.500 0 0 0 7 0v-3', ear: 'M12 3v18M8 7v10M16 7v10M4 10v4M20 10v4', pod: 'M12 14a3 3 0 1 0 0-6 3 3 0 0 0 0 6ZM10.500 17h3l-.6 4h-1.800ZM6.500 16.500a7.500 7.500 0 1 1 11 0',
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
const shut = () => document.body.classList.remove('up')
const sheet = (...k) => { $('#sheet').replaceChildren(...k.filter(Boolean)); $('#sheet').scrollTop = 0; document.body.classList.add('up') }
const head = t => mk('h3', { textContent: t }), card = (...k) => mk('div', { className: 'card' }, ...k)
const row = (t, f, o = {}) => mk('button', { className: 'row ' + (o.cls || ''), onclick: f }, o.g ? glyph(o.g) : null, mk('span', {}, t, o.sub ? mk('small', { textContent: o.sub }) : ''), o.end ? mk('em', { textContent: o.end, className: o.good ? 'ok' : '' }) : null)
const note = (h, t, ...more) => sheet(head(h), mk('p', { className: 't', textContent: t }), ...more, more.length ? null : mk('button', { className: 'big', textContent: 'OK', onclick: shut }))
const sure = (h, t, yes, f) => note(h, t, mk('button', { className: 'big', textContent: yes, style: 'margin-bottom:10px', onclick: () => { shut(); f() } }), mk('button', { className: 'big soft', textContent: 'Cancel', onclick: shut }))
const typed = (h, value, label, f) => { const i = mk('input', { value }); sheet(head(h), card(mk('label', {}, label, i)), mk('button', { className: 'big', textContent: 'Save', onclick: () => { shut(); f(i.value.trim()) } })); i.focus() }
const wrong = e => note('That did not work', String(e && e.text || e && e.message || e).trim().slice(-900) || 'No reason was given.')

// ---- dark or light: "auto" follows the phone
const theme = () => { const t = mine('look.json', {}).theme || 'dark', l = t == 'light' || t == 'auto' && matchMedia('(prefers-color-scheme:light)').matches; document.documentElement.classList.toggle('light', l); return l }
const paintBars = (v = '--bg') => A && A.look(getComputedStyle(document.documentElement).getPropertyValue(v).trim(), theme())
theme()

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
// What is read aloud: no code, no addresses, no signs
const spoken = s => s.replace(/(`{3,}|~{3,})[\s\S]*?(\1|$)/g, ' (There is code on the screen.) ').replace(/!?\[([^\]]*)\]\([^)]*\)/g, '$1').replace(/https?:\/\/\S+/g, 'a link').replace(/^\s*\|?[\s:|-]+\|?\s*$/gm, '').replace(/\|/g, ', ').replace(/^\s*(#{1,6}|>|[-*+])\s+/gm, '').replace(/`([^`]*)`/g, '$1').replace(/[*_~]{1,3}(\S.*?\S|\S)[*_~]{1,3}/g, '$1').replace(/\s+/g, ' ').trim()
const sentences = s => (s.match(/[^.!?\n]+(?:[.!?]+(?=\s|$)|\n|$)|[.!?\n]+/g) || []).map(x => x.trim()).filter(x => /[\p{L}\p{N}]/u.test(x))
