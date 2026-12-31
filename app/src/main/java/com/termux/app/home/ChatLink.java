package com.termux.app.home;

import android.content.Context;
import android.content.Intent;
import android.os.FileObserver;
import android.os.PowerManager;

import androidx.annotation.Nullable;

import com.termux.shared.termux.TermuxConstants;

import org.json.JSONException;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.net.HttpURLConnection;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.security.SecureRandom;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

/**
 * The line to chat.py, which runs Claude Code: it is started when a chat needs it and ends itself when it is idle.
 *
 * Claude is in this app's Ubuntu; until that is moved in, it can be in another app's (linked once with a code).
 * The key stays here: a page asks for things, it never sees the key. The other side proves that it has the key too
 * before it gets anything.
 */
final class ChatLink {

    private static final int PORT = 8840;
    private static final String SERVE = "exec ubuntu python3 -I "
        + TermuxConstants.TERMUX_PREFIX_DIR_PATH + "/share/shell/chat.py serve";

    /** What a running Claude does, as lines of JSON; cut() once, when there will be no more. */
    interface Events {
        void lines(String lines);
        void cut();
    }

    /** The line is not up; the message is why: none, asleep, stranger, failed (see connect) or cut. */
    static final class Down extends IOException {
        final String state;

        Down(String state) {
            super(say(state));
            this.state = state;
        }

        private static String say(String state) {
            switch (state) {
                case "none": return "Shell does not know a Claude yet. Open the Claude screen once.";
                case "asleep": return "Claude is asleep in Termux. The Claude screen can wake it.";
                case "stranger": return "Another program uses Claude's place on this phone.";
                case "failed": return "Claude did not start. Ubuntu may still be starting: try again in a moment.";
                default: return "The line to Claude broke.";
            }
        }
    }

    /** The other side said no, and why. */
    static final class Refused extends IOException {
        Refused(String why) { super(why); }
    }

    private final HomePanel panel;
    private final File linkedKey = new File(Commands.HOME, ".config/shell-chat/key");
    private final Object linking = new Object(); // its own lock: starting Claude can take half a minute
    private volatile boolean proven;
    private Follow shown; // what the Claude page follows
    private volatile String given = ""; // the app's pages as Claude has them
    private FileObserver starts;
    private PowerManager.WakeLock awake;

    ChatLink(HomePanel panel) {
        this.panel = panel;
    }

    /** Claude Code is in this app's own Ubuntu. */
    static boolean here() {
        if (!Commands.ubuntu()) return false;
        for (String p : new String[]{"root/.local/bin/claude", "usr/local/bin/claude", "usr/bin/claude"})
            if (Files.exists(new File(Commands.UBUNTU, p).toPath(), LinkOption.NOFOLLOW_LINKS)) return true;
        return false;
    }

    private String key() {
        File f = here() ? new File(Commands.UBUNTU, "root/.config/shell-chat/key") : linkedKey;
        try {
            String k = new String(Files.readAllBytes(f.toPath()), StandardCharsets.UTF_8).trim();
            return k.isEmpty() ? null : k;
        } catch (IOException e) {
            return null;
        }
    }

    /** up · none (no Claude known) · asleep (linked, but the other side is off) · stranger (something else has the port) · failed */
    private String connect() {
        synchronized (linking) { return connect1(); }
    }

    private String connect1() {
        boolean open = Commands.open(PORT);
        if (proven && open) return "up";
        proven = false;
        if (!open) {
            if (!here()) return key() == null ? "none" : "asleep";
            panel.parts.task(SERVE);
            try {
                for (int i = 0; i < 160 && !(Commands.open(PORT) && key() != null); i++) Thread.sleep(250);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return "failed";
            }
            if (!Commands.open(PORT)) return "failed";
        }
        if (key() == null) return "none";
        proven = prove();
        if (!proven) return "stranger";
        given = "";
        panel.tools.listen();
        return "up";
    }

    /** When Claude's side already runs (a Claude in a terminal started it): the app is there for its tools. Starts nothing. */
    void wake() {
        if (Commands.open(PORT) && key() != null) connect();
        File conf = new File(Commands.UBUNTU, "root/.config/shell-chat");
        synchronized (this) {
            if (starts != null || !conf.isDirectory()) return;
            starts = new FileObserver(conf, FileObserver.MOVED_TO | FileObserver.CLOSE_WRITE) {
                @Override
                public void onEvent(int event, @Nullable String name) {
                    if ("chat-tools.json".equals(name)) panel.later(ChatLink.this::wake, 1500); // chat.py writes it when it starts
                }
            };
            starts.startWatching();
        }
    }

    private boolean prove() {
        try {
            byte[] n = new byte[16];
            new SecureRandom().nextBytes(n);
            StringBuilder hex = new StringBuilder();
            for (byte b : n) hex.append(String.format("%02x", b));
            String said = new JSONObject(send("GET", "/hello?n=" + hex, null, null)[1]).getString("proof");
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(key().getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
            StringBuilder want = new StringBuilder();
            for (byte b : mac.doFinal(("shell-chat " + hex).getBytes(StandardCharsets.UTF_8))) want.append(String.format("%02x", b));
            return MessageDigest.isEqual(want.toString().getBytes(StandardCharsets.UTF_8), said.getBytes(StandardCharsets.UTF_8));
        } catch (IOException | JSONException | GeneralSecurityException | RuntimeException e) {
            return false;
        }
    }

    private static HttpURLConnection to(String method, String path, String key, int wait) throws IOException {
        HttpURLConnection c = (HttpURLConnection) new URL("http://127.0.0.1:" + PORT + path).openConnection(java.net.Proxy.NO_PROXY);
        c.setRequestMethod(method);
        c.setConnectTimeout(3000);
        c.setReadTimeout(wait);
        c.setUseCaches(false);
        if (key != null) c.setRequestProperty("X-Key", key);
        return c;
    }

    private static String[] send(String method, String path, String body, String key) throws IOException {
        HttpURLConnection c = to(method, path, key, 60_000);
        try {
            if (body != null) {
                byte[] b = body.getBytes(StandardCharsets.UTF_8);
                c.setDoOutput(true);
                c.setRequestProperty("Content-Type", "application/json");
                c.setFixedLengthStreamingMode(b.length);
                c.getOutputStream().write(b);
            }
            int code = c.getResponseCode();
            InputStream in = code < 400 ? c.getInputStream() : c.getErrorStream();
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] part = new byte[16384];
            for (int n; in != null && (n = in.read(part)) > 0; ) out.write(part, 0, n);
            return new String[]{String.valueOf(code), new String(out.toByteArray(), StandardCharsets.UTF_8)};
        } finally {
            c.disconnect();
        }
    }

    /** {code, text}. Asked again when the line had just closed, but nothing is ever sent twice. */
    private String[] request(String method, String path, String body) throws IOException {
        for (int i = 0; ; i++) {
            String state = connect();
            if (!"up".equals(state)) throw new Down(state);
            try {
                return send(method, path, body, key());
            } catch (IOException e) {
                proven = false;
                if (i > 0 || body != null) throw new Down("cut");
            }
        }
    }

    JSONObject json(String method, String path, JSONObject body) throws IOException, JSONException {
        String[] r = request(method, path, body == null ? null : body.toString());
        JSONObject o = new JSONObject(r[1]);
        if (!"200".equals(r[0])) throw new Refused(o.optString("error", r[1]));
        return o;
    }

    /** Gives Claude the app's pages, which it may change (not while it does). @param fresh what it had begun there goes */
    void give(JSONObject pages, boolean fresh) throws IOException, JSONException {
        String text = pages.toString();
        if (!fresh && text.equals(given)) return;
        boolean has = json("POST", "/screens", new JSONObject().put("files", pages).put("fresh", fresh)).optBoolean("taken");
        given = has ? text : "";
    }

    /** reply(id, code, text) in the page; code 0 with the state of the line when it is not up. */
    void ask(OwnPage page, String id, String method, String path, String body) {
        try {
            if ("/send".equals(path)) give(panel.screens.all(), false);
            String[] r = request(method, path, body);
            page.call("reply", id, Integer.parseInt(r[0]), r[1]);
        } catch (Down e) {
            page.call("reply", id, 0, e.state);
        } catch (IOException | JSONException e) {
            page.call("reply", id, 500, String.valueOf(e.getMessage()));
        }
    }

    // ---- lines that stay open

    /** One line of what a run does. close() ends it without a cut(). */
    final class Follow {
        final String run;
        private HttpURLConnection c;
        private boolean closed;

        private Follow(String run) {
            this.run = run;
        }

        private synchronized boolean open(HttpURLConnection now) {
            c = now;
            return !closed;
        }

        void close() {
            HttpURLConnection was;
            synchronized (this) {
                closed = true;
                was = c;
            }
            if (was != null) new Thread(was::disconnect).start(); // never on the main thread
        }

        private void read(int after, Events hearer) {
            try {
                String state = connect();
                if (!"up".equals(state)) throw new Down(state);
                HttpURLConnection now = to("GET", "/events?run=" + run + "&after=" + after, key(), 150_000);
                if (!open(now)) return;
                if (now.getResponseCode() != 200) throw new Down("cut");
                BufferedReader r = new BufferedReader(new InputStreamReader(now.getInputStream(), StandardCharsets.UTF_8));
                StringBuilder batch = new StringBuilder();
                for (String l; (l = r.readLine()) != null; ) {
                    if (l.isEmpty()) continue;
                    batch.append(l).append('\n');
                    if (r.ready() && batch.length() < 100_000) continue; // what is there already goes together
                    synchronized (this) { if (closed) return; }
                    hearer.lines(batch.toString());
                    batch.setLength(0);
                }
            } catch (IOException e) {
                // the same as its end
            }
            synchronized (this) { if (closed) return; }
            hearer.cut();
        }
    }

    /** Reads what a run does from event `after` on, until it ends. */
    Follow follow(String run, int after, Events to) {
        Follow f = new Follow(run);
        panel.pool.execute(() -> f.read(after, to));
        return f;
    }

    /** The same for the Claude page: onEvents(run, lines), then onCut(run). One at a time; "" ends it. */
    synchronized void follow(OwnPage page, String run, int after) {
        if (shown != null) shown.close();
        shown = run.isEmpty() ? null : follow(run, after, new Events() {
            @Override public void lines(String lines) { page.call("onEvents", run, lines); }
            @Override public void cut() { page.call("onCut", run); }
        });
    }

    /** Stops what the Claude page is following. */
    void stop() {
        String run;
        synchronized (this) { run = shown == null ? "" : shown.run; }
        try {
            if (!run.isEmpty()) json("POST", "/stop", new JSONObject().put("run", run));
        } catch (IOException | JSONException e) {
            panel.toast(e.getMessage());
        }
    }

    /** The line to it ended. What listens on its port from now on may be another program: it proves itself before it gets the key. */
    void ended() {
        proven = false;
    }

    /** Whether the other side is there (again). */
    boolean stands() {
        synchronized (linking) { return proven = Commands.open(PORT) && key() != null && prove(); }
    }

    /** What the app is asked to do (Tools), one order a line. */
    HttpURLConnection orders() throws IOException {
        return to("GET", "/orders", key(), 300_000);
    }

    /** Links to a Claude in another app's Ubuntu, with the code it shows. */
    void pair(OwnPage page, String id, String code) {
        try {
            if (!Commands.open(PORT)) { page.call("reply", id, 0, "asleep"); return; }
            String[] r = send("POST", "/pair", new JSONObject().put("code", code).toString(), null);
            if ("200".equals(r[0])) {
                //noinspection ResultOfMethodCallIgnored
                linkedKey.getParentFile().mkdirs();
                //noinspection ResultOfMethodCallIgnored
                linkedKey.delete();
                try (FileOutputStream out = new FileOutputStream(linkedKey)) {
                    android.system.Os.fchmod(out.getFD(), 0600);
                    out.write(new JSONObject(r[1]).getString("key").getBytes(StandardCharsets.UTF_8));
                }
                proven = false;
            }
            page.call("reply", id, Integer.parseInt(r[0]), "200".equals(r[0]) ? "{}" : r[1]);
        } catch (IOException | JSONException | android.system.ErrnoException e) {
            page.call("reply", id, 0, "cut");
        }
    }

    /** Opens Termux, where a new session wakes the Claude there and opens this app again (chats wake in shell/old-termux). */
    void wakeThere(OwnPage page, String id) {
        // As its "New session" shortcut does: also a Termux that is open already begins a new session then, and what runs in it goes on.
        Intent termux = new Intent(Intent.ACTION_RUN).setClassName("com.termux", "com.termux.app.TermuxActivity")
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TASK);
        if (termux.resolveActivityInfo(panel.a.getPackageManager(), 0) == null) { page.call("reply", id, 500, "Termux is not on this phone."); return; }
        // Open while this app waits: that is how the other side knows who opened Termux.
        try (ServerSocket asks = new ServerSocket(PORT + 2, 4, InetAddress.getByAddress(new byte[]{127, 0, 0, 1}))) {
            panel.main(() -> panel.a.startActivity(termux));
            boolean linked = key() != null; // if not, Termux comes back with a code, also when the Claude there is awake: that takes a moment
            for (int i = 0; i < 100 && !(Commands.open(PORT) && (linked || i > 50)); i++) Thread.sleep(300);
        } catch (IOException e) {
            page.call("reply", id, 500, String.valueOf(e.getMessage()));
            return;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return;
        }
        page.call("reply", id, Commands.open(PORT) ? 200 : 504, "{}");
    }

    /** The processor stays on while Claude works (an hour at most), also with the screen off, and not a moment longer. */
    synchronized void busy(boolean on) {
        if (awake == null) {
            if (!on) return;
            awake = ((PowerManager) panel.a.getApplicationContext().getSystemService(Context.POWER_SERVICE)).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "shell:claude");
            awake.setReferenceCounted(false);
        }
        if (on) awake.acquire(60 * 60_000L); else if (awake.isHeld()) awake.release();
    }

    synchronized boolean isBusy() {
        return awake != null && awake.isHeld();
    }

    /** The Claude page is gone: what runs goes on without it, and it looks again when it is back. */
    synchronized void left() {
        busy(false);
        if (shown != null) shown.close();
        shown = null;
    }

    void destroy() {
        left();
        synchronized (this) {
            if (starts != null) starts.stopWatching();
            starts = null;
        }
    }
}
