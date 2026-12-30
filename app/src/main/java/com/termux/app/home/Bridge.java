package com.termux.app.home;

import android.content.Intent;
import android.net.Uri;
import android.os.Environment;
import android.os.PowerManager;
import android.provider.Settings;
import android.text.TextUtils;
import android.webkit.JavascriptInterface;

import com.termux.app.TermuxService;
import com.termux.app.activities.SettingsActivity;
import com.termux.shared.interact.ShareUtils;
import com.termux.shared.termux.shell.command.runner.terminal.TermuxSession;
import com.termux.terminal.TerminalSession;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;

/**
 * window.Android in the app's own pages: everything a page can do outside itself.
 *
 * What takes time has an id as its first argument and answers with reply(id, code, text) in the page: code 200 is good.
 * assets/ui/shell.js wraps that in promises. A new ability is one method here.
 */
final class Bridge {

    private final HomePanel panel;
    private final OwnPage page;

    Bridge(HomePanel panel, OwnPage page) {
        this.panel = panel;
        this.page = page;
    }

    private interface Work { String get() throws IOException, JSONException; }

    /** Does the work in the background and answers the page. */
    private void answer(java.util.concurrent.Executor where, String id, Work work) {
        where.execute(() -> {
            try {
                page.call("reply", id, 200, work.get());
            } catch (IOException | JSONException | RuntimeException e) {
                page.call("reply", id, 500, e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage());
            } catch (OutOfMemoryError e) {
                page.call("reply", id, 500, "This file is too large to show here.");
            }
        });
    }

    // ---- this app

    @JavascriptInterface
    public String state() throws JSONException {
        return new JSONObject()
            .put("ready", new File(Commands.BASH).canExecute())
            .put("ubuntu", new File(Commands.UBUNTU, "etc").isDirectory())
            .put("claude", ChatLink.here())
            .put("start", panel.startWith())
            .put("own", new File(OwnPage.dir(), "shell.js").isFile())
            .put("files", Environment.isExternalStorageManager() || panel.has(android.Manifest.permission.WRITE_EXTERNAL_STORAGE))
            .put("overlay", Settings.canDrawOverlays(panel.a))
            .put("awake", ((PowerManager) panel.a.getSystemService(android.content.Context.POWER_SERVICE)).isIgnoringBatteryOptimizations(panel.a.getPackageName()))
            .put("mic", panel.has(android.Manifest.permission.RECORD_AUDIO))
            .put("free", Commands.HOME.getUsableSpace()).toString();
    }

    /** Shows another of the app's pages; the message is what its take() returns. */
    @JavascriptInterface
    public void show(String name, String message) {
        panel.main(() -> panel.send(name, message));
    }

    /** What another page or the terminal left for this one, once. */
    @JavascriptInterface
    public String take() {
        return panel.take(page.name);
    }

    /** The page the app opens with, or "cli" for Claude in a terminal. */
    @JavascriptInterface
    public void startWith(String name) {
        write("start", name);
    }

    @JavascriptInterface
    public void look(String color, boolean light) {
        panel.main(() -> panel.bars(color, light));
    }

    @JavascriptInterface
    public void awake(boolean on) {
        panel.main(() -> panel.layer.setKeepScreenOn(on));
    }

    /** Full screen turns with the video: wide or tall. */
    @JavascriptInterface
    public void wide(boolean on) {
        panel.main(() -> panel.wide(on));
    }

    @JavascriptInterface
    public void copy(String text) {
        panel.main(() -> ShareUtils.copyTextToClipboard(panel.a, text));
    }

    @JavascriptInterface
    public void share(String title, String text) {
        panel.main(() -> ShareUtils.shareText(panel.a, title, text));
    }

    /** A notification, unless the person is looking at this page. */
    @JavascriptInterface
    public void notify(String title, String text) {
        panel.main(() -> panel.tellPerson(title, text, page.name));
    }

    @JavascriptInterface
    public void allow(String what) {
        panel.main(() -> {
            Uri me = Uri.parse("package:" + panel.a.getPackageName());
            try {
                if ("files".equals(what)) panel.a.requestStoragePermission(false);
                else if ("overlay".equals(what)) panel.a.startActivity(new Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, me));
                else if ("awake".equals(what)) panel.a.startActivity(new Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, me));
                else panel.a.startActivity(new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, me));
            } catch (RuntimeException e) {
                panel.toast(String.valueOf(e.getMessage()));
            }
        });
    }

    @JavascriptInterface
    public void settings() {
        panel.main(() -> panel.a.startActivity(new Intent(panel.a, SettingsActivity.class)));
    }

    // ---- the page's own files, in ~/ui

    private static File mine(String name) throws IOException {
        File dir = OwnPage.dir(), f = new File(dir, name).getCanonicalFile();
        if (!f.getPath().startsWith(dir.getCanonicalPath() + "/")) throw new IOException("outside ~/ui: " + name);
        return f;
    }

    @JavascriptInterface
    public String read(String name) {
        try {
            return new String(Files.readAllBytes(mine(name).toPath()), StandardCharsets.UTF_8);
        } catch (IOException e) {
            return "";
        }
    }

    @JavascriptInterface
    public boolean write(String name, String text) {
        try {
            File f = mine(name), part = new File(f.getPath() + ".part");
            //noinspection ResultOfMethodCallIgnored
            f.getParentFile().mkdirs();
            try (FileOutputStream out = new FileOutputStream(part)) {
                out.write(text.getBytes(StandardCharsets.UTF_8));
            }
            return part.renameTo(f);
        } catch (IOException e) {
            panel.toast(String.valueOf(e.getMessage()));
            return false;
        }
    }

    /** true: copies the app's pages to ~/ui, to be changed there. false: moves them to ~/ui/old, so the app's own come back. */
    @JavascriptInterface
    public void own(String id, boolean yes) {
        answer(panel.pool, id, () -> {
            String[] all = panel.a.getAssets().list("ui");
            for (String name : all == null ? new String[0] : all) {
                File f = mine(name);
                if (!yes) {
                    File old = mine("old/" + name);
                    //noinspection ResultOfMethodCallIgnored
                    old.getParentFile().mkdirs();
                    if (f.exists() && !f.renameTo(old)) throw new IOException("Could not move " + name);
                } else if (!f.exists()) {
                    //noinspection ResultOfMethodCallIgnored
                    f.getParentFile().mkdirs();
                    try (InputStream in = panel.a.getAssets().open("ui/" + name)) {
                        Files.copy(in, f.toPath());
                    }
                }
            }
            return OwnPage.dir().getPath();
        });
    }

    /** Loads the app's pages again, after ~/ui changed. */
    @JavascriptInterface
    public void reload() {
        panel.main(panel::reload);
    }

    // ---- terminals and commands

    @JavascriptInterface
    public String sessions() throws JSONException {
        JSONArray all = new JSONArray();
        TermuxService service = panel.a.getTermuxService();
        for (int i = 0; service != null && i < service.getTermuxSessionsSize(); i++) {
            TermuxSession t = service.getTermuxSession(i);
            if (t == null) continue;
            TerminalSession s = t.getTerminalSession();
            all.put(new JSONObject().put("name", HomePanel.name(s, i)).put("running", s.isRunning()));
        }
        return all.toString();
    }

    /** A command in its own tab; the tab with that name comes back if it is still running. */
    @JavascriptInterface
    public void run(String name, String command) {
        panel.main(() -> panel.run(name, command));
    }

    @JavascriptInterface
    public void terminal(int session) {
        panel.main(() -> {
            if (session >= 0) panel.a.getTermuxTerminalSessionClient().switchToSession(session);
            panel.showTerminal();
        });
    }

    /** A command in the background: code 200 when it ended well, else its own code (under 0: not started). */
    @JavascriptInterface
    public void exec(String id, String command) {
        panel.pool.execute(() -> {
            String[] r = Commands.output(panel.a, command, 600);
            page.call("reply", id, "0".equals(r[0]) ? 200 : Integer.parseInt(r[0]), r[1]);
        });
    }

    // ---- parts, tools, other apps

    /** One of this app's own screens, such as scouterkit.ssh.PodcastActivity. */
    @JavascriptInterface
    public void screen(String name) {
        panel.main(() -> panel.parts.screen(name));
    }

    /** Another installed app. */
    @JavascriptInterface
    public void app(String name) {
        panel.main(() -> {
            Intent i = panel.a.getPackageManager().getLaunchIntentForPackage(name);
            if (i == null) panel.toast("Not installed: " + name); else panel.a.startActivity(i);
        });
    }

    /** {name, port, start, stop, keep, what}: see Parts.tool. */
    @JavascriptInterface
    public void tool(String json) throws JSONException {
        JSONObject o = new JSONObject(json);
        panel.pool.execute(() -> panel.parts.tool(o));
    }

    @JavascriptInterface
    public boolean listening(int port) {
        return Commands.open(port);
    }

    @JavascriptInterface
    public void web(String name, String url) {
        panel.main(() -> panel.web.show(name, url));
    }

    @JavascriptInterface
    public void outside(String url) {
        panel.main(() -> panel.outside(url));
    }

    @JavascriptInterface
    public void running(String id) {
        answer(panel.pool, id, () -> panel.parts.running().toString());
    }

    @JavascriptInterface
    public void stop(String id, String what) {
        answer(panel.pool, id, () -> { panel.parts.stop(what); return "{}"; });
    }

    // ---- Claude

    @JavascriptInterface
    public void chat(String id, String method, String path, String body) {
        panel.pool.execute(() -> panel.chat.ask(page, id, method, path, TextUtils.isEmpty(body) ? null : body));
    }

    @JavascriptInterface
    public void follow(String run, int after) {
        panel.pool.execute(() -> panel.chat.follow(page, run, after));
    }

    @JavascriptInterface
    public void pair(String id, String code) {
        panel.pool.execute(() -> panel.chat.pair(page, id, code));
    }

    @JavascriptInterface
    public void busy(boolean on) {
        panel.chat.busy(on);
    }

    // ---- voice

    @JavascriptInterface
    public void listen(boolean online) {
        panel.main(() -> panel.voice.listen(page, online));
    }

    /** What was said until now is enough. */
    @JavascriptInterface
    public void enough() {
        panel.main(panel.voice::enough);
    }

    @JavascriptInterface
    public void deaf() {
        panel.main(panel.voice::deaf);
    }

    @JavascriptInterface
    public void fetchPack() {
        panel.main(panel.voice::fetchPack);
    }

    @JavascriptInterface
    public void speak(String id, String text) {
        panel.main(() -> panel.voice.speak(page, id, text));
    }

    @JavascriptInterface
    public void hush() {
        panel.main(panel.voice::hush);
    }

    @JavascriptInterface
    public void voices(String id) {
        panel.main(() -> panel.voice.voices(page, id));
    }

    @JavascriptInterface
    public void useVoice(String name, float speed) {
        panel.main(() -> panel.voice.use(name, speed));
    }

    // ---- files

    @JavascriptInterface
    public void about(String id, String path) {
        answer(panel.pool, id, () -> panel.viewer.about(path));
    }

    @JavascriptInterface
    public void list(String id, String path) {
        answer(panel.pool, id, () -> panel.viewer.list(path));
    }

    @JavascriptInterface
    public void recent(String id, String endings, String words, int limit) {
        answer(panel.pool, id, () -> panel.viewer.recent(new JSONArray(endings), words, limit));
    }

    @JavascriptInterface
    public void picture(String id, String path, int size) {
        answer(panel.viewer.artists, id, () -> panel.viewer.picture(path, size));
    }

    @JavascriptInterface
    public void pdf(String id, String path, int number, int width) {
        answer(panel.pool, id, () -> panel.viewer.pdf(path, number, width));
    }

    @JavascriptInterface
    public void text(String id, String path) {
        answer(panel.pool, id, () -> panel.viewer.text(path));
    }

    @JavascriptInterface
    public void save(String id, String path, String text) {
        answer(panel.pool, id, () -> panel.viewer.save(path, text));
    }

    @JavascriptInterface
    public void openWith(String path, boolean send) {
        panel.pool.execute(() -> panel.viewer.other(path, send));
    }
}
