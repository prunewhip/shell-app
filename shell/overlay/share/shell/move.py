#!/usr/bin/env python3
"""Moves the Ubuntu of another Termux on this phone into Shell, and copies the home folder of that Termux.

  move.py give    there, in plain Termux (not inside Ubuntu): `chats move`
  move.py take    here: `move-in`

A phone has no room for two of them. So each file goes over, is checked, is safely on the disk here, and only then goes away
there. It can be paused, stopped or cut off at any point: the same commands go on with what is left. Both sides prove that they
have the key they were linked with.
"""
import errno
import hashlib
import hmac
import json
import os
import secrets
import shutil
import socket
import struct
import subprocess
import sys
import threading
import time

PORT = int(os.environ.get("SHELL_MOVE_PORT", 8841))
OLD, NEW = "/data/data/com.termux/files/", "/data/data/home.shell/files/"
FROM, TO = os.environ.get("SHELL_MOVE_FROM", OLD), os.environ.get("SHELL_MOVE_TO", NEW)
BOX = "usr/var/lib/proot-distro/containers/ubuntu"
PARTS = ((BOX, BOX, True), ("home", "home/from-termux", False))  # there, here, whether it goes away there
MARK = f"{BOX}/.moving"                             # Ubuntu is not whole yet; its lines are the folders' modes and times
BATCH, FILES, OPEN = 96 << 20, 1500, 3              # so much goes before it must be on the disk, and so many of those at once
ROOM = 200 << 20                                    # stays free on the phone
CUT = 0xFFFFFFFF


class Broke(Exception):
    """Why it cannot go on now, in words for the person."""


def key(path):
    try:
        with open(path) as f:
            return f.read().strip().encode()
    except OSError:
        return b""


def proof(k, who, a, b):
    return hmac.new(k, f"shell-move {who} {a} {b}".encode(), hashlib.sha256).hexdigest()


def size(n):
    return f"{n / 1e9:.1f} GB" if n >= 1e8 else f"{n / 1e6:.0f} MB"


# ---- there

MODES = {}  # of folders that had to be opened to be read


def walk(root, need=0o500):
    """(kind, path below root, stat) of everything; a folder comes before what is in it, and is opened when it is not (need)."""
    left = [""]
    while left:
        rel = left.pop()
        path = os.path.join(root, rel) if rel else root
        s = os.lstat(path)
        yield "d", rel, s
        if s.st_mode & need != need:
            MODES.setdefault(path, s.st_mode)
            os.chmod(path, s.st_mode & 0o7777 | need)
        with os.scandir(path) as it:
            found = sorted(it, key=lambda e: e.name)
        for e in found:
            r = os.path.join(rel, e.name) if rel else e.name
            if e.is_symlink():
                yield "l", r, e.stat(follow_symlinks=False)
            elif e.is_dir(follow_symlinks=False):
                left.append(r)
            elif e.is_file(follow_symlinks=False):
                yield "f", r, e.stat(follow_symlinks=False)
            # sockets and pipes belong to programs that have ended


class Giver:
    def __init__(self, sock):
        self.sock, self.read, self.out = sock, sock.makefile("rb"), sock.makefile("wb", 1 << 20)
        self.cond, self.sent, self.at, self.waits, self.bad, self.end = threading.Condition(), [], 0, 0, {}, None

    def close(self):
        for x in (self.out, self.read, self.sock):
            try:
                x.close()
            except OSError:
                pass  # the line broke; what was still to go over stays here

    def greet(self, k):
        mine, hello = secrets.token_hex(16), json.loads(self.read.readline() or b"{}")
        theirs = str(hello.get("n"))
        self.out.write((json.dumps({"n": mine, "p": proof(k, "give", theirs, mine)}) + "\n").encode())
        self.out.flush()
        if not hmac.compare_digest(str(json.loads(self.read.readline() or b"{}").get("p")), proof(k, "take", mine, theirs)):
            raise Broke("What answers there is not your Shell. Link them again first: chats link")
        threading.Thread(target=self.hear, daemon=True).start()

    def hear(self):
        """Something is safely there: only now does it go away here."""
        try:
            for line in self.read:
                m = json.loads(line)
                if "bad" in m:
                    with self.cond:
                        self.bad.update({str(path): m["why"] for n, path in self.sent if n == m["bad"]})
                        self.sent = [x for x in self.sent if x[0] != m["bad"]]
                    continue
                if "ok" in m:
                    with self.cond:
                        gone, self.sent = [x for x in self.sent if x[0] <= m["ok"]], [x for x in self.sent if x[0] > m["ok"]]
                    for _, path in gone:
                        if path:
                            os.unlink(path)
                with self.cond:
                    self.waits -= "sync" in m
                    self.end = m if "done" in m else self.end
                    self.cond.notify_all()
        except (OSError, ValueError) as e:
            print(e, file=sys.stderr)
        with self.cond:
            self.end = self.end or {"cut": True}
            self.cond.notify_all()

    def frame(self, o):
        b = json.dumps(o).encode()
        self.out.write(struct.pack(">I", len(b)) + b)

    def sync(self, until=0):
        """What went so far shall be on the disk there; waits while more than `until` of these are open."""
        self.frame({"k": "s"})
        self.out.flush()
        with self.cond:
            self.waits += 1
            while self.waits > until and not self.end:
                self.cond.wait(5)
            if self.end:
                raise Broke("Shell stopped it.")

    def file(self, path, rel, part, s, goes):
        try:
            if not s.st_mode & 0o400:
                os.chmod(path, s.st_mode & 0o7777 | 0o600)
            f = open(path, "rb", buffering=0)
        except OSError as e:
            self.bad[path] = str(e)
            return False
        self.at += 1
        self.frame({"k": "f", "p": rel, "o": part, "m": s.st_mode & 0o7777, "t": s.st_mtime_ns, "s": s.st_size})
        h = hashlib.sha256()
        with f:
            try:
                while b := f.read(min(s.st_size + 1, 1 << 20)):
                    h.update(b)
                    self.out.write(struct.pack(">I", len(b)))
                    self.out.write(b)
            except OSError as e:
                if e.errno != errno.EIO:
                    raise
                self.bad[path] = "it cannot be read: " + str(e)
                self.out.write(struct.pack(">I", CUT))
                return False
        with self.cond:
            self.sent.append((self.at, path if goes else None))
        self.out.write(struct.pack(">I", 0) + h.digest())
        return True

    def all(self):
        n = b = 0
        parts = []
        for i, (there, _, goes) in enumerate(PARTS):
            root = os.path.join(FROM, there)
            if not os.path.isdir(root):
                continue
            pn = pb = 0
            for kind, _, s in walk(root):
                pn, pb = pn + (kind != "d"), pb + (s.st_size if kind == "f" else 0)
            v = os.statvfs(root)
            if not goes and pb + 3 * ROOM > v.f_bavail * v.f_frsize:
                self.bad[root] = f"no room for a copy, {size(pb)}"
                continue
            parts.append((i, root, goes))
            n, b = n + pn, b + pb
        self.frame({"k": "all", "n": n, "b": b})
        print(f"{n:,} files, {size(b)}. How far it is shows in Shell; both apps stay open.", flush=True)
        files = bytes_ = 0
        for i, root, goes in parts:
            for kind, rel, s in walk(root, 0o700 if goes else 0o500):
                path = os.path.join(root, rel) if rel else root
                if kind == "d":
                    self.frame({"k": "d", "p": rel, "o": i, "m": MODES.get(path, s.st_mode) & 0o7777, "t": s.st_mtime_ns})
                    if s.st_mode & 0o700 != 0o700:
                        self.sync()  # it is written down there before it is opened here
                elif kind == "l":
                    self.at += 1
                    with self.cond:
                        self.sent.append((self.at, path if goes else None))
                    self.frame({"k": "l", "p": rel, "o": i, "to": os.readlink(path), "t": s.st_mtime_ns})
                    files += 1
                elif self.file(path, rel, i, s, goes):
                    files, bytes_ = files + 1, bytes_ + s.st_size
                if files >= FILES or bytes_ >= BATCH:
                    files = bytes_ = 0
                    self.sync(OPEN - 1)
        self.sync()
        self.frame({"k": "end"})
        self.out.flush()
        with self.cond:
            while not self.end:
                self.cond.wait(5)
        if "done" not in self.end:
            raise Broke("The line broke just before the end.")
        for root in (root for _, root, goes in parts if goes):
            for path, _, names in os.walk(root, topdown=False):
                for x in names:  # sockets and pipes
                    if not os.path.islink(p := os.path.join(path, x)) and not os.path.isfile(p):
                        os.unlink(p)
                try:
                    os.rmdir(path)
                except OSError:
                    pass  # something stays there: it is told below
        return self.bad


def give():
    k = key(os.path.join(FROM, BOX, "rootfs/root/.config/shell-chat/key")) or key(os.path.join(FROM, "usr/var/shell-move-key"))
    if not k:
        sys.exit("Shell does not know this Termux yet. First:  chats link" if os.path.isdir(os.path.join(FROM, BOX)) else
                 "There is no Ubuntu here (any more): nothing to move.")
    spare = os.path.join(FROM, "usr/var/shell-move-key")  # the key itself moves too
    with open(os.open(spare, os.O_WRONLY | os.O_CREAT | os.O_TRUNC, 0o600), "wb") as f:
        f.write(k)
    said, box = "", os.path.join(FROM, BOX)
    while True:
        g = None
        try:
            s = socket.create_connection(("127.0.0.1", PORT), 5)
            s.settimeout(None)
            g = Giver(s)
            print("\nMoving. ", end="", flush=True)
            g.greet(k)
            bad = g.all()
            os.unlink(spare)
            print("\nDone: everything is in Shell now, and runs there.")
            for p, why in list(bad.items())[:20]:
                print(f"  stayed here: {p} ({why})")
            return
        except Broke as e:
            why = str(e)
        except (OSError, ValueError) as e:
            if g is None and not (os.path.isdir(box) and any(kind != "d" for kind, _, _ in walk(box))):
                print("Nothing is left here to move: Ubuntu is in Shell. Should Shell still wait for it, type  chats move  again.")
                return  # the key stays, for that case
            why = "Waiting for Shell: tap Start there." if g is None else f"The line broke ({e})."
        finally:
            if g:
                g.close()
        if why != said:
            print(why + ("" if g is None else " Nothing is lost. It goes on when Shell does; Ctrl+C ends it here."), flush=True)
            said = why
        time.sleep(1.5)


# ---- here

class Taker:
    def __init__(self):
        self.pause = self.stop = False
        self.all = {"n": 0, "b": 0}
        self.n = self.b = self.at = 0
        self.bad, self.began, self.name = [], time.time(), ""
        self.mark = os.path.join(TO, MARK)

    def room(self):
        v = os.statvfs(TO)
        return v.f_bavail * v.f_frsize

    def tell(self, **o):
        self.sock.sendall((json.dumps(o) + "\n").encode())

    def exact(self, n):
        b = self.read.read(n)
        if len(b) < n:
            raise Broke("The line to Termux broke.")
        return b

    def rest(self):
        """Between two files: pause, or stop."""
        if self.pause or self.stop:
            self.safe()
            while self.pause and not self.stop:
                time.sleep(.15)
            if self.stop:
                raise Broke("Stopped.")

    def safe(self):
        os.sync()
        self.tell(ok=self.at)

    def file(self, m, path):
        tmp, f, why, h = os.path.join(os.path.dirname(path), ".moving~"), None, "", hashlib.sha256()
        if m["s"] + ROOM > self.room():
            self.safe()  # what is here already can go there, which makes room
            for _ in range(200):
                if m["s"] + ROOM <= self.room() or self.stop:
                    break
                time.sleep(.15)
            else:
                raise Broke(f"The phone is full: {size(m['s'])} are needed for one file. Make room, then go on.")
        try:
            self.clear(tmp)
            f = open(os.open(tmp, os.O_WRONLY | os.O_CREAT | os.O_EXCL | os.O_NOFOLLOW, 0o600), "wb", buffering=0)
        except OSError as e:
            why = str(e)
        try:
            holes = False
            while (n := struct.unpack(">I", self.exact(4))[0]) and n != CUT:
                b = self.exact(n)
                h.update(b)
                self.b += n
                if f and not why:
                    try:
                        holes = n >= 65536 and not any(b[:64]) and not b.strip(b"\0")
                        rest = memoryview(b)
                        while rest and not holes:
                            rest = rest[f.write(rest):]
                        holes and f.seek(n, 1)
                    except OSError as e:
                        if e.errno == errno.ENOSPC:
                            raise Broke("The phone is full. Make room, then go on.") from e
                        why = str(e)
            if n == CUT:
                why = "it could not be read there"
            elif self.exact(32) != h.digest():
                why = why or "it did not arrive as it was sent"
            if f and not why:
                f.truncate() if holes else None
                f.close()
                os.utime(tmp, ns=(m["t"], m["t"]))
                self.clear(path)
                os.rename(tmp, path)
                os.chmod(path, m["m"])
        except OSError as e:
            why = str(e)
        finally:
            if f:
                f.close()
        return why

    @staticmethod
    def clear(path):
        """What an attempt before this one left there."""
        try:
            os.unlink(path)
        except FileNotFoundError:
            pass

    def one(self, m):
        """Takes in one thing; the reason when that did not work."""
        base, rel = os.path.join(TO, PARTS[m["o"]][1]), m["p"]
        if rel.startswith("/") or ".." in rel.split("/"):
            raise Broke("Termux sent a path that is none.")
        path = os.path.join(base, rel) if rel else base
        if m["k"] == "d":
            os.makedirs(path, exist_ok=True)
            os.chmod(path, m["m"] | 0o700)
            self.modes.write(json.dumps([path, m["m"], m["t"]]) + "\n")
            return ""
        self.at += 1
        self.n += 1
        self.name = f"{rel}"
        if m["k"] == "f":
            return self.file(m, path)
        to = NEW + m["to"][len(OLD):] if m["to"].startswith(OLD) else m["to"]
        self.clear(path)
        os.symlink(to, path)
        os.utime(path, ns=(m["t"], m["t"]), follow_symlinks=False)
        return ""

    def finish(self):
        """The folders get their own modes and times, and Ubuntu is whole."""
        self.modes.close()
        first = {}
        with open(self.mark) as f:
            for line in f:
                try:
                    p, mode, t = json.loads(line)
                except ValueError:
                    continue  # cut off while it was written
                first.setdefault(p, (mode, t))  # the first is the real one: moving things out changes them there
        for p in sorted(first, key=len, reverse=True):
            try:
                os.utime(p, ns=(first[p][1],) * 2)
                os.chmod(p, first[p][0])
            except OSError:
                pass
        os.unlink(self.mark)
        os.sync()

    def run(self, sock, k):
        self.sock, self.read = sock, sock.makefile("rb", 1 << 20)
        mine = secrets.token_hex(16)
        self.tell(n=mine)
        them = json.loads(self.read.readline(4096) or b"{}")
        if not hmac.compare_digest(str(them.get("p")), proof(k, "give", mine, str(them.get("n")))):
            raise Broke("Something else than your Termux came. It got nothing.")
        self.tell(p=proof(k, "take", str(them["n"]), mine))
        self.n = self.b = self.at = 0
        os.makedirs(os.path.dirname(self.mark), exist_ok=True)
        with open(self.mark, "a") as self.modes:
            self.modes.write("\n")
            while True:
                self.rest()
                m = json.loads(self.exact(struct.unpack(">I", self.exact(4))[0]))
                if m["k"] == "all":
                    self.all, self.began = m, time.time()
                elif m["k"] == "s":
                    self.modes.flush()
                    os.sync()
                    self.tell(ok=self.at, sync=1)
                elif m["k"] == "end":
                    self.finish()
                    self.tell(done=self.n)
                    return
                else:
                    try:
                        why = self.one(m)
                    except OSError as e:
                        why = str(e)
                    if why and m["k"] != "d":
                        self.bad.append((m["p"], why))
                        self.tell(bad=self.at, why=why)


def take():
    k = key(os.path.join(TO, "home/.config/shell-chat/key"))
    if not k:
        sys.exit("Shell does not know your Termux yet. Type there first:  chats link")
    if os.path.isdir(os.path.join(TO, BOX, "rootfs/usr")) and not os.path.exists(os.path.join(TO, MARK)):
        sys.exit("There is an Ubuntu in Shell already, so none is moved in.")
    t = Taker()
    state = {"text": "Waiting for Termux: type there  chats move", "over": False}

    def keys():
        while c := os.read(0, 1):
            t.pause = not t.pause if c in b"p \n" else t.pause
            t.stop = t.stop or c == b"q"

    def draw():
        wide, last = min(shutil.get_terminal_size().columns, 60) - 4, [(time.time(), 0)]
        while not state["over"]:
            now, b, all_ = time.time(), t.b, t.all["b"] or 1
            last = [x for x in last if now - x[0] < 12 and x[1] <= b][-60:] + [(now, b)]
            speed = (b - last[0][1]) / max(.5, now - last[0][0])
            left = (t.all["b"] - b) / speed / 60 if speed > 1e5 else 0
            part = min(1, b / all_) if t.all["n"] else 0
            bar = "█" * int(part * wide) + "░" * (wide - int(part * wide))
            text = state["text"] or ("Paused. p goes on." if t.pause else f"{size(b)} of {size(t.all['b'])}"
                                     + (f" · about {max(1, round(left))} min left" if left else ""))
            print(f"\033[4A\033[2K  \033[33m{bar}\033[0m\n\033[2K  {text[:wide]}\n\033[2K  \033[2m{t.name[-wide:]}\033[0m\n"
                  "\033[2K  \033[1mp\033[0m pause   \033[1mq\033[0m stop (it goes on later)", flush=True)
            time.sleep(.4)

    server = socket.socket()
    server.setsockopt(socket.SOL_SOCKET, socket.SO_REUSEADDR, 1)
    try:
        server.bind(("127.0.0.1", PORT))
    except OSError:
        sys.exit("It is already moving: in another tab, or a program that has not ended yet.")
    server.listen(1)
    server.settimeout(.5)
    print("\n  \033[1mMoving into Shell\033[0m\n  Each file is checked here before the old one goes.\n\n\n\n\n")
    if sys.stdin.isatty():
        import atexit
        import termios
        import tty
        atexit.register(termios.tcsetattr, 0, termios.TCSANOW, termios.tcgetattr(0))
        tty.setcbreak(0)  # one key, no Enter
        threading.Thread(target=keys, daemon=True).start()
        threading.Thread(target=draw, daemon=True).start()
    try:
        while True:
            try:
                sock = server.accept()[0]
            except TimeoutError:
                if t.stop:
                    raise Broke("Stopped.") from None
                continue
            sock.settimeout(None)
            state["text"] = ""
            try:
                with sock:
                    t.run(sock, k)
                break
            except (OSError, ValueError, KeyError):
                state["text"] = "The line to Termux broke. Type there  chats move"
            except Broke as e:
                if "line to Termux" not in str(e) and "Something else" not in str(e):
                    raise
                state["text"] = str(e) + " Type there  chats move"
    except Broke as e:
        state["over"] = True
        time.sleep(.5)
        print(f"\n  {e} Nothing is lost. It goes on with:  move-in")
        sys.exit(1)
    state["over"] = True
    time.sleep(.5)
    print(f"\n  \033[1;32mDone.\033[0m {t.n:,} files, {size(t.b)}.")
    for p, why in t.bad[:20]:
        print(f"  stayed in Termux: {p} ({why})")


def running():
    """What still runs in the old Ubuntu."""
    r = subprocess.run(["pgrep", "-x", "proot"], capture_output=True, text=True).stdout.split()
    return [p for p in r if p.isdigit()]


if __name__ == "__main__":
    what = sys.argv[1] if len(sys.argv) > 1 else ""
    try:
        if what == "give":
            if running() and "SHELL_MOVE_FROM" not in os.environ:
                input("Ubuntu still runs here, and Claude or others in it. Moving ends them.\nEnter: end them and go on.  Ctrl+C: not now. ")
                for sig in ("-TERM", "-KILL"):
                    subprocess.run(["pkill", sig, "-x", "proot"])
                    for _ in range(30):
                        if not running():
                            break
                        time.sleep(.2)
                running() and sys.exit("Something in Ubuntu does not end. Close the other tabs of Termux and try again.")
            give()
        elif what == "take":
            take()
        else:
            print(__doc__.strip())
    except KeyboardInterrupt:
        sys.exit("\nStopped. Nothing is lost: the same command goes on from here.")
