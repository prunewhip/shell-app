package com.termux.app.home;

import android.content.Intent;
import android.content.res.Configuration;
import android.content.res.Resources;
import android.graphics.Color;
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
import java.io.IOException;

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
            .put("ubuntu", Commands.ubuntu())
            .put("claude", ChatLink.here())
            .put("start", panel.startWith())
            .put("old", new JSONArray(panel.screens.old()))
            .put("text", panel.a.getResources().getConfiguration().fontScale)
            .put("dark", (Resources.getSystem().getConfiguration().uiMode & Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES) // a web view says light in an app like this one
            .put("home", Commands.HOME.getPath())
            .put("rootfs", Commands.UBUNTU.getPath())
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
        panel.main(() -> panel.look(Color.parseColor(color), light));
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
                else if ("mic".equals(what) && !panel.has(android.Manifest.permission.RECORD_AUDIO))
                    panel.a.requestPermissions(new String[]{android.Manifest.permission.RECORD_AUDIO}, HomePanel.ALLOW);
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

    // ---- the pages' own files, in ~/ui (Screens)

    private static File mine(String name) throws IOException {
        File f = new File(Screens.MINE, name).getCanonicalFile();
        if (!f.getPath().startsWith(Screens.MINE.getCanonicalPath() + "/")) throw new IOException("outside ~/ui: " + name);
        return f;
    }

    /** What the person has there under this name, or "". */
    @JavascriptInterface
    public String read(String name) {
        try {
            String text = Screens.read(mine(name));
            return text == null ? "" : text;
        } catch (IOException e) {
            return "";
        }
    }

    /** What came with the app under this name, or "". */
    @JavascriptInterface
    public String original(String name) {
        String text = panel.screens.original(name);
        return text == null ? "" : text;
    }

    @JavascriptInterface
    public boolean write(String name, String text) {
        try {
            Screens.write(mine(name), text);
            return true;
        } catch (IOException e) {
            panel.toast(String.valueOf(e.getMessage()));
            return false;
        }
    }

    // ---- Claude changes the pages (Changer)

    @JavascriptInterface
    public void change(String title, String wish) {
        panel.pool.execute(() -> panel.changer.change(title + ", " + page.name, wish));
    }

    /** What a chat changed in the pages, when its turn has ended. */
    @JavascriptInterface
    public void takeScreens(String title) {
        panel.pool.execute(() -> panel.changer.take(title, "", false));
    }

    @JavascriptInterface
    public void changes(String id) {
        answer(panel.pool, id, () -> panel.screens.changes().toString());
    }

    @JavascriptInterface
    public void undo(String id, int n) {
        answer(panel.pool, id, () -> { panel.changer.undo(n); return "{}"; });
    }

    /** Every page as it came with the app, or ("old") only those a newer version came for. */
    @JavascriptInterface
    public void asItCame(String id, String which) {
        answer(panel.pool, id, () -> { panel.screens.asItCame("old".equals(which)); panel.reload(); return "{}"; });
    }

    @JavascriptInterface
    public void keepMine(String id) {
        answer(panel.pool, id, () -> { panel.screens.keepMine(); return "{}"; });
    }

    /** Brings what the person changed into the pages of a newer version. */
    @JavascriptInterface
    public void carry() {
        panel.pool.execute(panel.changer::carry);
    }

    /** {rid, answers}: to a question Claude has while it changes the pages. */
    @JavascriptInterface
    public void answer(String json) throws JSONException {
        JSONObject o = new JSONObject(json);
        panel.pool.execute(() -> panel.changer.answer(o));
    }

    // ---- what goes on (Now)

    @JavascriptInterface
    public String now() throws JSONException {
        return panel.going.list();
    }

    @JavascriptInterface
    public void control(String id, String what, double number) {
        panel.pool.execute(() -> panel.going.control(id, what, (int) number));
    }

    /** Sound that goes on when the page is left. */
    @JavascriptInterface
    public void play(String path, String title) {
        panel.going.order("play", "path", Viewer.real(path).getPath(), "title", title);
    }

    /** What Claude does in the chat right now, since when; "" when it is done. */
    @JavascriptInterface
    public void doing(String what, String title, double began) throws JSONException {
        panel.going.claude(what, title, (long) began);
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

    /** What an icon on Home stands for (ui-guide.md: "A tile"); returns "" or why it cannot be opened. */
    @JavascriptInterface
    public String open(String tile) throws JSONException {
        return panel.parts.open(new JSONObject(tile));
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

    // ---- adb to this phone

    /** state · on · allow (all that Shell needs) · keep / unkeep (Android leaves background work alone) */
    @JavascriptInterface
    public void phone(String id, String what) {
        answer(panel.pool, id, () -> {
            switch (what) {
                case "on": {
                    String wrong = panel.phone.connect();
                    if (!wrong.isEmpty()) throw new IOException(wrong);
                    return "{}";
                }
                case "allow": return panel.phone.allowAll();
                case "keep": return panel.phone.keepWork(true);
                case "unkeep": return panel.phone.keepWork(false);
                default: return panel.phone.state();
            }
        });
    }

    @JavascriptInterface
    public void linkPhone() {
        panel.main(panel.phone::pair);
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

    /** Wakes the Claude in Termux, or gets the code to link to it: 200 once it answers. */
    @JavascriptInterface
    public void wakeClaude(String id) {
        panel.pool.execute(() -> panel.chat.wakeThere(page, id));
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

    /** What there is of the natural voice: {possible, ready, fetching, mb}. */
    @JavascriptInterface
    public String natural() {
        return panel.voice.naturally();
    }

    @JavascriptInterface
    public void fetchNatural() {
        panel.main(() -> panel.voice.fetchNatural(page));
    }

    // ---- the car

    /** On: the steering wheel's Next and Back come to the page as onCar("next"), onCar("back"). Off: what played goes on. */
    @JavascriptInterface
    public void car(boolean on) {
        panel.main(() -> {
            if (on) { panel.car.start(page); panel.voice.warm(); } else panel.car.stop();
            page.working(on);
        });
    }

    /** next, back (a press); listen, send, stop, ready or error (what came of it) */
    @JavascriptInterface
    public void chime(String what) {
        panel.main(() -> panel.car.chime(what));
    }

    /** What the car's screen says. */
    @JavascriptInterface
    public void carSays(String what) {
        panel.main(() -> panel.car.says(what));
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
