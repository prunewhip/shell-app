package com.termux.app.home;

import android.app.ActivityManager;
import android.content.BroadcastReceiver;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;

import androidx.core.content.ContextCompat;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/**
 * What goes on right now, for every page: sound that plays, a podcast being made, Claude at work, a change of the app;
 * each with its pause, play and stop. Podcasts and sound live in Vox's NowService, which says how they go after each
 * change; nothing is asked again and again.
 */
final class Now {

    private static final String SERVICE = "scouterkit.ssh.NowService", SAYS = "home.shell.NOW";

    private final HomePanel panel;
    private JSONObject vox = new JSONObject();
    private JSONObject claude;
    private String seen = ""; // a note the person has read
    private final BroadcastReceiver says = new BroadcastReceiver() {
        @Override
        public void onReceive(Context c, Intent i) {
            try {
                JSONObject o = new JSONObject(String.valueOf(i.getStringExtra("now")));
                synchronized (Now.this) {
                    vox = o;
                    if (o.optString("wrong").isEmpty()) seen = "";
                    Now.this.notifyAll();
                }
                changed();
            } catch (JSONException e) {
                android.util.Log.w("Shell", "now: " + e);
            }
        }
    };

    Now(HomePanel panel) {
        this.panel = panel;
        ContextCompat.registerReceiver(panel.a, says, new IntentFilter(SAYS), ContextCompat.RECEIVER_NOT_EXPORTED);
        if (runs()) order("");
    }

    void destroy() {
        panel.a.unregisterReceiver(says);
    }

    @SuppressWarnings("deprecation") // for an app's own services it still works
    private boolean runs() {
        for (ActivityManager.RunningServiceInfo s : ((ActivityManager) panel.a.getSystemService(Context.ACTIVITY_SERVICE)).getRunningServices(60))
            if (s.service.equals(new ComponentName(panel.a, SERVICE))) return true;
        return false;
    }

    /** Every page hears it; the one on the screen draws. */
    void changed() {
        panel.tell("now");
    }

    // ---- orders to NowService

    /** @param with name and value, name and value… (text or a whole number or true/false) */
    void order(String what, Object... with) {
        Intent i = new Intent().setClassName(panel.a, SERVICE).putExtra("do", what);
        for (int n = 0; n + 1 < with.length; n += 2) {
            String name = (String) with[n];
            Object v = with[n + 1];
            if (v instanceof Integer) i.putExtra(name, (int) v);
            else if (v instanceof Boolean) i.putExtra(name, (boolean) v);
            else i.putExtra(name, String.valueOf(v));
        }
        try {
            if (panel.a.startForegroundService(i) == null) panel.toast("Podcasts are not in this build.");
        } catch (RuntimeException e) {
            panel.toast(String.valueOf(e.getMessage()));
        }
    }

    /** What the service says once it has done the order with this number, or null. */
    JSONObject heard(String order, long wait) {
        long until = System.currentTimeMillis() + wait;
        synchronized (this) {
            try {
                while (!order.equals(vox.optString("order"))) {
                    long left = until - System.currentTimeMillis();
                    if (left <= 0) return null;
                    wait(left);
                }
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return null;
            }
            return vox;
        }
    }

    synchronized JSONObject vox() {
        return vox;
    }

    /** Claude at work in the chat on the Claude page; "" when it is done. */
    void claude(String doing, String title, long began) throws JSONException {
        synchronized (this) {
            claude = doing.isEmpty() ? null : new JSONObject().put("id", "claude").put("kind", "claude").put("title", title).put("sub", doing).put("on", true).put("at", began);
        }
        changed();
    }

    // ---- for the pages

    private static void add(JSONArray all, JSONObject from, String kind) throws JSONException {
        JSONObject o = from.optJSONObject(kind);
        if (o != null) all.put(o.put("id", kind).put("kind", kind));
    }

    /** [{id, kind, title, sub, on, …}], what matters most first; shell.js (now) draws them. */
    String list() throws JSONException {
        JSONArray all = new JSONArray();
        JSONObject change = panel.changer.now();
        if (change != null) all.put(change);
        synchronized (this) {
            String wrong = vox.optString("wrong");
            if (!wrong.isEmpty() && !wrong.equals(seen) && vox.optJSONObject("fetch") == null) {
                boolean voices = wrong.equals("voices");
                JSONObject n = new JSONObject().put("id", "note").put("kind", "note").put("title", voices ? "Podcasts need their voices" : "That did not work")
                    .put("sub", voices ? "360 MB, downloaded only once" : wrong);
                all.put(voices ? n.put("act", "Get them") : n);
            }
            add(all, vox, "play");
            add(all, vox, "make");
            add(all, vox, "fetch");
            if (claude != null) all.put(claude);
        }
        return all.toString();
    }

    /** pause · play · stop · by and seek (n in ms) · ok (read) · act (the button of a note) */
    void control(String id, String what, int n) {
        switch (id) {
            case "play":
                order(what, "ms", n);
                break;
            case "make":
                order(what.equals("play") ? "make-on" : "make-" + what);
                break;
            case "note":
                if (what.equals("act")) order("voices");
                synchronized (this) { seen = vox.optString("wrong"); }
                changed();
                break;
            case "claude":
                panel.chat.stop();
                break;
            case "change":
                if (what.equals("stop")) panel.changer.stop();
                else if (what.equals("act")) panel.changer.again();
                else panel.changer.ok();
                break;
            default:
        }
    }
}
