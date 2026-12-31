package com.termux.app.home;

import android.content.ComponentName;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.os.Handler;
import android.os.Looper;
import android.system.ErrnoException;
import android.system.Os;
import android.system.OsConstants;
import android.text.TextUtils;

import com.termux.app.TermuxService;
import com.termux.shared.shell.command.runner.app.AppShell;
import com.termux.shared.termux.TermuxConstants;
import com.termux.shared.termux.shell.command.runner.terminal.TermuxSession;
import com.termux.terminal.TerminalSession;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * The heavier parts of the app: nothing of them runs until it is opened, and what was started for a screen ends after
 * the screen is left. A tool that must go on by itself says so (keep).
 */
final class Parts {

    private static final long LEFT = 10 * 60_000, CLOSED = 60_000;

    /** What a part may do by itself, such as start after a reboot: only once its screen has been opened. */
    private static final Map<String, String> BY_ITSELF = new HashMap<>();
    static {
        BY_ITSELF.put("home.litterbox.", "home.litterbox.BootReceiver");
        BY_ITSELF.put("scouterkit.ssh.", "scouterkit.ssh.BluetoothSwitch");
    }

    private static final class Tool {
        String name, stop;
        boolean keep;
        volatile boolean starting = true;
        volatile AppShell task;
        Runnable end;

        /** The process it began with, or -1; all that it started hangs on that one. */
        int pid() {
            AppShell t = task;
            return t == null || !t.getExecutionCommand().isExecuting() ? -1 : t.getExecutionCommand().mPid;
        }
    }

    private final HomePanel panel;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final Map<String, Tool> started = new HashMap<>();
    private Tool shown;

    Parts(HomePanel panel) {
        this.panel = panel;
    }

    // ---- the app's own screens

    void screen(String name) {
        try {
            for (Map.Entry<String, String> e : BY_ITSELF.entrySet()) {
                if (name.startsWith(e.getKey())) panel.a.getPackageManager().setComponentEnabledSetting(new ComponentName(panel.a, e.getValue()),
                    PackageManager.COMPONENT_ENABLED_STATE_ENABLED, PackageManager.DONT_KILL_APP);
            }
            panel.a.startActivity(new Intent().setClassName(panel.a, name));
        } catch (RuntimeException e) {
            panel.toast("Not in this build: " + name);
        }
    }

    /** Linux gets an icon of its own on the phone when there is one in the app. */
    void linuxIcon() {
        if (Commands.ubuntu()) panel.a.getPackageManager().setComponentEnabledSetting(new ComponentName(panel.a, "com.termux.x11.Linux"),
            PackageManager.COMPONENT_ENABLED_STATE_ENABLED, PackageManager.DONT_KILL_APP);
    }

    // ---- icons

    private static boolean on(JSONObject o, String name) {
        String v = o.optString(name);
        return !v.isEmpty() && !v.equals("0") && !v.equals("false");
    }

    /** Opens what an icon stands for (a tile: see ui-guide.md); returns "" or why it cannot. */
    String open(JSONObject t) {
        String name = t.optString("name"), what = t.optString("what");
        int port = t.optInt("port");
        if (on(t, "u") && !Commands.ubuntu() && !(port > 0 && Commands.open(port)))
            return name + " lives in Ubuntu, which has not been moved into this app yet. It works as soon as it is here.";
        switch (t.optString("kind")) {
            case "screen": panel.main(() -> screen(what)); break;
            case "page": panel.main(() -> panel.send(what, "")); break;
            case "web": panel.main(() -> { left(); panel.web.show(name, what); }); break;
            case "tool": panel.pool.execute(() -> tool(t)); break;
            case "linux":
                if (!Commands.ubuntu()) { panel.pool.execute(this::linuxThere); break; }
                panel.main(() -> screen("com.termux.x11.MainActivity")); quietly(name, what); break;
            case "quiet": quietly(name, what); break;
            case "app":
                Intent i = panel.a.getPackageManager().getLaunchIntentForPackage(what);
                if (i == null) return name + " is not installed.";
                panel.main(() -> panel.a.startActivity(i));
                break;
            default: panel.main(() -> panel.run(what.isEmpty() ? "" : name, what));
        }
        return "";
    }

    /** While Ubuntu is still in Termux its desktop comes from there, as a page: this app's own screen would stay empty. */
    private void linuxThere() {
        panel.toast("Starting Linux…");
        try {
            String url = panel.chat.json("POST", "/linux", new JSONObject()).getString("url");
            panel.main(() -> { left(); panel.web.show("Linux", url); });
        } catch (java.io.IOException | org.json.JSONException e) {
            panel.toast("Linux: " + e.getMessage());
        }
    }

    private void quietly(String name, String command) {
        panel.pool.execute(() -> {
            String[] r = Commands.output(panel.a, command, 600);
            if (!"0".equals(r[0])) panel.toast(name + ": " + (r[1].trim().isEmpty() ? "it ended with " + r[0] : r[1].trim()));
        });
    }

    // ---- web tools

    /** A command as a task of the service, so Android keeps it running when the screen is elsewhere. */
    void task(String command) { task(command, null, 50); }

    private void task(String command, Tool of, int tries) {
        main.post(() -> {
            TermuxService service = panel.a.getTermuxService();
            if (service == null) { // the app is just starting
                if (tries > 0) main.postDelayed(() -> task(command, of, tries - 1), 200);
                return;
            }
            panel.a.startService(new Intent(panel.a, TermuxService.class));
            // what it says goes nowhere: the service would keep all of it in memory for as long as it runs
            AppShell t = service.createTermuxTask(Commands.BASH, new String[]{"-lc", "exec >/dev/null 2>&1; " + (of == null ? "" : "export STAYS=1; ") + command}, null, TermuxConstants.TERMUX_HOME_DIR_PATH);
            if (of != null) of.task = t;
        });
    }

    /** Shows a tool, started first if its port is closed. An address that begins with ! is a command that prints it. */
    void tool(JSONObject o) {
        String name = o.optString("name"), start = o.optString("start");
        int port = o.optInt("port");
        Tool t;
        synchronized (started) {
            t = started.get(name);
            if (t != null && t.end != null) { main.removeCallbacks(t.end); t.end = null; }
        }
        if (on(o, "adb")) {
            String wrong = panel.phone.connect();
            if (!wrong.isEmpty()) panel.toast(wrong);
        }
        if (port > 0 && !Commands.open(port)) {
            if (start.isEmpty()) { panel.toast(name + " is not running"); return; }
            boolean first;
            synchronized (started) {
                t = started.get(name);
                first = t == null || !t.starting; // a second tap waits for the same start
                if (first) {
                    t = new Tool();
                    t.name = name;
                    t.stop = o.optString("stop");
                    t.keep = on(o, "keep");
                    started.put(name, t);
                }
            }
            if (first) {
                panel.toast("Starting " + name + "…");
                task(start, t, 50);
            }
            try {
                for (int i = 0; i < 120 && !Commands.open(port); i++) Thread.sleep(500);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return;
            }
            t.starting = false;
            if (!Commands.open(port)) {
                if (first) { panel.toast(name + " did not start"); stop(t); }
                return;
            }
        }
        String url = o.optString("what");
        if (url.startsWith("!")) {
            String[] r = Commands.output(panel.a, url.substring(1), 30);
            url = r[1].trim();
            if (!"0".equals(r[0]) || url.isEmpty()) { panel.toast(name + ": no address. " + url); return; }
        }
        final String to = url;
        final Tool now = t;
        main.post(() -> {
            if (shown != now) left(); // the one before it
            shown = now;
            panel.web.show(name, to);
        });
    }

    /** The web panel is not looked at any more. */
    void left() { endAfter(LEFT); }

    /** The web panel was closed. */
    void closed() { endAfter(CLOSED); }

    private void endAfter(long wait) {
        Tool t = shown;
        shown = null;
        if (t == null || t.keep) return;
        synchronized (started) {
            if (t.end != null) main.removeCallbacks(t.end);
            t.end = () -> panel.pool.execute(() -> stop(t));
            main.postDelayed(t.end, wait);
        }
    }

    private void stop(Tool t) {
        synchronized (started) { started.remove(t.name); }
        if (!TextUtils.isEmpty(t.stop)) Commands.output(panel.a, t.stop, 60);
        else end(t.pid());
    }

    // ---- what runs now

    private static final class Proc {
        int pid, parent;
        long kb;
        String command = "";
    }

    /** Every process of this app (Android shows an app no others). */
    private static Map<Integer, Proc> processes() {
        Map<Integer, Proc> all = new LinkedHashMap<>();
        String[] names = new File("/proc").list();
        for (String n : names == null ? new String[0] : names) {
            if (!n.matches("\\d+")) continue;
            try {
                Proc p = new Proc();
                p.pid = Integer.parseInt(n);
                int tracer = 0;
                for (String l : new String(Files.readAllBytes(new File("/proc/" + n + "/status").toPath()), StandardCharsets.UTF_8).split("\n")) {
                    String v = l.substring(l.indexOf(':') + 1).trim();
                    if (l.startsWith("PPid:")) p.parent = Integer.parseInt(v);
                    else if (l.startsWith("TracerPid:")) tracer = Integer.parseInt(v);
                    else if (l.startsWith("VmRSS:")) p.kb = Long.parseLong(v.split(" ")[0]);
                }
                if (p.parent <= 1 && tracer > 0) p.parent = tracer; // left alone inside Ubuntu: it belongs to the proot around it
                p.command = new String(Files.readAllBytes(new File("/proc/" + n + "/cmdline").toPath()), StandardCharsets.UTF_8).replace('\0', ' ').trim();
                all.put(p.pid, p);
            } catch (IOException | RuntimeException e) {
                // it ended meanwhile
            }
        }
        return all;
    }

    /** A program is talking to the phone through adb right now (its server alone does not count). */
    boolean usesAdb() {
        for (Proc p : processes().values()) if (p.command.matches("(\\S*/)?adb .*") && !p.command.contains("fork-server")) return true;
        return false;
    }

    /** [{name, mb, stop}]: what runs, by terminal tab, tool or part; stop is what stop() takes, or nothing. */
    JSONArray running() throws JSONException {
        Map<Integer, String[]> roots = new HashMap<>();
        TermuxService service = panel.a.getTermuxService();
        for (int i = 0; service != null && i < service.getTermuxSessionsSize(); i++) {
            TermuxSession t = service.getTermuxSession(i);
            TerminalSession s = t == null ? null : t.getTerminalSession();
            if (s != null && s.isRunning()) roots.put(s.getPid(), new String[]{HomePanel.name(s, i), "pid " + s.getPid()});
        }
        List<Tool> tools;
        synchronized (started) { tools = new ArrayList<>(started.values()); }
        Map<Integer, Proc> all = processes();
        int me = android.os.Process.myPid();
        for (Proc p : all.values()) {
            if (roots.containsKey(p.pid)) continue;
            String own = panel.a.getPackageName();
            if (p.pid == me) roots.put(p.pid, new String[]{"Shell", ""});
            else if (p.command.equals(own + ":vox")) roots.put(p.pid, new String[]{"Vox", ""});
            else if (p.command.equals(own + ":x11") || p.command.startsWith("linux-screen") || p.command.contains("/linux-phone/shell/")) roots.put(p.pid, new String[]{"Linux", "linux"});
            else if (p.command.contains("share/shell/chat.py serve") && p.parent == me) roots.put(p.pid, new String[]{"Claude", "pid " + p.pid});
            else if (p.parent == me || p.parent <= 1) {
                String name = "In the background";
                for (Tool t : tools) if (p.pid == t.pid()) name = t.name;
                roots.put(p.pid, new String[]{name, "pid " + p.pid});
            }
        }
        Map<String, JSONObject> out = new LinkedHashMap<>();
        for (Proc p : all.values()) {
            Proc up = p;
            for (int i = 0; i < 64 && up != null && !roots.containsKey(up.pid); i++) up = all.get(up.parent);
            String[] root = up == null ? new String[]{"In the background", "pid " + p.pid} : roots.get(up.pid);
            JSONObject o = out.get(root[0]);
            if (o == null) out.put(root[0], o = new JSONObject().put("name", root[0]).put("mb", 0).put("stop", root[1]));
            else if (!o.getString("stop").contains(root[1])) o.put("stop", o.getString("stop") + ";" + root[1]);
            o.put("mb", o.getDouble("mb") + p.kb / 1024.0);
        }
        return new JSONArray(out.values());
    }

    void stop(String what) {
        for (String w : what.split(";")) {
            if (w.equals("linux")) Commands.output(panel.a, "linux stop", 30);
            else if (w.matches("pid \\d+")) end(Integer.parseInt(w.substring(4)));
        }
    }

    /** Ends a process and all that it started; what does not listen is ended after two seconds. */
    private void end(int pid) {
        Map<Integer, Proc> all = processes();
        List<Integer> list = new ArrayList<>();
        if (all.containsKey(pid) && pid != android.os.Process.myPid()) list.add(pid);
        for (int i = 0; i < list.size(); i++) for (Proc p : all.values()) if (p.parent == list.get(i) && !list.contains(p.pid)) list.add(p.pid);
        signal(list, OsConstants.SIGTERM);
        main.postDelayed(() -> panel.pool.execute(() -> {
            Map<Integer, Proc> now = processes();
            List<Integer> left = new ArrayList<>();
            for (int p : list) if (now.containsKey(p) && now.get(p).command.equals(all.get(p).command)) left.add(p);
            signal(left, OsConstants.SIGKILL);
        }), 2000);
    }

    private static void signal(List<Integer> pids, int signal) {
        for (int i = pids.size() - 1; i >= 0; i--) {
            try {
                Os.kill(pids.get(i), signal);
            } catch (ErrnoException e) {
                // already gone
            }
        }
    }
}
