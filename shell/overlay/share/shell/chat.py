#!/usr/bin/env python3
"""The engine behind Shell's Claude screen: lists the past chats of Claude Code and runs it, for this phone only.

  chat.py serve         the server, on 127.0.0.1:8840 (every request needs the key in ~/.config/shell-chat/key);
                        it ends itself after 15 minutes without use (not with --stay)
  chat.py list [WORDS]  the past chats, newest first
  chat.py find WORDS    every place where that was said
  chat.py read ID       a chat's text, to read
  chat.py keep          brings the text archive up to date
  chat.py key           makes the key if there is none, and prints where it is
  chat.py tools         the app's tools for a Claude in a terminal (claude --mcp-config ~/.config/shell-chat/tools.json)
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
from collections import deque
from datetime import datetime, timedelta
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from urllib.parse import parse_qs, urlsplit
from urllib.request import ProxyHandler, Request, build_opener
from zoneinfo import ZoneInfo

HOME = os.path.expanduser("~")
PORT = int(os.environ.get("SHELL_CHAT_PORT", 8840))
CONF = os.environ.get("SHELL_CHAT_CONF", f"{HOME}/.config/shell-chat")
PROJECTS = os.environ.get("SHELL_CHAT_PROJECTS", f"{HOME}/.claude/projects")
IDLE = float(os.environ.get("SHELL_CHAT_IDLE", 5 * 60))     # an unused Claude ends after this long, unless something it started still runs
GONE = float(os.environ.get("SHELL_CHAT_GONE", 15 * 60))    # and the server after this long without a request
MODES = {"yolo", "default", "acceptEdits", "auto", "plan"}   # yolo: Claude asks as in default, and this says yes to everything
MODELS = {"opus", "sonnet", "haiku", "fable"}
EFFORTS = {"low", "medium", "high", "xhigh", "max"}
ID = re.compile(r"[0-9a-f]{8}(-[0-9a-f]{4}){3}-[0-9a-f]{12}")
SPOKEN = ("The person is talking to you by voice and hears your reply read aloud. Answer in a few short, plain "
          "sentences, no lists, tables or code unless asked; say what you did and what matters.")


UI = f"{CONF}/ui"        # the working copy of the app's own screens
APP = ("This chat is shown by Shell, the person's own Android app, which holds everything they use: chats with you, podcasts, lessons, "
       "files, a terminal, their phone and TV tools. The shell tools let you do things in it. When they ask for something, do the whole job "
       "yourself with those tools, from the research to the finished thing; do not explain how they could do it, and ask only what you "
       "cannot decide. What you start goes on when they leave the chat, and they have pause, play and stop for it. The app's own screens "
       "are files in " + UI + ": to change the app or add a screen, read CLAUDE.md there first, then edit them there; the app shows the "
       "change when you are done, and they can undo it.")
DESIGN = ("The person looks at a screen of their app and says what should be different. Do it now, with as few and small edits as it "
          "takes. End with one short sentence about what they will see.")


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
            if good:
                private(f"{CONF}/linked", "")  # from now on `chats wake` wakes this server when Termux opens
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
        """First and last thing the person said, the folder, and when the last message was; reads the two ends only (some files are 500 MB)."""
        first = last = cwd = ""
        at = 0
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
        for raw in reversed(got):  # the file's own date is no good for this: opening a chat, or tidying up, changes that too
            if b'"timestamp"' in raw and (b'"user"' in raw[:6000] or b'"assistant"' in raw[:6000]):
                d = parsed(raw) or {}
                if d.get("type") in ("user", "assistant") and not d.get("isSidechain") and not d.get("isMeta"):
                    try:
                        at = datetime.fromisoformat(d["timestamp"].replace("Z", "+00:00")).timestamp()
                        break
                    except (KeyError, ValueError, AttributeError):
                        pass
        return {"first": first[:300], "last": last[:300], "cwd": cwd, "at": at}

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
                if not seen or "at" not in seen or seen["size"] != s.st_size or seen["when"] != s.st_mtime:
                    seen = {"size": s.st_size, "when": s.st_mtime, **self.look(path, s.st_size)}
                    changed = True
                keep[chat] = seen
            for chat, seen in [*keep.items(), *((g["id"], g) for g in TEXTS.gone(keep))]:
                mine = self.names.get(chat, {})
                if seen["cwd"] == UI:
                    continue  # a change of the app: the app keeps its own list of those
                if mine.get("hidden") or not (seen["first"] or mine.get("name")):
                    continue
                title = mine.get("name") or " ".join(seen["first"].split())[:80]
                if all(w in f"{title} {seen['first']} {seen['last']} {seen['cwd']}".lower() for w in words.lower().split()):
                    out.append({"id": chat, "title": title, "last": " ".join(seen["last"].split())[:120], "when": seen.get("at") or seen["when"],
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

    def find(self, words, limit=80, chat=None):
        q = self.question(words)
        if not q:
            return []
        with self.lock:
            rows = self.db.execute("""SELECT said.id, chat, who, at, snippet(words, 0, char(2), char(3), ' … ', 22) FROM words
                JOIN said ON said.id = words.rowid WHERE words MATCH ? AND (? IS NULL OR chat = ?)
                ORDER BY rank LIMIT ?""", (q, chat, chat, limit)).fetchall()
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


class Screens:
    """The app's screens, for Claude to change: the app puts them here, and takes back what is different after a turn."""
    NAME = re.compile(r"[\w-]{1,60}\.(html|css|js|json|svg)")

    def __init__(self):
        self.lock, self.given, self.chat = threading.RLock(), {}, None  # chat: the one that changed something there last

    def put(self, files, fresh=False):
        """False when Claude is not finished with what it changes there; fresh: that goes."""
        files = {n: t for n, t in files.items() if self.NAME.fullmatch(n) and isinstance(t, str)}
        with self.lock:
            if not fresh and files == self.given and all(os.path.exists(f"{UI}/{n}") for n in files):
                return True
            if not fresh and self.changed() and any(r.busy for r in list(RUNS.values())):
                return False
            os.makedirs(UI, mode=0o700, exist_ok=True)
            for n in os.listdir(UI):
                if self.NAME.fullmatch(n) and n not in files:
                    os.unlink(f"{UI}/{n}")
            for n, t in files.items():
                private(f"{UI}/{n}", t)
            guide = os.path.join(os.path.dirname(os.path.realpath(__file__)), "ui-guide.md")
            private(f"{UI}/CLAUDE.md", open(guide).read())
            self.given = files
            return True

    def settle(self, chat):
        """What the app did not take (stopped halfway, or it did not start) stays for the chat that made it, to go on; for any other it goes."""
        with self.lock:
            if chat != self.chat and self.changed() and not any(r.busy for r in list(RUNS.values())):
                self.put(self.given, fresh=True)

    def changed(self):
        """{name: text} of new and changed files; the app has all the others."""
        out = {}
        with self.lock:
            if not self.given:
                return out
            for n in sorted(os.listdir(UI)):
                if self.NAME.fullmatch(n) and os.path.isfile(f"{UI}/{n}") and os.path.getsize(f"{UI}/{n}") < 3_000_000:
                    t = open(f"{UI}/{n}", encoding="utf-8", errors="replace").read()
                    if t != self.given.get(n):
                        out[n] = t
        return out

    @staticmethod
    def holds(path):
        return isinstance(path, str) and os.path.realpath(path).startswith(os.path.realpath(UI) + "/")


# ---- what Claude can do in the app: tools the app carries out

def _tool(name, says, need="", /, **props):
    return {"name": name, "description": says, "inputSchema": {"type": "object", "properties": props, "required": need.split()}}


_text = lambda says="": {"type": "string", **({"description": says} if says else {})}  # noqa: E731
_one = lambda *of: {"type": "string", "enum": list(of)}  # noqa: E731
SCRIPT = ("Every spoken line starts with its speaker (%s) and nothing else; a part begins with '## Title'; [pause 2] waits 2 seconds. It is "
          "heard, not read: short natural sentences, numbers and symbols as they are said, no lists, links or emoji.")
STYLES = ("podcast", "interview", "lecture", "audiobook", "story", "news")
QUICK = ("make_podcast", "make_lesson", "podcasts", "player", "open", "show", "phone")  # what needs no yes each time
TOOLS = [
    _tool("make_podcast", "Makes an episode in the app's Podcasts: you write it, the phone reads it in several natural voices, and the person can "
          "listen after a few seconds. Asked for a podcast, do all of it: look facts up on the web when the topic needs it, write the whole "
          "script, call this. Not said how long: 10 minutes (150 words are a minute). The script: " + SCRIPT % "HOST: and GUEST:; NARRATOR: "
          "for one voice" + " Longer than 25 minutes: write it to a file part by part and give the file.", "title",
          title=_text(), style=_one(*STYLES), script=_text(), file=_text("instead of script"),
          get_voices={"type": "boolean", "description": "the person agreed to download the voices"}),
    _tool("make_lesson", "Makes a lesson for the app's Learn: an episode with a quiz that is asked by voice while they drive. Teach three or four "
          "ideas with stories and memory hooks, let HOST ask the listener to guess before [pause 3], end with a recap. 12 minutes if not said. "
          "The script: " + SCRIPT % "HOST: and EXPERT:", "subject title script quiz", subject=_text("the course it belongs to"), title=_text(), script=_text(),
          quiz={"type": "array", "description": "6 questions about understanding, clear by ear", "items": {"type": "object", "required": ["q", "options", "answer", "why"], "properties": {
              "q": _text(), "options": {"type": "array", "items": _text(), "description": "2 or 3, short"},
              "answer": {"type": "integer", "description": "the right option, counted from 0"}, "why": _text()}}}, next=_text("title of the best next lesson")),
    _tool("podcasts", "What is in Podcasts and Learn, with paths, and what is being made or played right now."),
    _tool("player", "Plays, pauses, stops or skips sound: an episode by its title or any sound file by its path; without either, what is on now. "
          "make_pause, make_go and make_stop are for the episode that is being made.", "do",
          do=_one("play", "pause", "stop", "skip", "make_pause", "make_go", "make_stop"), what=_text("title or path"), seconds={"type": "number", "description": "skip: this far on, or back when negative"}),
    _tool("open", "Opens a part of the app for the person, as if they tapped its icon: Podcasts, Learn, Listen, Glasses, Copilot, Japanese, Files, "
          "Terminal, Linux, Phone on TV, TV remote, Litter Box, Browse, Studio, Photos, Vocab game, or one they made.", "name", name=_text()),
    _tool("show", "Shows a file to the person in the app's viewer: video, picture, sound, PDF, text, table or web page. When the app cannot reach "
          "it, copy it to /sdcard/Download and show that.", "path", path=_text()),
    _tool("phone", "Does something on the phone. app: opens the app named value. maps: directions to value. timer: minutes, label. alarm: value HH:MM, label. "
          "event: label, value 'YYYY-MM-DD HH:MM', minutes; the calendar opens filled in. call: number in value; the dialler opens. text: number "
          "in label, message in value; the person sends it. media: value play, pause, next or previous, for whatever plays. volume: value 0-100. "
          "light: value on or off. say: speaks value aloud. status: battery, network, time, free space.", "do",
          do=_one("app", "maps", "timer", "alarm", "event", "call", "text", "media", "volume", "light", "say", "status"), value=_text(), label=_text(), minutes={"type": "number"}),
    _tool("open_web", "Opens a web page for the person.", "url", url=_text()),
    _tool("terminal", "Runs a command in a terminal tab the person sees: for what is long, interactive or needs their login. For the rest use Bash.",
          "name command", name=_text("of the tab"), command=_text()),
    _tool("phone_look", "A picture of what is on the phone's screen now, and the texts and buttons on it with their places. Works in every app, once "
          "Phone control is linked (Home, Settings)."),
    _tool("phone_touch", "Uses the phone's screen like a finger, in any app: look first, then tap, swipe, type or press a key, and look again. Never "
          "buy, send, delete or sign in with it unless the person asked for exactly that.", "do",
          do=_one("tap", "hold", "swipe", "type", "key"), x={"type": "integer"}, y={"type": "integer"}, x2={"type": "integer"}, y2={"type": "integer"},
          text=_text("what to type, or the key: back, home, enter, recents")),
]


def prepared(name, a):
    """What the app gets: scripts whole and checked, so the app only has to put them in their place."""
    a = {k: v for k, v in a.items() if v is not None}
    if name not in ("make_podcast", "make_lesson"):
        return a
    if a.get("get_voices") and not a.get("script") and not a.get("file"):
        return a
    script = open(os.path.expanduser(a["file"]), encoding="utf-8").read() if a.get("file") else str(a.get("script") or "")
    script = re.sub(r"\A\s*---\n.*?\n---\n", "", script.replace("\r\n", "\n"), flags=re.S).strip()
    words = len(re.findall(r"\w+", re.sub(r"(?m)^\s*(#+.*|\[.*\]|[A-Z][A-Z0-9 -]{1,18}:)", "", script)))
    if words < 40:
        raise ValueError("The script is empty or almost empty. Write all of it.")
    title = " ".join(str(a["title"]).split())[:120]
    style = a.get("style") if a.get("style") in STYLES else "podcast"
    out = {"title": title, "script": f"---\ntitle: {title}\nstyle: {style}\n---\n{script}\n", "minutes": max(1, round(words / 150)),
           "get_voices": bool(a.get("get_voices"))}
    if name == "make_lesson":
        quiz = []
        for q in a["quiz"]:
            o = [str(x).strip() for x in q["options"]]
            if not 2 <= len(o) <= 3 or not 0 <= int(q["answer"]) < len(o):
                raise ValueError(f"This question needs 2 or 3 options and an answer that is one of them, counted from 0: {q['q']}")
            quiz.append({"q": str(q["q"]), "options": o, "answer": int(q["answer"]), "why": str(q.get("why") or "")})
        if len(quiz) < 3:
            raise ValueError("Give at least 3 questions; 6 is best.")
        out |= {"subject": " ".join(str(a["subject"]).split())[:80], "quiz": quiz, "next": str(a.get("next") or "")}
    return out


class Line:
    """The app, while it is open: it gets the orders of the tools and says what came of them."""

    def __init__(self):
        self.cond, self.orders, self.back, self.turn, self.here = threading.Condition(), deque(), {}, 0, False

    def order(self, name, args, wait=60):
        o = {"id": secrets.token_hex(6), "name": name, "args": args}
        with self.cond:
            if not self.cond.wait_for(lambda: self.here, 5):
                return {"ok": False, "text": "Shell is not open right now, so this did not happen. Ask the person to open it, then try again."}
            self.orders.append(o)
            self.cond.notify_all()
            if not self.cond.wait_for(lambda: o["id"] in self.back, wait):
                self.back[o["id"]] = None  # too late now
                return {"ok": False, "text": "The app did not answer. Look (podcasts, phone_look) before you try again: it may have happened."}
            return self.back.pop(o["id"])

    def did(self, b):
        with self.cond:
            if b.get("id") in self.back:
                del self.back[b["id"]]  # nobody waits for it any more
            else:
                self.back[b.get("id")] = b
                self.cond.notify_all()

    def serve(self, write):
        with self.cond:
            self.turn += 1
            mine, self.here = self.turn, True
            self.cond.notify_all()
        try:
            while True:
                with self.cond:
                    self.cond.wait_for(lambda: self.orders or self.turn != mine, 240)
                    if self.turn != mine:
                        return  # the app opened a new line
                    new = [self.orders.popleft() for _ in range(len(self.orders))]
                write("".join(json.dumps(o, ensure_ascii=False) + "\n" for o in new) or "\n")
        finally:
            with self.cond:
                if self.turn == mine:
                    self.here = False


def rpc(d):
    """One message of the Model Context Protocol, which is how Claude Code finds and uses the tools."""
    how, i, p = d.get("method"), d.get("id"), d.get("params") or {}
    if i is None:
        return None
    if how == "initialize":
        r = {"protocolVersion": p.get("protocolVersion") or "2025-06-18", "capabilities": {"tools": {}}, "serverInfo": {"name": "shell", "version": "1"}}
    elif how == "tools/list":
        r = {"tools": TOOLS}
    elif how == "ping":
        r = {}
    elif how == "tools/call" and any(t["name"] == p.get("name") for t in TOOLS):
        try:
            got = LINE.order(p["name"], prepared(p["name"], p.get("arguments") or {}))
        except (ValueError, KeyError, TypeError, OSError) as e:
            got = {"ok": False, "text": f"{type(e).__name__}: {e}" if not isinstance(e, ValueError) else str(e)}
        content = [{"type": "text", "text": str(got.get("text") or "Done.")}]
        if got.get("picture"):
            content.append({"type": "image", "data": got["picture"], "mimeType": "image/jpeg"})
        r = {"content": content, "isError": not got.get("ok")}
    else:
        return {"jsonrpc": "2.0", "id": i, "error": {"code": -32601, "message": f"no {how}"}}
    return {"jsonrpc": "2.0", "id": i, "result": r}


def tools_files():
    """Where Claude Code finds the tools: chats ask this server, a Claude in a terminal starts `chat.py tools`."""
    private(f"{CONF}/chat-tools.json", json.dumps({"mcpServers": {"shell": {"type": "http", "url": f"http://127.0.0.1:{PORT}/mcp", "headers": {"X-Key": KEY}}}}))
    private(f"{CONF}/tools.json", json.dumps({"mcpServers": {"shell": {"command": sys.executable, "args": ["-I", os.path.realpath(__file__), "tools"]}}}))


def start_server(*more):
    subprocess.Popen([sys.executable, "-I", os.path.realpath(__file__), "serve", *more], cwd=HOME, start_new_session=True,
                     stdin=subprocess.DEVNULL, stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)


def proof(k, n):
    return hmac.new(k.encode(), f"shell-chat {n}".encode(), hashlib.sha256).hexdigest()


def tools_stdio():
    """The same tools for a Claude in a terminal: each message goes on to the server, which is started when it is off."""
    k, there = key(), build_opener(ProxyHandler({}))  # never through a proxy: it is on this phone

    def proven():
        """The key goes only to who has it: with the server off, any app could listen on its port."""
        n = secrets.token_hex(16)
        with there.open(f"http://127.0.0.1:{PORT}/hello?n={n}", timeout=10) as r:
            return hmac.compare_digest(str((parsed(r.read(2000)) or {}).get("proof")).encode(), proof(k, n).encode())
    for raw in sys.stdin:
        d = parsed(raw.encode())
        if not d:
            continue
        for again in range(2):
            try:
                if not proven():
                    raise PermissionError("Another program uses the place of Shell's tools on this phone.")
                with there.open(Request(f"http://127.0.0.1:{PORT}/mcp", raw.encode(), {"X-Key": k, "Content-Type": "application/json"}), timeout=90) as r:
                    out = r.read().decode()
                break
            except OSError as e:
                out = json.dumps({"jsonrpc": "2.0", "id": d.get("id"), "error": {"code": -32000, "message": str(e)}}) if d.get("id") is not None else ""
                if again or not isinstance(getattr(e, "reason", None), ConnectionRefusedError):
                    break  # it may have arrived: nothing is ordered twice
                start_server()
                for _ in range(40):
                    time.sleep(.25)
                    with socket.socket() as t:
                        if not t.connect_ex(("127.0.0.1", PORT)):
                            break
        if out.strip():
            print(out.strip(), flush=True)


# ---- how a step is told

def about(name, i):
    i = i if isinstance(i, dict) else {}
    base = lambda p: os.path.basename(str(p).rstrip("/")) or str(p)  # noqa: E731
    v = {"Bash": lambda: i.get("description") or i.get("command", ""), "Read": lambda: "Read " + base(i.get("file_path", "")),
         "Write": lambda: "Wrote " + base(i.get("file_path", "")), "Edit": lambda: "Edited " + base(i.get("file_path", "")),
         "WebSearch": lambda: "Searched: " + str(i.get("query", "")), "WebFetch": lambda: "Opened " + str(i.get("url", "")),
         "Agent": lambda: "Helper: " + str(i.get("description", "")), "Task": lambda: "Helper: " + str(i.get("description", "")),
         "Skill": lambda: "Skill: " + str(i.get("skill", "")), "AskUserQuestion": lambda: "Asked you",
         "mcp__shell__make_podcast": lambda: "Podcast: " + str(i.get("title", "")), "mcp__shell__make_lesson": lambda: "Lesson: " + str(i.get("title", "")),
         "mcp__shell__podcasts": lambda: "Looked at your podcasts", "mcp__shell__player": lambda: f"Player: {i.get('do', '')} {i.get('what') or ''}".replace("_", " "),
         "mcp__shell__open": lambda: "Opened " + str(i.get("name", "")), "mcp__shell__show": lambda: "Showed " + base(i.get("path", "")),
         "mcp__shell__open_web": lambda: "Opened " + str(i.get("url", "")), "mcp__shell__terminal": lambda: "Terminal: " + str(i.get("name", "")),
         "mcp__shell__phone": lambda: "Phone: " + " ".join(str(i[k]) for k in ("do", "value", "label", "minutes") if i.get(k) not in (None, "")),
         "mcp__shell__phone_look": lambda: "Looked at the phone's screen",
         "mcp__shell__phone_touch": lambda: "On the phone: " + " ".join(str(i[k]) for k in ("do", "text", "x", "y") if i.get(k) not in (None, ""))}.get(name)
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
    if i.get("script") and name.startswith("mcp__shell__make_"):
        return str(i["script"])[:12000]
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
        self.ended = False                   # by us; else it was Android, short of memory
        self.draws = False                   # it changed something of the app's screens
        self.turn = self.yous = 0            # the event the turn began with, and the messages sent in it
        self.writes, self.long, self.told = "", 0, 0  # the tool whose input is being written, and how much of it
        cmd = [claude(), "-p",
               "--input-format", "stream-json", "--output-format", "stream-json", "--verbose", "--include-partial-messages",
               "--permission-prompts", "host", "--permission-prompt-tool", "stdio", "--permission-mode", "default" if opts["mode"] == "yolo" else opts["mode"]]
        cmd += ["--model", opts["model"]] if opts["model"] else []
        cmd += ["--effort", opts["effort"]] if opts["effort"] else []
        cmd += ["--append-system-prompt", "\n\n".join(x for x, on in ((APP, not opts["design"]), (DESIGN, opts["design"]), (SPOKEN, opts["voice"])) if on)]
        if opts["design"]:  # a change of the app's screens needs no commands and no internet, so that Claude has neither
            cmd += ["--tools", "Read,Edit,Write,AskUserQuestion", "--strict-mcp-config", "--disable-slash-commands"]
        else:
            cmd += ["--mcp-config", f"{CONF}/chat-tools.json", "--allowedTools", ",".join(f"mcp__shell__{t}" for t in QUICK)]
            cmd += ["--add-dir", UI] if os.path.isdir(UI) else []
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
        self.ended = True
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
            self.tell(t="end", ok=False, died=not self.ended, error="".join(self.err).strip()[-800:] or "Claude Code stopped.")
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
                self.writes, self.long, self.told = e["content_block"].get("name") or "", 0, 0
                self.tell(t="block", kind=kind, name=self.writes)
            elif e["type"] == "content_block_delta" and e["delta"].get("type") == "text_delta":
                self.streamed = True
                self.tell(t="text", d=e["delta"]["text"])
            elif e["type"] == "content_block_delta" and e["delta"].get("type") == "input_json_delta":
                self.long += len(e["delta"].get("partial_json") or "")
                if self.long - self.told > 700:
                    self.told = self.long
                    self.tell(t="writing", name=self.writes, long=self.long)
        elif t == "assistant":
            for c in d["message"].get("content") or []:
                if c["type"] == "tool_use":
                    if c["name"] != "Read" and UI in json.dumps(c.get("input") or {}):
                        self.draws, SCREENS.chat = True, self.chat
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
            path = str((r.get("input") or {}).get("file_path") or "")
            # In a change of the app all of the working copy is Claude's to edit. In a chat, which may have read things from the
            # internet, only what can do nothing (looks); a page can run commands, so for those the person is asked as for any file.
            files = SCREENS.holds(path) and (r["tool_name"] == "Read" or r["tool_name"] in ("Edit", "Write") and
                                             (self.opts["design"] or path.endswith((".css", ".svg", "/look.json"))))
            if files or self.opts["design"] and r["tool_name"] != "AskUserQuestion":
                self.answer(d["request_id"], files, why="Only the files of the app's screens can be changed here.")
                return
            if self.opts["mode"] == "yolo" and r["tool_name"] != "AskUserQuestion":  # a question is still the person's
                self.answer(d["request_id"], True)
                return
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
            self.tell(t="limits", limits=fresh())
        elif t == "result":
            self.busy, self.used = False, time.time()
            bad = d.get("is_error") or d.get("subtype") != "success"
            stopped = d.get("subtype") == "error_during_execution"
            self.tell(t="end", ok=not bad, ms=d.get("duration_ms"), stopped=stopped, screens=self.draws and bool(SCREENS.changed()),
                      error=None if not bad or stopped else str(d.get("result") or d.get("subtype")))
            WAKE.set()  # the archive takes in what was said


CHATS, TEXTS, SCREENS, LINE, RUNS, LIMITS, RUN_LOCK = Chats(), Texts(), Screens(), Line(), {}, {}, threading.Lock()


USED = [0.0, threading.Lock()]  # when Claude Code was last asked


def fresh():
    """The limits whose time is not over: after that the old number says nothing."""
    return {k: v for k, v in LIMITS.items() if (v.get("resets") or 0) > time.time()}


def moment(text, zone):
    """'Dec 31, 12:30pm', 'Jan 3, 2027, 2am' or '2am' as a time; None when it is something else."""
    try:
        zone = ZoneInfo(zone)
    except (ValueError, OSError, KeyError):  # that place is not known here
        zone = None
    now = datetime.now(zone)
    for form in ("%b %d, %Y, %I:%M%p", "%b %d, %Y, %I%p", "%b %d, %I:%M%p", "%b %d, %I%p", "%I:%M%p", "%I%p"):
        try:
            t = datetime.strptime(f"{text} 2000" if "%Y" not in form else text, form if "%Y" in form else form + " %Y")
        except ValueError:
            continue
        if "%b" not in form:
            t = t.replace(month=now.month, day=now.day)
        t = t.replace(year=t.year if "%Y" in form else now.year, tzinfo=zone)
        if "%Y" not in form and t.timestamp() < now.timestamp():
            t = t + timedelta(days=1) if "%b" not in form else t.replace(year=t.year + 1)
        return t.timestamp()
    return None


def usage():
    """What is used of the limits, also by terminals and other computers: Claude Code asks for it (/usage), without tokens."""
    with USED[1]:
        if time.time() - USED[0] > 90:
            USED[0] = time.time()
            try:
                r = subprocess.run([claude(), "-p", "/usage", "--output-format", "json", "--no-session-persistence", "--strict-mcp-config",
                                    "--setting-sources", ""], cwd=HOME, stdin=subprocess.DEVNULL, capture_output=True, text=True, timeout=50)
                said = str(json.loads(r.stdout).get("result"))
            except (OSError, ValueError, AttributeError, subprocess.TimeoutExpired):
                said = ""
            for what, used, until, zone in re.findall(r"^Current (session|week \(all models\)): (\d+)% used\b.*?\bresets (.+?) \((.+?)\)$", said, re.M):
                LIMITS["five_hour" if what == "session" else "seven_day"] = {"used": int(used) / 100, "resets": moment(until, zone) or time.time() + 300}
    return fresh()


def claude():
    return shutil.which("claude", path=f"{HOME}/.local/bin:/usr/local/bin:" + os.environ.get("PATH", "")) or "claude"


def send(b):
    text, chat = str(b.get("text") or ""), b.get("chat")
    pictures = [p for p in b.get("pictures") or [] if isinstance(p, dict) and p.get("type") in
                ("image/png", "image/jpeg", "image/webp", "image/gif") and isinstance(p.get("data"), str)][:8]
    if not text.strip() and not pictures:
        return 400, {"error": "nothing to send"}
    path = CHATS.path(chat) if chat else None
    if chat and not path and chat not in RUNS:
        return 404, {"error": "that chat is not here any more"}
    SCREENS.settle(chat)
    opts = {"mode": b.get("mode") if b.get("mode") in MODES else "default", "model": b.get("model") if b.get("model") in MODELS else "",
            "effort": b.get("effort") if b.get("effort") in EFFORTS else "", "voice": bool(b.get("voice")), "design": bool(b.get("design"))}
    if opts["design"]:
        opts["mode"], b["cwd"] = "default", UI
    with RUN_LOCK:
        run = RUNS.get(chat)
        if run and {run.opts["mode"], opts["mode"]} == {"yolo", "default"}:
            run.opts["mode"] = opts["mode"]  # that is decided here, so it counts at once, also while Claude works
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


def linux():
    """Starts the Linux desktop of this Ubuntu (the command `linux`, where there is one) and says where it is to be seen."""
    cmd, key = f"{HOME}/.local/bin/linux", f"{HOME}/linux-desktop/.key"
    if not os.access(cmd, os.X_OK):
        return 404, {"error": "There is no Linux desktop in Termux's Ubuntu."}
    try:
        r = subprocess.run([cmd, "start"], stdin=subprocess.DEVNULL, stdout=subprocess.PIPE, stderr=subprocess.STDOUT, text=True, timeout=45)
        if r.returncode:
            return 500, {"error": r.stdout.strip()[-300:] or "Linux did not start."}
        return 200, {"url": "http://127.0.0.1:8792/#k=" + open(key).read().strip()}
    except (OSError, subprocess.TimeoutExpired) as e:
        return 500, {"error": f"Linux did not start: {e}"}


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
            return self.reply(200, {"proof": proof(KEY, q["n"])})
        if not self.allowed():
            return
        num = lambda k: int(q[k]) if q.get(k, "").isdigit() else None  # noqa: E731
        if u.path == "/state":
            return self.reply(200, {"ok": True, "limits": fresh(), "running": {c: r.id for c, r in RUNS.items() if r.alive() and r.busy}})
        if u.path == "/usage":
            return self.reply(200, usage())
        if u.path == "/chats":
            return self.reply(200, CHATS.all(q.get("q", "")))
        if u.path == "/screens":
            return self.reply(200, SCREENS.changed())
        if u.path == "/find":
            TEXTS.keep_all()  # only what is new
            return self.reply(200, TEXTS.find(q.get("q", ""), chat=q.get("chat")))
        if u.path == "/text":
            return self.reply(200, TEXTS.read(q.get("id"), num("around"), num("before"), num("after")))
        if u.path == "/chat":
            got = CHATS.read(q.get("id"), num("before"))
            r = RUNS.get(q.get("id"))
            if got is None and not r:
                return self.reply(404, {"error": "that chat is not here any more"})
            live = {"run": r.id, "turn": r.turn, "yous": r.yous} if r and r.alive() and r.busy else {"run": None}
            return self.reply(200, {**(got or {"items": [], "before": 0}), **live})
        if u.path == "/orders":
            return self.stream(LINE.serve)
        if u.path == "/events":
            run = next((r for r in list(RUNS.values()) if r.id == q.get("run")), None)
            return self.follow(run, num("after") or 0) if run else self.reply(404, {"error": "gone"})
        self.reply(404, {"error": "?"})

    def stream(self, source):
        """Lines for as long as there are any: source gets the function that writes them."""
        self.close_connection = True
        self.send_response(200)
        self.send_header("Content-Type", "application/x-ndjson; charset=utf-8")
        self.send_header("Connection", "close")
        self.end_headers()

        def write(text):
            self.wfile.write(text.encode())
            self.wfile.flush()
        try:
            write("\n")
            source(write)
        except OSError:
            return

    def follow(self, run, n):
        def events(write, n=n):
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
                write("".join(json.dumps(e, ensure_ascii=False) + "\n" for e in new) or "\n")
                if new and new[-1]["t"] == "gone":
                    return
        self.stream(events)

    def do_POST(self):
        size = self.headers.get("Content-Length") or "0"
        if not re.fullmatch(r"\d{1,12}", size, re.A):  # below 0 would be: read on for ever
            self.close_connection = True
            return self.reply(400, {"error": "how much?"})
        size = int(size)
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
        if self.path == "/mcp":
            r = rpc(b)
            if r:
                return self.reply(200, r)
            self.send_response(202)
            self.send_header("Content-Length", "0")
            return self.end_headers()
        if self.path == "/did":
            LINE.did(b)
            return self.reply(200, {"ok": True})
        if self.path == "/send":
            return self.reply(*send(b))
        if self.path == "/answer" and run:
            return self.reply(200, {"ok": run.answer(b.get("rid"), bool(b.get("allow")), bool(b.get("always")), b.get("answers"))})
        if self.path == "/stop" and run:
            run.stop()
            return self.reply(200, {"ok": True})
        if self.path == "/screens" and isinstance(b.get("files"), dict):
            return self.reply(200, {"taken": SCREENS.put(b["files"], bool(b.get("fresh")))})
        if self.path == "/linux":
            return self.reply(*linux())
        if self.path == "/restart":  # what started this starts it again (chats keep in Termux, or the app)
            self.close_connection = True
            self.reply(200, {"ok": True})
            return threading.Thread(target=self.server.shutdown, daemon=True).start()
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
        tools_files()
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
                start_server("--stay")
        print(f"Type this in Shell: {c[:3]} {c[3:]}   (10 minutes, one use)")
    elif what == "tools":
        tools_stdio()
    elif what == "key":
        key()
        print(f"{CONF}/key")
    else:
        print(__doc__.strip())
