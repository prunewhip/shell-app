package com.termux.app.home;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.IOException;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;

/**
 * "Make the text bigger": Claude changes the app's own pages (Screens) and nothing else, the result is tried out of
 * sight, and only when it starts does the person see it, with Undo beside it.
 */
final class Changer implements ChatLink.Events {

    private static final long TALK = 30 * 60_000; // for this long a new wish belongs to the same conversation

    private final HomePanel panel;
    private JSONObject now;
    private ChatLink.Follow line;
    private String chat = "", run = "", said = "", wish = "", broke = "";
    private boolean onNew; // the person's changes are being brought into a newer version
    private long last;

    Changer(HomePanel panel) {
        this.panel = panel;
    }

    /** What the pages show of it (see Now), or null. */
    synchronized JSONObject now() {
        return now;
    }

    private void tell(JSONObject o) {
        synchronized (this) { now = o; }
        panel.going.changed();
    }

    private static JSONObject item(String title, String sub, boolean on) {
        try {
            return new JSONObject().put("id", "change").put("kind", "change").put("title", title).put("sub", sub).put("on", on);
        } catch (JSONException e) {
            throw new IllegalStateException(e);
        }
    }

    private void works(String how) {
        tell(item("Changing the app", how, true));
    }

    private void failed(String why) {
        tell(item("That did not work", why == null || why.isEmpty() ? "No reason was given." : why, false));
    }

    private synchronized boolean working() {
        return now != null && now.optBoolean("on");
    }

    // ---- orders

    /** @param page the page the person was looking at, such as "Home, index.html" */
    void change(String page, String text) {
        boolean more = working();
        synchronized (this) { wish = text; onNew = false; }
        send("[Screen: " + page + "]\n" + text, more ? 0 : 1);
    }

    /** Brings the person's changes into the pages of a newer version of the app. */
    void carry() {
        if (working()) return;
        String names = String.join(", ", panel.screens.old());
        synchronized (this) { wish = "Your changes in the new version"; onNew = true; }
        send("The app was updated. The person had changed: " + names + ". Beside each of these are its -new version (what comes with the app now) and its -was "
            + "version (what the person's was made from). Bring what the person changed into the new version: the result goes into the file without -new or "
            + "-was, and has everything the new version has.", 2);
    }

    /** The last change did not start: Claude hears why, and goes on from there. */
    void again() {
        String why;
        synchronized (this) {
            why = "The app tried your change (" + wish + ") and it did not start, so the person still sees the version from before. The error: " + broke;
            last = System.currentTimeMillis(); // the same conversation, however long ago it was
        }
        send(why + "\nFind the reason and repair it.", 0);
    }

    void stop() {
        String r;
        synchronized (this) { r = run; }
        works("Stopping");
        try {
            panel.chat.json("POST", "/stop", new JSONObject().put("run", r));
        } catch (IOException | JSONException e) {
            failed(e.getMessage());
        }
    }

    void ok() {
        if (!working()) tell(null);
    }

    /** The person's answer to a question Claude had: {rid, answers} */
    void answer(JSONObject a) {
        works("Going on");
        try {
            synchronized (this) { a.put("run", run).put("allow", true); }
            panel.chat.json("POST", "/answer", a);
        } catch (IOException | JSONException e) {
            failed(e.getMessage());
        }
    }

    /** @param give the pages: 0 Claude has them, 1 as they are now, 2 with the newer versions beside them */
    private void send(String text, int give) {
        works("Asking Claude");
        try {
            if (give > 0) panel.chat.give(give == 2 ? panel.screens.withNew() : panel.screens.all(), true);
            JSONObject b = new JSONObject().put("text", text).put("design", true).put("model", "sonnet");
            boolean same;
            synchronized (this) {
                same = !chat.isEmpty() && System.currentTimeMillis() - last < TALK;
                if (same) b.put("chat", chat);
            }
            JSONObject r;
            try {
                r = panel.chat.json("POST", "/send", b);
            } catch (ChatLink.Refused e) {
                if (!same) throw e;
                b.remove("chat"); // that conversation is gone: a new one
                r = panel.chat.json("POST", "/send", b);
            }
            synchronized (this) {
                chat = r.getString("chat");
                last = System.currentTimeMillis();
                if (line != null && r.getString("run").equals(run)) return; // it takes this in after what it does now
                if (line != null) line.close();
                run = r.getString("run");
                said = "";
                line = panel.chat.follow(run, r.optInt("after"), this);
            }
        } catch (IOException | JSONException e) {
            failed(e.getMessage());
        }
    }

    // ---- what Claude does

    @Override
    public void lines(String lines) {
        for (String l : lines.split("\n")) {
            try {
                hear(new JSONObject(l));
            } catch (JSONException e) {
                android.util.Log.w("Shell", "change: " + e);
            }
        }
    }

    private void hear(JSONObject e) throws JSONException {
        switch (e.optString("t")) {
            case "step":
                if (!"AskUserQuestion".equals(e.optString("name"))) works(e.optString("about"));
                break;
            case "block":
                if ("text".equals(e.optString("kind"))) said = "";
                break;
            case "text":
                said += e.optString("d");
                break;
            case "ask":
                if (!e.isNull("questions")) tell(item("Changing the app", "", true).put("ask", new JSONObject().put("rid", e.getString("rid")).put("questions", e.getJSONArray("questions"))));
                break;
            case "end":
                last = System.currentTimeMillis();
                String title;
                synchronized (this) { title = wish; }
                if (e.optBoolean("stopped")) tell(null);
                else if (!e.optBoolean("ok")) failed(e.optString("error"));
                else panel.pool.execute(() -> take(title, plain(said), true));
                break;
            default:
        }
    }

    @Override
    public void cut() {
        synchronized (this) {
            line = null;
            run = "";
        }
        if (working()) failed("The line to Claude broke.");
    }

    /** The first words of what Claude said, without its marks. */
    private static String plain(String s) {
        s = s.replaceAll("```[\\s\\S]*?```", " ").replaceAll("[*_`#>]", "").replaceAll("\\s+", " ").trim();
        return s.length() > 180 ? s.substring(0, 177).replaceAll("\\s\\S*$", "") + "…" : s;
    }

    // ---- the result

    /** Takes over what Claude changed. */
    void take(String title, String words, boolean say) {
        try {
            Map<String, String> news = panel.screens.news(panel.chat.json("GET", "/screens", null));
            if (news.isEmpty()) {
                if (say) tell(item("Nothing was changed", words, false));
                return;
            }
            works("Trying it out");
            String bad = wrongIn(news);
            boolean merged;
            synchronized (this) { merged = onNew && say; }
            int n = 0;
            if (bad == null) {
                n = panel.screens.apply(news, title, merged);
                bad = panel.tryPages(startsWith(news.keySet()));
                if (bad != null) panel.screens.undo(n);
            }
            if (bad != null) {
                synchronized (this) { broke = bad; }
                tell(item("That did not start, so nothing changed", bad, false).put("act", "Fix it"));
                return;
            }
            panel.chat.give(panel.screens.all(), false);
            panel.reload();
            tell(item(title, words, false).put("undo", n));
        } catch (IOException | JSONException e) {
            failed(e.getMessage());
        }
    }

    void undo(int n) throws IOException, JSONException {
        panel.screens.undo(n);
        if (!working()) tell(null);
        panel.reload();
    }

    private static String wrongIn(Map<String, String> files) {
        for (Map.Entry<String, String> e : files.entrySet()) {
            try {
                if (e.getKey().equals("tiles.json")) new JSONArray(e.getValue());
                else if (e.getKey().equals("look.json")) new JSONObject(e.getValue());
            } catch (JSONException x) {
                return e.getKey() + ": " + x.getMessage();
            }
        }
        return null;
    }

    /** The pages that could have stopped working: the changed ones, all when code they share is another. */
    private static Set<String> startsWith(Set<String> files) {
        Set<String> all = new TreeSet<>();
        for (String f : files) {
            if (f.endsWith(".html")) all.add(f);
            else if (f.endsWith(".js") || f.equals("tiles.json")) all.add(HomePanel.HOME);
            if (f.endsWith(".js")) { all.add(HomePanel.CLAUDE); all.add(HomePanel.FILES); }
        }
        return all;
    }
}
