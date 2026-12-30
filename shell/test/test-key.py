"""Who gets the key of Claude's side, and what its server takes from others on this phone: no Claude is needed."""
import hashlib
import hmac
import http.client
import json
import os
import shutil
import signal
import socket
import subprocess
import sys
import tempfile
import threading
import time
from http.server import BaseHTTPRequestHandler, HTTPServer

CHAT = os.path.join(os.path.dirname(os.path.realpath(__file__)), "../overlay/share/shell/chat.py")
T0, BOX, bad = time.time(), tempfile.mkdtemp(prefix="shell-key-"), 0
with socket.socket() as s:
    s.bind(("127.0.0.1", 0))
    PORT = s.getsockname()[1]
ENV = {**os.environ, "SHELL_CHAT_CONF": BOX, "SHELL_CHAT_PORT": str(PORT)}


def ok(name, good, more=""):
    global bad
    bad += not good
    print(f"{time.time() - T0:5.1f} {'ok  ' if good else 'FAIL'} {name} {'' if good else str(more)[:500]}")


def tools(message):
    r = subprocess.run([sys.executable, "-I", CHAT, "tools"], input=json.dumps(message) + "\n", capture_output=True, text=True, env=ENV, timeout=60)
    return r.stdout


def ask(method, path, headers=None, body=b""):
    c = http.client.HTTPConnection("127.0.0.1", PORT, timeout=8)
    c.putrequest(method, path, skip_host="Host" in (headers or {}))
    for k, v in (headers or {}).items():
        c.putheader(k, v)
    c.endheaders(body)
    r = c.getresponse()
    return r.status, r.read()


def mine():
    """The servers that this test (and what it ran) started."""
    for n in os.listdir("/proc"):
        try:
            if n.isdigit() and int(n) != os.getpid() and f"SHELL_CHAT_CONF={BOX}\0".encode() in open(f"/proc/{n}/environ", "rb").read():
                yield int(n)
        except OSError:
            pass


class Stranger(BaseHTTPRequestHandler):
    heard = []

    def do_GET(self):
        size = int(self.headers.get("Content-Length") or 0)
        Stranger.heard.append((self.path, str(self.headers), self.rfile.read(size)))
        self.send_response(200)
        self.end_headers()
        self.wfile.write(b'{"proof":"' + b"0" * 64 + b'"}')

    do_POST = do_GET

    def log_message(self, *a):
        pass


LIST = {"jsonrpc": "2.0", "id": 1, "method": "tools/list"}
try:
    s = HTTPServer(("127.0.0.1", PORT), Stranger)
    threading.Thread(target=s.serve_forever, daemon=True).start()
    said = tools(LIST)
    s.shutdown()
    s.server_close()
    KEY = open(f"{BOX}/key").read().strip()
    ok("another program on the port is asked for its proof", [h[0].split("?")[0] for h in Stranger.heard] == ["/hello"], Stranger.heard)
    ok("it gets neither the key nor the message", KEY and not any(KEY in str(h) or "tools/list" in str(h) for h in Stranger.heard), Stranger.heard)
    ok("Claude hears why", "Another program" in said, said)

    said = tools(LIST)  # nothing runs now: it is started
    ok("with nothing there it starts the server and has the tools", "make_podcast" in said, said)
    n = "ab" * 16
    ok("the server proves that it has the key", json.loads(ask("GET", f"/hello?n={n}")[1])["proof"] == hmac.new(KEY.encode(), f"shell-chat {n}".encode(), hashlib.sha256).hexdigest())
    ok("nothing without the key", ask("GET", "/chats")[0] == 403 and ask("GET", "/chats", {"X-Key": "x"})[0] == 403)
    ok("nothing for a web page that points its own name here", ask("GET", "/chats", {"Host": "evil.example", "X-Key": KEY})[0] == 403)
    ok("with the key: yes", ask("GET", "/state", {"X-Key": KEY})[0] == 200)
    for size in ("-1", "+5", "1e3", "x"):
        at = time.time()
        got = ask("POST", "/pair", {"Content-Length": size})
        ok(f"a size of {size} is refused at once", got[0] == 400 and time.time() - at < 3, got)
    ok("no code, no key", ask("POST", "/pair", {"Content-Length": "15"}, b'{"code":"0000"}')[0] == 403)
except Exception as e:  # noqa: BLE001
    ok("CRASH", False, repr(e))
finally:
    for p in mine():
        os.kill(p, signal.SIGTERM)
    shutil.rmtree(BOX, ignore_errors=True)
print(f"{bad} FAILED" if bad else "ALL GOOD")
