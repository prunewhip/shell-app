package com.termux.app.home;

import android.content.Context;
import android.os.PowerManager;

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
    private static final String SERVE = "exec proot-distro login ubuntu -- python3 -I "
        + TermuxConstants.TERMUX_PREFIX_DIR_PATH + "/share/shell/chat.py serve";

    private final HomePanel panel;
    private final File linkedKey = new File(Commands.HOME, ".config/shell-chat/key");
    private final Object following = new Object();
    private volatile boolean proven;
    private HttpURLConnection stream;
    private String streamRun = "";
    private PowerManager.WakeLock awake;

    ChatLink(HomePanel panel) {
        this.panel = panel;
    }

    /** Claude Code is in this app's own Ubuntu. */
    static boolean here() {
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
    private synchronized String connect() {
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
        return proven ? "up" : "stranger";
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

    /** reply(id, code, text) in the page; code 0 with the state of the line when it is not up. */
    void ask(OwnPage page, String id, String method, String path, String body) {
        for (int i = 0; ; i++) {
            String state = connect();
            if (!"up".equals(state)) { page.call("reply", id, 0, state); return; }
            try {
                String[] r = send(method, path, body, key());
                page.call("reply", id, Integer.parseInt(r[0]), r[1]);
                return;
            } catch (IOException e) {
                proven = false;
                if (i > 0 || body != null) { page.call("reply", id, 0, "cut"); return; } // a message is never sent twice
            }
        }
    }

    /** Reads what a running Claude does until it ends: onEvents(run, lines), then onCut(run). One at a time. */
    void follow(OwnPage page, String run, int after) {
        HttpURLConnection c;
        synchronized (following) {
            if (stream != null) stream.disconnect();
            stream = null;
            streamRun = run;
        }
        if (run.isEmpty()) return;
        try {
            if (!"up".equals(connect())) throw new IOException("down");
            c = to("GET", "/events?run=" + run + "&after=" + after, key(), 150_000);
            synchronized (following) {
                if (!run.equals(streamRun)) return;
                stream = c;
            }
            if (c.getResponseCode() != 200) throw new IOException("gone");
            BufferedReader r = new BufferedReader(new InputStreamReader(c.getInputStream(), StandardCharsets.UTF_8));
            StringBuilder batch = new StringBuilder();
            for (String l; (l = r.readLine()) != null; ) {
                if (l.isEmpty()) continue;
                batch.append(l).append('\n');
                if (r.ready() && batch.length() < 100_000) continue;
                page.call("onEvents", run, batch.toString());
                batch.setLength(0);
            }
            throw new IOException("ended");
        } catch (IOException e) {
            synchronized (following) {
                if (!run.equals(streamRun)) return; // replaced by another: not a cut
                stream = null;
                streamRun = "";
            }
            page.call("onCut", run);
        }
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

    void destroy() {
        busy(false);
        synchronized (following) {
            streamRun = "";
            HttpURLConnection c = stream;
            stream = null;
            if (c != null) new Thread(c::disconnect).start(); // not on the main thread
        }
    }
}
