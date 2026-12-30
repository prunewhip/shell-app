#!/usr/bin/env python3
"""The engine behind Shell's Claude screen: lists the past chats of Claude Code and runs it, for this phone only.

  chat.py serve         the server, on 127.0.0.1:8840 (every request needs the key in ~/.config/shell-chat/key);
                        it ends itself after 15 minutes without use (not with --stay)
  chat.py list [WORDS]  the past chats, newest first
  chat.py find WORDS    every place where that was said
  chat.py read ID       a chat's text, to read
  chat.py keep          brings the text archive up to date
  chat.py key           makes the key if there is none, and prints where it is
  chat.py link          a code for the Shell app, when Claude lives in another app's Ubuntu (10 minutes, one use);
                        starts the server when it is off

The text archive (~/.config/shell-chat/text.db) keeps what was said, both sides, without pictures and command output,
so it stays small. It outlives Claude Code's own files, which Claude Code removes after a while. Searching and reading
it never asks Claude anything: no tokens.

A chat is Claude Code's own session file (~/.claude/projects/*/*.jsonl), so a chat begun here can be continued in a
terminal with `claude --resume ID`, and the other way round. Nothing here changes or deletes those files.
"""
import hashlib
import hmac
import json
import os
import queue
import re
import secrets
import shutil
import socket
import sqlite3
import subprocess
import sys
import threading
import time
import uuid
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from urllib.parse import parse_qs, urlsplit

HOME = os.path.expanduser("~")
PORT = int(os.environ.get("SHELL_CHAT_PORT", 8840))
CONF = os.environ.get("SHELL_CHAT_CONF", f"{HOME}/.config/shell-chat")
PROJECTS = os.environ.get("SHELL_CHAT_PROJECTS", f"{HOME}/.claude/projects")
IDLE = float(os.environ.get("SHELL_CHAT_IDLE", 5 * 60))     # an unused Claude ends after this long, unless something it started still runs
GONE = float(os.environ.get("SHELL_CHAT_GONE", 15 * 60))    # and the server after this long without a request
MODES = {"default", "acceptEdits", "auto", "plan"}
MODELS = {"opus", "sonnet", "haiku", "fable"}
EFFORTS = {"low", "medium", "high", "xhigh", "max"}
ID = re.compile(r"[0-9a-f]{8}(-[0-9a-f]{4}){3}-[0-9a-f]{12}")
SPOKEN = ("The person is talking to you by voice and hears your reply read aloud. Answer in a few short, plain "
          "sentences, no lists, tables or code unless asked; say what you did and what matters.")


def private(path, text):
    os.makedirs(os.path.dirname(path), mode=0o700, exist_ok=True)
    part = f"{path}.{os.getpid()}.part"
    with os.fdopen(os.open(part, os.O_WRONLY | os.O_CREAT | os.O_TRUNC, 0o600), "w") as f:
        f.write(text)
    os.replace(part, path)


def key():
    p = f"{CONF}/key"
    try:
        return open(p).read().strip() or sys.exit(f"{p} is empty")
    except FileNotFoundError:
        k = secrets.token_urlsafe(32)
        private(p, k)
        return k


class Pairing:
    """One code at a time, for ten minutes, five tries, one use."""
    lock = threading.Lock()

    @staticmethod
    def new():
        code = f"{secrets.randbelow(10 ** 6):06d}"
        private(f"{CONF}/pair", json.dumps({"code": code, "until": time.time() + 600, "tries": 5}))
        return code

    @classmethod
    def use(cls, code):
        with cls.lock:
            try:
                p = json.load(open(f"{CONF}/pair"))
            except (OSError, ValueError):
                return False
            good = p["tries"] > 0 and time.time() < p["until"] and hmac.compare_digest(str(code).encode(), p["code"].encode())
            p["tries"] -= 1
            if good or p["tries"] <= 0 or time.time() >= p["until"]:
                os.unlink(f"{CONF}/pair")
            else:
                private(f"{CONF}/pair", json.dumps(p))
            return good


# ---- past chats

NOISE = re.compile(r"<(system-reminder|local-command-caveat|local-command-stdout|local-command-stderr|task-notification|"
                   r"command-message|command-args|persisted-output|bash-stdout|bash-stderr)\b[^>]*>.*?</\1>", re.S)
PASTED = re.compile(r"</?pasted_content[^>]*>")


def said(content):
    """What the person typed, without what Claude Code adds around it."""
    if isinstance(content, list):
        content = "\n".join(c.get("text", "") for c in content if isinstance(c, dict) and c.get("type") == "text")
    if not isinstance(content, str):
        return ""
    text = PASTED.sub("", NOISE.sub("", content))
    text = re.sub(r"<command-name>\s*(.*?)\s*</command-name>", r"\1", text, flags=re.S)
    text = re.sub(r"</?bash-input>", "", text).strip()
    if text.startswith(("[Request interrupted", "Caveat: ", "[SYSTEM NOTIFICATION", "This session is being continued")):
        return ""
    return text


def lines(path, start, end):
    with open(path, "rb") as f:
        f.seek(start)
        data = f.read(end - start)
    return data.split(b"\n")


def parsed(raw):
    try:
        d = json.loads(raw)
        return d if isinstance(d, dict) else None
    except ValueError:
        return None


class Chats:
    def __init__(self):
        self.lock = threading.Lock()
        self.index, self.names = {}, {}
        for name in ("index", "names"):
            try:
                setattr(self, name, json.load(open(f"{CONF}/{name}.json")))
            except (OSError, ValueError):
                pass

    def path(self, chat):
        if not ID.fullmatch(chat or ""):
            return None
        try:
            for d in os.scandir(PROJECTS):
                p = f"{d.path}/{chat}.jsonl"
                if os.path.isfile(p):
                    return p
        except OSError:
            pass
        return None

    @staticmethod
    def look(path, size):
        """First and last thing the person said, and the folder; reads the two ends only (some files are 500 MB)."""
        first = last = cwd = ""
        ends = [(0, min(size, 3_000_000))]
        if size > 3_000_000:
            ends.append((size - 600_000, size))
        for start, end in ends:
            got = lines(path, start, end)
            for raw in (got[1:] if start else got):
                if b'"user"' not in raw[:4000] and b'"last-prompt"' not in raw[:200]:
                    continue
                d = parsed(raw)
                if not d or d.get("isSidechain") or d.get("isMeta"):
                    continue
                cwd = d.get("cwd") or cwd
                text = d.get("lastPrompt") if d.get("type") == "last-prompt" else \
                    said((d.get("message") or {}).get("content")) if d.get("type") == "user" else ""
                text = said(text or "")
                if text and not text.startswith("/"):
                    first, last = first or text, text
        return {"first": first[:300], "last": last[:300], "cwd": cwd}

    @staticmethod
    def files():
        found = []
        try:
            for d in os.scandir(PROJECTS):
                if d.is_dir():
                    found += [(f.name[:-6], f.path) for f in os.scandir(d.path) if f.name.endswith(".jsonl") and ID.fullmatch(f.name[:-6])]
        except OSError:
            pass
        return found

    def all(self, words=""):
        out, keep, changed = [], {}, False
        with self.lock:
            for chat, path in self.files():
                try:
                    s = os.stat(path)
                except OSError:
                    continue
                seen = self.index.get(chat)
                if not seen or seen["size"] != s.st_size or seen["when"] != s.st_mtime:
                    seen = {"size": s.st_size, "when": s.st_mtime, **self.look(path, s.st_size)}
                    changed = True
                keep[chat] = seen
            for chat, seen in [*keep.items(), *((g["id"], g) for g in TEXTS.gone(keep))]:
                mine = self.names.get(chat, {})
                if mine.get("hidden") or not (seen["first"] or mine.get("name")):
                    continue
                title = mine.get("name") or " ".join(seen["first"].split())[:80]
                if all(w in f"{title} {seen['first']} {seen['last']} {seen['cwd']}".lower() for w in words.lower().split()):
                    out.append({"id": chat, "title": title, "last": " ".join(seen["last"].split())[:120], "when": seen["when"],
                                "cwd": seen["cwd"], "pinned": bool(mine.get("pinned")), "textOnly": chat not in keep})
            if changed or len(keep) != len(self.index):
                self.index = keep
                private(f"{CONF}/index.json", json.dumps(keep))
        return sorted(out, key=lambda c: (not c["pinned"], -c["when"]))

    def change(self, chat, **what):
        with self.lock:
            mine = self.names.setdefault(chat, {})
            mine.update({k: v for k, v in what.items() if k in ("name", "hidden", "pinned")})
            private(f"{CONF}/names.json", json.dumps(self.names, indent=1))

    def read(self, chat, before=None, want=40):
        """The messages before a place in the file (its end), read backwards in pieces; at least `want`, if there are."""
        path = self.path(chat)
        if not path:
            return None
        end = os.path.getsize(path) if before is None else min(before, os.path.getsize(path))
        items, results, pos, rest = [], {}, end, b""
        while pos > 0 and len(items) < want and end - pos < 48_000_000:
            start = max(0, pos - 1_000_000)
            got = lines(path, start, pos)
            got[-1] += rest
            rest = got.pop(0) if start else b""
            for raw in reversed(got):
                kind = raw[:6000]
                if len(raw) < 30 or not (b'"user"' in kind or b'"assistant"' in kind):
                    continue
                d = parsed(raw)
                if d and d.get("type") in ("user", "assistant") and not d.get("isSidechain") and not d.get("isMeta"):
                    items += reversed(shown(d, results))
            pos = start
        items.reverse()
        return {"items": items, "before": pos + len(rest) if pos or rest else 0}


class Texts:
    """What was said, word for word, in one small searchable file."""

    def __init__(self):
        os.makedirs(CONF, mode=0o700, exist_ok=True)
        path = f"{CONF}/text.db"
        os.close(os.open(path, os.O_WRONLY | os.O_CREAT, 0o600))
        self.lock = threading.RLock()
        self.db = sqlite3.connect(path, check_same_thread=False, timeout=20)
        self.db.executescript("""
            PRAGMA journal_mode=WAL; PRAGMA synchronous=NORMAL;
            CREATE TABLE IF NOT EXISTS said(id INTEGER PRIMARY KEY, chat TEXT, uid TEXT, who TEXT, at TEXT, text TEXT, UNIQUE(chat, uid));
            CREATE TABLE IF NOT EXISTS files(chat TEXT PRIMARY KEY, pos INTEGER, at REAL, first TEXT, last TEXT, cwd TEXT);
            CREATE VIRTUAL TABLE IF NOT EXISTS words USING fts5(text, content='said', content_rowid='id', tokenize='unicode61 remove_diacritics 2');
            CREATE TRIGGER IF NOT EXISTS said_in AFTER INSERT ON said BEGIN INSERT INTO words(rowid, text) VALUES (new.id, new.text); END;""")

    def keep(self, chat, path):
        """Adds what is new in one session file since the last time."""
        size, when = os.path.getsize(path), os.path.getmtime(path)
        with self.lock:
            row = self.db.execute("SELECT pos, first, last, cwd FROM files WHERE chat=?", (chat,)).fetchone()
        pos, first, last, cwd = row or (0, "", "", "")
        if pos > size:
            pos = 0  # written anew: what is already kept stays, the same lines are not kept twice
        if pos == size:
            return 0
        new = []
        with open(path, "rb") as f:
            f.seek(pos)
            for raw in f:
                if not raw.endswith(b"\n"):
                    break  # still being written
                pos += len(raw)
                kind = raw[:6000]
                if not (b'"user"' in kind or b'"assistant"' in kind):
                    continue
                d = parsed(raw)
                if not d or d.get("type") not in ("user", "assistant") or d.get("isSidechain") or d.get("isMeta"):
                    continue
                cwd = d.get("cwd") or cwd
                for n, i in enumerate(x for x in shown(d, {}) if x["k"] != "step" and x["text"]):
                    new.append((chat, f"{d.get('uuid')}/{n}", i["k"], i["when"], i["text"]))
                    if i["k"] == "you" and not i["text"].startswith("/"):
                        first, last = first or i["text"][:300], i["text"][:300]
        with self.lock, self.db:
            self.db.executemany("INSERT OR IGNORE INTO said(chat, uid, who, at, text) VALUES (?,?,?,?,?)", new)
            self.db.execute("INSERT OR REPLACE INTO files VALUES (?,?,?,?,?,?)", (chat, pos, when, first, last, cwd))
        return len(new)

    def keep_all(self):
        n = 0
        for chat, path in CHATS.files():
            try:
                n += self.keep(chat, path)
            except OSError:
                pass
        return n

    @staticmethod
    def question(words):
        # "two words" stay together; the rest must all be there, each as the start of a word
        parts = [a or b for a, b in re.findall(r'"([^"]+)"|([^\s"]+)', words)]
        return " ".join('"' + x.replace('"', "") + '"' + ("" if " " in x else "*") for x in parts if re.search(r"\w", x))

    def find(self, words, limit=80):
        q = self.question(words)
        if not q:
            return []
        with self.lock:
            rows = self.db.execute("""SELECT said.id, chat, who, at, snippet(words, 0, char(2), char(3), ' … ', 22) FROM words
                JOIN said ON said.id = words.rowid WHERE words MATCH ? ORDER BY rank LIMIT ?""", (q, limit)).fetchall()
        titles = {c["id"]: c for c in CHATS.all()}
        return [{"at": i, "chat": c, "title": titles[c]["title"], "who": w, "when": t, "text": " ".join(x.split())}
                for i, c, w, t, x in rows if c in titles]

    def read(self, chat, around=None, before=None, after=None, want=60):
        """A chat's kept text: the end of it, a place in it, or what comes before or after a place."""
        get = lambda how, at, order, n: self.db.execute(  # noqa: E731
            f"SELECT id, who, at, text FROM said WHERE chat=? AND id {how} ? ORDER BY id {order} LIMIT ?", (chat, at, n)).fetchall()
        with self.lock:
            if around is not None:
                rows = get("<", around, "DESC", want // 3)[::-1] + get(">=", around, "ASC", want)
            elif after is not None:
                rows = get(">", after, "ASC", want)
            else:
                rows = get("<", before if before is not None else 1 << 60, "DESC", want)[::-1]
            ends = self.db.execute("SELECT min(id), max(id) FROM said WHERE chat=?", (chat,)).fetchone()
        return {"items": [{"at": i, "k": w, "when": t, "text": x} for i, w, t, x in rows],
                "more": bool(rows) and rows[0][0] > ends[0], "later": bool(rows) and rows[-1][0] < ends[1]}

    def gone(self, there):
        """Chats whose own file is no longer there: only their text is left."""
        with self.lock:
            rows = self.db.execute("SELECT chat, at, first, last, cwd FROM files").fetchall()
        return [{"id": c, "when": t, "first": f, "last": e, "cwd": d} for c, t, f, e, d in rows if c not in there]


# ---- how a step is told

def about(name, i):
    i = i if isinstance(i, dict) else {}
    base = lambda p: os.path.basename(str(p).rstrip("/")) or str(p)  # noqa: E731
    v = {"Bash": lambda: i.get("description") or i.get("command", ""), "Read": lambda: "Read " + base(i.get("file_path", "")),
         "Write": lambda: "Wrote " + base(i.get("file_path", "")), "Edit": lambda: "Edited " + base(i.get("file_path", "")),
         "WebSearch": lambda: "Searched: " + str(i.get("query", "")), "WebFetch": lambda: "Opened " + str(i.get("url", "")),
         "Agent": lambda: "Helper: " + str(i.get("description", "")), "Task": lambda: "Helper: " + str(i.get("description", "")),
         "Skill": lambda: "Skill: " + str(i.get("skill", "")), "AskUserQuestion": lambda: "Asked you"}.get(name)
    text = v() if v else re.sub(r"^mcp__(.+?)__", lambda m: m[1].replace("_", " ") + ": ", name).replace("_", " ")
    return " ".join(str(text).split())[:160] or name


def detail(name, i):
    """What opens under a step."""
    i = i if isinstance(i, dict) else {}
    if name == "Bash":
        return "$ " + str(i.get("command", ""))[:6000]
    if name == "Edit":
        cut = lambda s, m: "\n".join(m + x for x in str(s).split("\n")[:80])  # noqa: E731
        return f"{i.get('file_path', '')}\n{cut(i.get('old_string', ''), '- ')}\n{cut(i.get('new_string', ''), '+ ')}"[:8000]
    if name == "Write":
        return f"{i.get('file_path', '')}\n{str(i.get('content', ''))[:6000]}"
    return json.dumps(i, indent=1, ensure_ascii=False)[:4000]


def result(c):
    r = c.get("content")
    if isinstance(r, list):
        r = "\n".join(x.get("text", "[picture]" if x.get("type") == "image" else "") for x in r if isinstance(x, dict))
    return str(r or "")[:4000]


def shown(d, results):
    """The parts of one line of a session file that a chat shows. Results are met before their steps (read backwards)."""
    m = d.get("message") or {}
    content = m.get("content")
    out, when = [], d.get("timestamp")
    if d["type"] == "user":
        pictures = 0
        for c in content if isinstance(content, list) else []:
            if isinstance(c, dict) and c.get("type") == "tool_result":
                results[c.get("tool_use_id")] = (not c.get("is_error"), result(c))
            pictures += isinstance(c, dict) and c.get("type") == "image"
        text = said(content)
        if text or pictures:
            out.append({"k": "you", "text": text[:20000], "pictures": pictures, "when": when})
        return out
    for c in content if isinstance(content, list) else []:
        if c.get("type") == "text" and c.get("text", "").strip() and c["text"] != "No response requested.":
            out.append({"k": "claude", "text": c["text"], "when": when})
        elif c.get("type") == "tool_use":
            ok, text = results.get(c.get("id"), (None, ""))
            out.append({"k": "step", "id": c.get("id"), "name": c.get("name"), "about": about(c.get("name", ""), c.get("input")),
                        "detail": detail(c.get("name", ""), c.get("input")), "ok": ok, "out": text})
    return out


# ---- a running Claude

class Run:
    def __init__(self, chat, opts):
        self.chat, self.opts, self.id = chat, opts, secrets.token_hex(8)
        self.cond = threading.Condition()
        self.events, self.asks = [], {}
        self.first = 0                       # number of events[0]
        self.busy, self.used, self.streamed = False, time.time(), False
        self.tasks = 0                       # what it still runs in the background
        self.turn = self.yous = 0            # the event the turn began with, and the messages sent in it
        cmd = [shutil.which("claude", path=f"{HOME}/.local/bin:/usr/local/bin:" + os.environ.get("PATH", "")) or "claude", "-p",
               "--input-format", "stream-json", "--output-format", "stream-json", "--verbose", "--include-partial-messages",
               "--permission-prompts", "host", "--permission-prompt-tool", "stdio", "--permission-mode", opts["mode"]]
        cmd += ["--model", opts["model"]] if opts["model"] else []
        cmd += ["--effort", opts["effort"]] if opts["effort"] else []
        cmd += ["--append-system-prompt", SPOKEN] if opts["voice"] else []
        cmd += ["--resume", chat] if opts["resume"] else ["--session-id", chat]
        if opts["fork"]:
            self.chat = str(uuid.uuid4())
            cmd += ["--fork-session", "--session-id", self.chat]
        env = {k: v for k, v in os.environ.items() if not k.startswith(("CLAUDECODE", "CLAUDE_CODE_", "SHELL_CHAT_"))}
        self.proc = subprocess.Popen(cmd, cwd=opts["cwd"], env={**env, "HUB_BRIDGE": "1"}, stdin=subprocess.PIPE,
                                     stdout=subprocess.PIPE, stderr=subprocess.PIPE, text=True, encoding="utf-8", errors="replace")
        self.err, self.out = [], queue.Queue()
        threading.Thread(target=self.hear, daemon=True).start()
        threading.Thread(target=self.moan, daemon=True).start()
        threading.Thread(target=self.write, daemon=True).start()

    def alive(self):
        return self.proc.poll() is None

    def tell(self, **e):
        with self.cond:
            e["n"] = self.first + len(self.events)
            last = self.events[-1] if self.events else None
            if e["t"] == "text" and last and last["t"] == "text" and len(last["d"]) < 200 and not last.get("sent"):
                last["d"] += e["d"]          # nobody has it yet: one event is enough
            else:
                self.events.append(e)
            if len(self.events) > 6000:
                self.first += 2000
                del self.events[:2000]
            self.cond.notify_all()

    def write(self):
        for o in iter(self.out.get, None):
            try:
                self.proc.stdin.write(json.dumps(o) + "\n")
                self.proc.stdin.flush()
            except (OSError, ValueError):
                return

    def say(self, text, pictures):
        content = [{"type": "image", "source": {"type": "base64", "media_type": p["type"], "data": p["data"]}} for p in pictures]
        with self.cond:
            if not self.busy:
                self.busy, self.turn, self.yous = True, self.first + len(self.events), 0
            self.yous += 1
        self.used = time.time()
        self.tell(t="you", text=text, pictures=len(pictures))
        self.out.put({"type": "user", "message": {"role": "user", "content": content + [{"type": "text", "text": text}]}})

    def answer(self, rid, allow, always=False, answers=None, why=""):
        with self.cond:
            ask = self.asks.pop(rid, None)
        if ask is None:
            return False
        if allow:
            r = {"behavior": "allow", "updatedInput": {**ask["input"], **({"answers": answers} if answers else {})}}
            if always and ask.get("permission_suggestions"):
                r["updatedPermissions"] = ask["permission_suggestions"]
        else:
            r = {"behavior": "deny", "message": why or "The person said no to this. Ask them what they would like instead."}
        self.out.put({"type": "control_response", "response": {"subtype": "success", "request_id": rid, "response": r}})
        self.tell(t="asked", rid=rid, ok=allow)
        return True

    def stop(self):
        for rid in list(self.asks):
            self.answer(rid, False, why="Stopped by the person.")
        self.out.put({"type": "control_request", "request_id": secrets.token_hex(8), "request": {"subtype": "interrupt"}})

    def end(self):
        if self.alive():
            self.proc.terminate()

    def moan(self):
        for line in self.proc.stderr:
            self.err = (self.err + [line])[-30:]

    def hear(self):
        for line in self.proc.stdout:
            try:
                d = json.loads(line)
            except ValueError:
                continue
            try:
                self.event(d)
            except (KeyError, TypeError, AttributeError) as e:  # a shape this does not know: the rest still counts
                print("event:", type(e).__name__, e, str(d)[:200], file=sys.stderr, flush=True)
        self.proc.wait()
        if self.busy:
            self.busy = False
            self.tell(t="end", ok=False, error="".join(self.err).strip()[-800:] or "Claude Code stopped.")
        self.tell(t="gone")

    def event(self, d):
        t = d.get("type")
        if d.get("parent_tool_use_id"):
            return  # a helper's own steps
        if t == "system" and d.get("subtype") == "background_tasks_changed":
            self.tasks, self.used = len(d.get("tasks") or []), time.time()
            self.tell(t="tasks", left=self.tasks, about=[str(x.get("description") or "")[:120] for x in d.get("tasks") or []][:8])
        elif t == "system" and d.get("subtype") == "init":
            self.tell(t="start", chat=self.chat, model=d.get("model"))
        elif t == "stream_event":
            e = d["event"]
            if e["type"] == "message_start":
                self.streamed = False
                if not self.busy:
                    self.busy, self.turn, self.yous = True, self.first + len(self.events), 0
                    self.tell(t="busy")
            elif e["type"] == "content_block_start":
                kind = e["content_block"]["type"]
                self.tell(t="block", kind=kind)
            elif e["type"] == "content_block_delta" and e["delta"].get("type") == "text_delta":
                self.streamed = True
                self.tell(t="text", d=e["delta"]["text"])
        elif t == "assistant":
            for c in d["message"].get("content") or []:
                if c["type"] == "tool_use":
                    self.tell(t="step", id=c["id"], name=c["name"], about=about(c["name"], c.get("input")), detail=detail(c["name"], c.get("input")))
                elif c["type"] == "text" and not self.streamed:
                    self.tell(t="block", kind="text")
                    self.tell(t="text", d=c["text"])
        elif t == "user":
            content = d["message"].get("content")
            for c in content if isinstance(content, list) else []:
                if c.get("type") == "tool_result":
                    self.tell(t="done", id=c.get("tool_use_id"), ok=not c.get("is_error"), out=result(c))
        elif t == "control_request" and d["request"].get("subtype") == "can_use_tool":
            r = d["request"]
            with self.cond:
                self.asks[d["request_id"]] = r
            self.tell(t="ask", rid=d["request_id"], id=r.get("tool_use_id"), name=r["tool_name"], about=about(r["tool_name"], r.get("input")),
                      detail=detail(r["tool_name"], r.get("input")), always=bool(r.get("permission_suggestions")),
                      questions=(r.get("input") or {}).get("questions") if r["tool_name"] == "AskUserQuestion" else None)
        elif t == "control_cancel_request":
            with self.cond:
                self.asks.pop(d.get("request_id"), None)
            self.tell(t="asked", rid=d.get("request_id"), ok=None)
        elif t == "rate_limit_event":
            w = (d.get("rate_limit_info") or {}).get("unifiedWindows") or {}
            LIMITS.update({k: {"used": v.get("utilization"), "resets": v.get("resetsAt")} for k, v in w.items()})
            self.tell(t="limits", limits=LIMITS)
        elif t == "result":
            self.busy, self.used = False, time.time()
            bad = d.get("is_error") or d.get("subtype") != "success"
            stopped = d.get("subtype") == "error_during_execution"
            self.tell(t="end", ok=not bad, ms=d.get("duration_ms"), stopped=stopped,
                      error=None if not bad or stopped else str(d.get("result") or d.get("subtype")))
            WAKE.set()  # the archive takes in what was said


CHATS, TEXTS, RUNS, LIMITS, RUN_LOCK = Chats(), Texts(), {}, {}, threading.Lock()


def send(b):
    text, chat = str(b.get("text") or ""), b.get("chat")
    pictures = [p for p in b.get("pictures") or [] if isinstance(p, dict) and p.get("type") in
                ("image/png", "image/jpeg", "image/webp", "image/gif") and isinstance(p.get("data"), str)][:8]
    if not text.strip() and not pictures:
        return 400, {"error": "nothing to send"}
    path = CHATS.path(chat) if chat else None
    if chat and not path and chat not in RUNS:
        return 404, {"error": "that chat is not here any more"}
    opts = {"mode": b.get("mode") if b.get("mode") in MODES else "default", "model": b.get("model") if b.get("model") in MODELS else "",
            "effort": b.get("effort") if b.get("effort") in EFFORTS else "", "voice": bool(b.get("voice"))}
    with RUN_LOCK:
        run = RUNS.get(chat)
        if run and run.alive() and (run.busy or all(run.opts[k] == v for k, v in opts.items())):
            run.say(text, pictures)
            return 200, {"run": run.id, "chat": run.chat, "after": run.first + len(run.events) - 1}
        forked = False
        if run:
            run.end()
            try:
                run.proc.wait(5)
            except subprocess.TimeoutExpired:
                run.proc.kill()
        elif path and time.time() - os.path.getmtime(path) < 90:
            forked = True  # another Claude (in a terminal) is writing this one: go on in a copy, not in the same file
        cwd = next((c["cwd"] for c in CHATS.all() if c["id"] == chat), "") if path else str(b.get("cwd") or HOME)
        opts.update(resume=bool(path), fork=forked, cwd=cwd if os.path.isdir(cwd or "") else HOME)
        try:
            run = Run(chat or str(uuid.uuid4()), opts)
        except OSError as e:
            return 500, {"error": f"Claude Code did not start: {e}"}
        RUNS.pop(chat, None)
        RUNS[run.chat] = run
        run.say(text, pictures)
        return 200, {"run": run.id, "chat": run.chat, "after": 0, "copy": forked}


WAKE = threading.Event()
SEEN = [time.time()]  # the last request


def tidy(server, stay):
    """Sleeps until a turn has ended or something may have become idle: nothing ticks while nothing happens."""
    while True:
        try:
            TEXTS.keep_all()
        except (sqlite3.Error, OSError) as e:
            print("keep:", e, file=sys.stderr, flush=True)
        WAKE.wait(min(60, IDLE) if RUNS else None if stay else GONE)
        WAKE.clear()
        now = time.time()
        with RUN_LOCK:
            for chat, r in list(RUNS.items()):
                if not r.alive():
                    if now - r.used > IDLE:
                        del RUNS[chat]
                elif not r.busy and not r.tasks and now - r.used > IDLE:
                    r.end()
        if not RUNS and not stay and now - SEEN[0] >= GONE:
            return server.shutdown()


class Handler(BaseHTTPRequestHandler):
    protocol_version = "HTTP/1.1"
    timeout = 120

    def log_message(self, *a):
        pass

    def reply(self, code, o):
        body = json.dumps(o, ensure_ascii=False).encode()
        self.send_response(code)
        self.send_header("Content-Type", "application/json; charset=utf-8")
        self.send_header("Content-Length", str(len(body)))
        self.send_header("Cache-Control", "no-store")
        self.end_headers()
        self.wfile.write(body)

    def local(self):
        return self.headers.get("Host") in (f"127.0.0.1:{PORT}", f"localhost:{PORT}")

    def allowed(self):
        # The Host check stops a web page that points its own name at 127.0.0.1; the key stops everything else.
        SEEN[0] = time.time()
        good = self.local() and hmac.compare_digest((self.headers.get("X-Key") or "").encode(), KEY.encode())
        if not good:
            self.close_connection = True
            self.reply(403, {"error": "wrong key"})
        return good

    def do_GET(self):
        u = urlsplit(self.path)
        q = {k: v[0] for k, v in parse_qs(u.query).items()}
        if u.path == "/hello" and self.local() and re.fullmatch(r"[0-9a-f]{32}", q.get("n", "")):
            # The app asks first, so it never gives its key to something else that sits on this port.
            return self.reply(200, {"proof": hmac.new(KEY.encode(), f"shell-chat {q['n']}".encode(), hashlib.sha256).hexdigest()})
        if not self.allowed():
            return
        num = lambda k: int(q[k]) if q.get(k, "").isdigit() else None  # noqa: E731
        if u.path == "/state":
            return self.reply(200, {"ok": True, "limits": LIMITS, "running": {c: r.id for c, r in RUNS.items() if r.alive() and r.busy}})
        if u.path == "/chats":
            return self.reply(200, CHATS.all(q.get("q", "")))
        if u.path == "/find":
            TEXTS.keep_all()  # only what is new
            return self.reply(200, TEXTS.find(q.get("q", "")))
        if u.path == "/text":
            return self.reply(200, TEXTS.read(q.get("id"), num("around"), num("before"), num("after")))
        if u.path == "/chat":
            got = CHATS.read(q.get("id"), num("before"))
            r = RUNS.get(q.get("id"))
            if got is None and not r:
                return self.reply(404, {"error": "that chat is not here any more"})
            live = {"run": r.id, "turn": r.turn, "yous": r.yous} if r and r.alive() and r.busy else {"run": None}
            return self.reply(200, {**(got or {"items": [], "before": 0}), **live})
        if u.path == "/events":
            run = next((r for r in list(RUNS.values()) if r.id == q.get("run")), None)
            return self.follow(run, num("after") or 0) if run else self.reply(404, {"error": "gone"})
        self.reply(404, {"error": "?"})

    def follow(self, run, n):
        self.close_connection = True
        self.send_response(200)
        self.send_header("Content-Type", "application/x-ndjson; charset=utf-8")
        self.send_header("Connection", "close")
        self.end_headers()
        try:
            while True:
                with run.cond:
                    if n >= run.first + len(run.events):
                        run.cond.wait(60)
                time.sleep(.04)  # what comes together goes together
                with run.cond:
                    new = run.events[max(0, n - run.first):]
                    if new:
                        new[-1]["sent"] = True
                        n = run.first + len(run.events)
                self.wfile.write("".join(json.dumps(e, ensure_ascii=False) + "\n" for e in new).encode() or b"\n")
                self.wfile.flush()
                if new and new[-1]["t"] == "gone":
                    return
        except OSError:
            return

    def do_POST(self):
        size = int(self.headers.get("Content-Length") or 0)
        if self.path == "/pair" and self.local() and size < 200:
            good = Pairing.use((parsed(self.rfile.read(size)) or {}).get("code", ""))
            return self.reply(200, {"key": KEY}) if good else self.reply(403, {"error": "That code is not right, or it is too old."})
        if not self.allowed():
            return
        if size > 40_000_000:
            self.close_connection = True
            return self.reply(413, {"error": "too big"})
        b = parsed(self.rfile.read(size))
        if b is None:
            return self.reply(400, {"error": "not JSON"})
        run = next((r for r in list(RUNS.values()) if r.id == b.get("run")), None)
        if self.path == "/send":
            return self.reply(*send(b))
        if self.path == "/answer" and run:
            return self.reply(200, {"ok": run.answer(b.get("rid"), bool(b.get("allow")), bool(b.get("always")), b.get("answers"))})
        if self.path == "/stop" and run:
            run.stop()
            return self.reply(200, {"ok": True})
        if self.path == "/close":  # before the same chat opens in a terminal
            with RUN_LOCK:
                r = RUNS.pop(b.get("chat"), None)
            if r:
                r.end()
            return self.reply(200, {"ok": True})
        if self.path == "/change" and ID.fullmatch(str(b.get("chat"))):
            CHATS.change(b["chat"], **{k: b[k] for k in ("name", "hidden", "pinned") if k in b})
            return self.reply(200, {"ok": True})
        self.reply(404, {"error": "gone"})


if __name__ == "__main__":
    what = sys.argv[1] if len(sys.argv) > 1 else "help"
    if what == "serve":
        KEY = key()
        try:
            server = ThreadingHTTPServer(("127.0.0.1", PORT), Handler)
        except OSError:
            sys.exit(f"port {PORT} is taken (already running?)")
        server.daemon_threads = True
        threading.Thread(target=tidy, args=(server, "--stay" in sys.argv), daemon=True).start()
        try:
            server.serve_forever()
        except KeyboardInterrupt:
            pass
        finally:
            for r in RUNS.values():
                r.end()
    elif what == "list":
        for c in CHATS.all(" ".join(sys.argv[2:])):
            print(time.strftime("%b %d %H:%M", time.localtime(c["when"])), c["id"], c["title"][:70])
    elif what == "find":
        TEXTS.keep_all()
        for h in TEXTS.find(" ".join(sys.argv[2:]), 40):
            print(f"\033[2m{(h['when'] or '')[:10]}  {h['chat'][:8]}  {h['title'][:50]}\033[0m")
            print(f"  {'You' if h['who'] == 'you' else 'Claude'}: " + h["text"].replace("\2", "\033[1;33m").replace("\3", "\033[0m"))
    elif what == "read":
        TEXTS.keep_all()
        chat = next((c["id"] for c in CHATS.all() if c["id"].startswith(sys.argv[2])), None) if len(sys.argv) > 2 else None
        at = 0
        while chat and (got := TEXTS.read(chat, after=at))["items"]:
            for i in got["items"]:
                print(f"\033[1;36m{'You' if i['k'] == 'you' else 'Claude'}\033[0m  \033[2m{(i['when'] or '')[:16].replace('T', ' ')}\033[0m\n{i['text']}\n")
            at = got["items"][-1]["at"]
        chat or sys.exit("no such chat: see `chats`")
    elif what == "keep":
        n = TEXTS.keep_all()
        print(f"{n} new; the archive is {os.path.getsize(CONF + '/text.db') / 1e6:.1f} MB")
    elif what == "where":
        print(next((c["cwd"] for c in CHATS.all() if len(sys.argv) > 2 and c["id"] == sys.argv[2]), "") or HOME)
    elif what == "link":
        key()
        c = Pairing.new()
        with socket.socket() as t:
            if t.connect_ex(("127.0.0.1", PORT)):
                subprocess.Popen([sys.executable, "-I", os.path.realpath(__file__), "serve", "--stay"], cwd=HOME, start_new_session=True,
                                 stdin=subprocess.DEVNULL, stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)
        print(f"Type this in Shell: {c[:3]} {c[3:]}   (10 minutes, one use)")
    elif what == "key":
        key()
        print(f"{CONF}/key")
    else:
        print(__doc__.strip())
