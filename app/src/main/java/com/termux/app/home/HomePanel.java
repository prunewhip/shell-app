package com.termux.app.home;

import android.annotation.SuppressLint;
import android.content.Context;
import android.content.Intent;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Environment;
import android.os.PowerManager;
import android.provider.Settings;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.inputmethod.InputMethodManager;
import android.webkit.JavascriptInterface;
import android.webkit.PermissionRequest;
import android.webkit.ValueCallback;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceRequest;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import com.termux.R;
import com.termux.app.TermuxActivity;
import com.termux.app.TermuxService;
import com.termux.app.activities.SettingsActivity;
import com.termux.shared.termux.TermuxConstants;
import com.termux.shared.termux.shell.command.environment.TermuxShellEnvironment;
import com.termux.shared.termux.shell.command.runner.terminal.TermuxSession;
import com.termux.terminal.TerminalSession;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

/**
 * The app's own screens over the terminal: the home page, panels for web tools, and the tab strip.
 *
 * The home page is plain HTML: assets/ui/index.html, or ~/ui/index.html when that exists, so it can be changed
 * without building the app. Only those pages get the "Android" object that runs commands: they cannot load anything
 * from the network, and every other address opens in a separate view that does not have it.
 */
public final class HomePanel {

    private static final String BUILT_IN = "file:///android_asset/ui/";
    private static final String BASH = TermuxConstants.TERMUX_BIN_PREFIX_DIR_PATH + "/bash";
    public static final int PICK_FILE = 7301;

    private final TermuxActivity a;
    private final File uiDir = new File(TermuxConstants.TERMUX_HOME_DIR, "ui");
    private final ExecutorService pool = Executors.newCachedThreadPool();
    private final FrameLayout layer;
    private final LinearLayout webBox;
    private final TextView webTitle;
    private final LinearLayout tabs;
    private final float dp;
    private WebView home, web;
    private String webAsked = "";
    private View fullScreen;
    private WebChromeClient.CustomViewCallback fullScreenDone;
    private ValueCallback<Uri[]> filePicked;

    public HomePanel(TermuxActivity activity) {
        a = activity;
        dp = a.getResources().getDisplayMetrics().density;
        tabs = a.findViewById(R.id.shell_tabs);

        layer = new FrameLayout(a);
        layer.setBackgroundColor(Color.BLACK);
        layer.setClickable(true);
        ((ViewGroup) a.findViewById(R.id.activity_termux_root_relative_layout)).addView(layer,
            new ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        home = new WebView(a);
        setUpHome();
        layer.addView(home, new FrameLayout.LayoutParams(-1, -1));

        webBox = new LinearLayout(a);
        webBox.setOrientation(LinearLayout.VERTICAL);
        webBox.setBackgroundColor(Color.BLACK);
        webBox.setVisibility(View.GONE);
        LinearLayout bar = new LinearLayout(a);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        bar.setBackgroundColor(0xFF1C1C1E);
        bar.addView(button("‹", "Home", v -> showHome()));
        webTitle = new TextView(a);
        webTitle.setTextColor(Color.WHITE);
        webTitle.setTextSize(15);
        webTitle.setSingleLine(true);
        webTitle.setEllipsize(TextUtils.TruncateAt.END);
        bar.addView(webTitle, new LinearLayout.LayoutParams(0, -2, 1));
        bar.addView(button("⟳", "Reload", v -> { if (web != null) web.reload(); }));
        bar.addView(button("↗", "Open in browser", v -> outside(web == null ? null : web.getUrl())));
        bar.addView(button("✕", "Close", v -> closeWeb()));
        webBox.addView(bar, new LinearLayout.LayoutParams(-1, (int) (44 * dp)));
        layer.addView(webBox, new FrameLayout.LayoutParams(-1, -1));
        refresh();
    }

    // ---- what is on screen

    public void showHome() {
        leaveFullScreen();
        webBox.setVisibility(View.GONE);
        home.setVisibility(View.VISIBLE);
        layer.setVisibility(View.VISIBLE);
        ((InputMethodManager) a.getSystemService(Context.INPUT_METHOD_SERVICE)).hideSoftInputFromWindow(layer.getWindowToken(), 0);
        home.requestFocus();
        tell("shown");
    }

    public void showTerminal() {
        TermuxService service = a.getTermuxService();
        if (service == null) return;
        if (service.isTermuxSessionsEmpty()) newSession(null, null);
        layer.setVisibility(View.GONE);
        a.getTerminalView().requestFocus();
        refresh();
    }

    /** The programs are unpacked and the first session is up. */
    public void ready() {
        tell("ready");
    }

    /** The back key: true when it was used here. */
    public boolean back() {
        if (fullScreen != null) { leaveFullScreen(); return true; }
        if (layer.getVisibility() != View.VISIBLE) { showHome(); return true; }
        if (webBox.getVisibility() == View.VISIBLE) {
            if (web != null && web.canGoBack()) web.goBack(); else showHome();
            return true;
        }
        home.evaluateJavascript("window.goBack&&window.goBack()===true", used -> {
            if (!"true".equals(used)) a.moveTaskToBack(true);
        });
        return true;
    }

    public void destroy() {
        pool.shutdownNow();
        if (home != null) home.destroy();
        if (web != null) web.destroy();
        home = web = null;
    }

    // ---- the tab strip over the terminal

    public void refresh() {
        tabs.removeAllViews();
        tabs.addView(tab("⌂", false, v -> showHome(), null));
        TermuxService service = a.getTermuxService();
        TerminalSession now = a.getCurrentSession();
        View current = null;
        for (int i = 0; service != null && i < service.getTermuxSessionsSize(); i++) {
            TerminalSession s = service.getTermuxSession(i).getTerminalSession();
            View t = tab(name(s, i), s == now, v -> a.getTermuxTerminalSessionClient().setCurrentSession(s),
                v -> { a.getTermuxTerminalSessionClient().renameSession(s); return true; });
            if (s == now) current = t;
            tabs.addView(t);
        }
        tabs.addView(tab("+", false, v -> newSession(null, null), null));
        if (current != null) {
            final View c = current;
            HorizontalScrollView strip = (HorizontalScrollView) tabs.getParent();
            strip.post(() -> strip.smoothScrollTo(Math.max(0, c.getLeft() - (int) (60 * dp)), 0));
        }
        tell("sessions");
    }

    private static String name(TerminalSession s, int i) {
        if (!TextUtils.isEmpty(s.mSessionName)) return s.mSessionName;
        return TextUtils.isEmpty(s.getTitle()) ? "Terminal " + (i + 1) : s.getTitle();
    }

    private View tab(String text, boolean on, View.OnClickListener tap, View.OnLongClickListener hold) {
        TextView t = new TextView(a);
        t.setText(text);
        t.setTextSize(14);
        t.setMaxWidth((int) (170 * dp));
        t.setSingleLine(true);
        t.setEllipsize(TextUtils.TruncateAt.END);
        t.setGravity(Gravity.CENTER);
        t.setTextColor(on ? Color.WHITE : 0xFF9A9AA0);
        t.setPadding((int) (14 * dp), 0, (int) (14 * dp), 0);
        GradientDrawable g = new GradientDrawable();
        g.setCornerRadius(10 * dp);
        g.setColor(on ? 0xFF2C2C2E : Color.TRANSPARENT);
        t.setBackground(g);
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(-2, (int) (34 * dp));
        p.setMargins((int) (2 * dp), (int) (3 * dp), (int) (2 * dp), (int) (3 * dp));
        t.setLayoutParams(p);
        t.setMinWidth((int) (44 * dp));
        t.setOnClickListener(tap);
        if (hold != null) t.setOnLongClickListener(hold);
        return t;
    }

    private TextView button(String text, String says, View.OnClickListener tap) {
        TextView t = new TextView(a);
        t.setText(text);
        t.setTextSize(20);
        t.setTextColor(0xFF0A84FF);
        t.setGravity(Gravity.CENTER);
        t.setContentDescription(says);
        t.setLayoutParams(new LinearLayout.LayoutParams((int) (46 * dp), -1));
        t.setOnClickListener(tap);
        return t;
    }

    // ---- terminal sessions

    private void newSession(String name, String command) {
        TermuxService service = a.getTermuxService();
        if (service == null) return;
        // With no session left the service has stopped itself: without this it would end with the screen.
        a.startService(new Intent(a, TermuxService.class));
        if (TextUtils.isEmpty(command)) {
            a.getTermuxTerminalSessionClient().addNewSession(false, name);
        } else {
            TermuxSession s = service.createTermuxSession(BASH, new String[]{"-lc", command}, null,
                TermuxConstants.TERMUX_HOME_DIR_PATH, false, name);
            if (s != null) a.getTermuxTerminalSessionClient().setCurrentSession(s.getTerminalSession());
        }
        refresh();
    }

    private void run(String name, String command) {
        TermuxService service = a.getTermuxService();
        if (service == null) return;
        for (int i = 0; !TextUtils.isEmpty(name) && i < service.getTermuxSessionsSize(); i++) {
            TerminalSession s = service.getTermuxSession(i).getTerminalSession();
            if (name.equals(s.mSessionName) && s.isRunning()) {
                a.getTermuxTerminalSessionClient().setCurrentSession(s);
                showTerminal();
                return;
            }
        }
        newSession(name, command);
        showTerminal();
    }

    // ---- web tools (no "Android" object in there)

    @SuppressLint("SetJavaScriptEnabled")
    private WebView makeWeb() {
        WebView w = new WebView(a);
        WebSettings s = w.getSettings();
        s.setJavaScriptEnabled(true);
        s.setDomStorageEnabled(true);
        s.setMediaPlaybackRequiresUserGesture(false);
        s.setAllowFileAccess(false);
        s.setAllowContentAccess(false);
        s.setUseWideViewPort(true);
        s.setLoadWithOverviewMode(true);
        s.setBuiltInZoomControls(true);
        s.setDisplayZoomControls(false);
        w.setBackgroundColor(Color.BLACK);
        w.setWebViewClient(new WebViewClient() {
            @Override
            public boolean shouldOverrideUrlLoading(WebView v, WebResourceRequest r) {
                String safe = safe(r.getUrl());
                if (safe != null) {
                    if (r.isForMainFrame()) v.loadUrl(safe);
                    return true;
                }
                if (isWeb(r.getUrl())) return false;
                if (r.hasGesture()) outside(r.getUrl().toString());
                return true;
            }
        });
        w.setWebChromeClient(new WebChromeClient() {
            @Override
            public void onPermissionRequest(PermissionRequest r) {
                // The microphone and camera, for this phone's own tools only.
                boolean own = "127.0.0.1".equals(r.getOrigin().getHost()) || "localhost".equals(r.getOrigin().getHost());
                a.runOnUiThread(() -> { if (own) r.grant(r.getResources()); else r.deny(); });
            }

            @Override
            public void onShowCustomView(View v, CustomViewCallback done) {
                leaveFullScreen();
                fullScreen = v;
                fullScreenDone = done;
                layer.addView(v, new FrameLayout.LayoutParams(-1, -1));
            }

            @Override
            public void onHideCustomView() {
                leaveFullScreen();
            }

            @Override
            public boolean onShowFileChooser(WebView v, ValueCallback<Uri[]> picked, FileChooserParams p) {
                if (filePicked != null) filePicked.onReceiveValue(null);
                filePicked = picked;
                try {
                    a.startActivityForResult(p.createIntent(), PICK_FILE);
                } catch (RuntimeException e) {
                    filePicked = null;
                    return false;
                }
                return true;
            }
        });
        w.setDownloadListener((url, agent, disposition, type, size) -> outside(url));
        return w;
    }

    public void onFilePicked(int result, Intent data) {
        if (filePicked != null) filePicked.onReceiveValue(WebChromeClient.FileChooserParams.parseResult(result, data));
        filePicked = null;
    }

    private void leaveFullScreen() {
        if (fullScreen == null) return;
        layer.removeView(fullScreen);
        fullScreen = null;
        if (fullScreenDone != null) fullScreenDone.onCustomViewHidden();
        fullScreenDone = null;
    }

    private static boolean isWeb(Uri u) {
        return "http".equals(u.getScheme()) || "https".equals(u.getScheme());
    }

    /** The https address for an http one that would leave this phone and its own network; null when it is fine. */
    private static String safe(Uri u) {
        if (!"http".equals(u.getScheme())) return null;
        String h = u.getHost() == null ? "" : u.getHost();
        boolean near = !h.contains(".") || h.endsWith(".local") || h.matches("(127|10)(\\.\\d+){3}|192\\.168(\\.\\d+){2}"
            + "|172\\.(1[6-9]|2\\d|3[01])(\\.\\d+){2}|100\\.(6[4-9]|[7-9]\\d|1[01]\\d|12[0-7])(\\.\\d+){2}");
        return near ? null : u.buildUpon().scheme("https").build().toString();
    }

    private void showWeb(String title, String address) {
        if (!isWeb(Uri.parse(address))) { toast("Not a web address: " + address); return; }
        String https = safe(Uri.parse(address)), url = https == null ? address : https;
        if (web == null) {
            web = makeWeb();
            webBox.addView(web, new LinearLayout.LayoutParams(-1, 0, 1));
        }
        webTitle.setText(title);
        if (!url.equals(webAsked)) web.loadUrl(url); // the same tool again: as it was left
        webAsked = url;
        home.setVisibility(View.GONE);
        webBox.setVisibility(View.VISIBLE);
        layer.setVisibility(View.VISIBLE);
        web.requestFocus();
    }

    private void closeWeb() {
        if (web != null) {
            webBox.removeView(web);
            web.destroy();
            web = null;
        }
        webAsked = "";
        showHome();
    }

    private void outside(String url) {
        if (url == null) return;
        try {
            a.startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(url)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        } catch (RuntimeException e) {
            toast("Nothing here opens " + url);
        }
    }

    // ---- the home page

    private String homeUrl() {
        File mine = new File(uiDir, "index.html");
        return mine.isFile() ? "file://" + mine.getAbsolutePath() : BUILT_IN + "index.html";
    }

    private boolean isOurs(String url) {
        return !url.contains("..") && (url.startsWith(BUILT_IN) || url.startsWith("file://" + uiDir.getAbsolutePath() + "/"));
    }

    @SuppressLint({"SetJavaScriptEnabled", "AddJavascriptInterface"})
    private void setUpHome() {
        WebSettings s = home.getSettings();
        s.setJavaScriptEnabled(true);
        s.setDomStorageEnabled(true);
        s.setAllowFileAccess(true);
        s.setAllowContentAccess(false);
        s.setAllowFileAccessFromFileURLs(false);
        s.setAllowUniversalAccessFromFileURLs(false);
        s.setBlockNetworkLoads(true);
        s.setTextZoom(100);
        home.setBackgroundColor(Color.BLACK);
        home.setVerticalScrollBarEnabled(false);
        home.addJavascriptInterface(new Bridge(), "Android");
        home.setWebChromeClient(new WebChromeClient());
        home.setWebViewClient(new WebViewClient() {
            @Override
            public boolean shouldOverrideUrlLoading(WebView v, WebResourceRequest r) {
                String url = r.getUrl().toString();
                if (isOurs(url)) return false;
                if (isWeb(r.getUrl())) showWeb(r.getUrl().getHost(), url);
                return true;
            }
        });
        home.loadUrl(homeUrl());
    }

    private void tell(String what) {
        if (home != null) home.evaluateJavascript("window.onShell&&onShell(" + JSONObject.quote(what) + ")", null);
    }

    private void toast(String text) {
        a.runOnUiThread(() -> Toast.makeText(a, text, Toast.LENGTH_LONG).show());
    }

    // ---- commands in the background

    private Process start(String command) throws IOException {
        ProcessBuilder b = new ProcessBuilder(BASH, "-lc", command).redirectErrorStream(true);
        b.directory(TermuxConstants.TERMUX_HOME_DIR);
        Map<String, String> env = b.environment();
        env.clear();
        env.putAll(new TermuxShellEnvironment().getEnvironment(a.getApplicationContext(), false));
        Process p = b.start();
        p.getOutputStream().close();
        return p;
    }

    /** {exit code, output}; the output ends at 1 MB. */
    private String[] output(String command, long seconds) {
        try {
            Process p = start(command);
            pool.execute(() -> {
                try {
                    if (!p.waitFor(seconds, TimeUnit.SECONDS)) p.destroy();
                } catch (InterruptedException e) {
                    p.destroy();
                }
            });
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] part = new byte[16384];
            InputStream in = p.getInputStream();
            for (int n; (n = in.read(part)) > 0; ) if (out.size() < 1 << 20) out.write(part, 0, n);
            return new String[]{String.valueOf(p.waitFor()), new String(out.toByteArray(), StandardCharsets.UTF_8)};
        } catch (IOException e) {
            return new String[]{"-1", String.valueOf(e.getMessage())};
        } catch (InterruptedException e) {
            return new String[]{"-1", "stopped"};
        }
    }

    private static boolean open(int port) {
        try (Socket s = new Socket()) {
            s.connect(new InetSocketAddress("127.0.0.1", port), 400);
            return true;
        } catch (IOException e) {
            return false;
        }
    }

    private File mine(String name) throws IOException {
        File f = new File(uiDir, name).getCanonicalFile();
        if (!f.getPath().startsWith(uiDir.getCanonicalPath() + "/")) throw new IOException("outside ~/ui: " + name);
        return f;
    }

    private final class Bridge {

        @JavascriptInterface
        public String state() throws JSONException {
            JSONObject o = new JSONObject();
            File ubuntu = new File(TermuxConstants.TERMUX_PREFIX_DIR_PATH + "/var/lib/proot-distro/containers/ubuntu/rootfs/etc");
            o.put("ready", new File(BASH).canExecute());
            o.put("ubuntu", ubuntu.isDirectory());
            o.put("custom", new File(uiDir, "index.html").isFile());
            o.put("files", Environment.isExternalStorageManager() || a.checkSelfPermission(android.Manifest.permission.WRITE_EXTERNAL_STORAGE) == android.content.pm.PackageManager.PERMISSION_GRANTED);
            o.put("overlay", Settings.canDrawOverlays(a));
            o.put("awake", ((PowerManager) a.getSystemService(Context.POWER_SERVICE)).isIgnoringBatteryOptimizations(a.getPackageName()));
            o.put("free", new File(TermuxConstants.TERMUX_FILES_DIR_PATH).getUsableSpace());
            return o.toString();
        }

        @JavascriptInterface
        public String sessions() throws JSONException {
            JSONArray all = new JSONArray();
            TermuxService service = a.getTermuxService();
            for (int i = 0; service != null && i < service.getTermuxSessionsSize(); i++) {
                TermuxSession t = service.getTermuxSession(i);
                if (t == null) continue;
                TerminalSession s = t.getTerminalSession();
                all.put(new JSONObject().put("name", name(s, i)).put("running", s.isRunning()));
            }
            return all.toString();
        }

        @JavascriptInterface
        public String read(String name) {
            try (FileInputStream in = new FileInputStream(mine(name))) {
                ByteArrayOutputStream out = new ByteArrayOutputStream();
                byte[] part = new byte[16384];
                for (int n; (n = in.read(part)) > 0; ) out.write(part, 0, n);
                return new String(out.toByteArray(), StandardCharsets.UTF_8);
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
                toast(String.valueOf(e.getMessage()));
                return false;
            }
        }

        /** A command in its own tab; the tab with that name comes back if it is still running. */
        @JavascriptInterface
        public void run(String name, String command) {
            a.runOnUiThread(() -> HomePanel.this.run(name, command));
        }

        /** A command in the background: done(id, exit code, output) in the page. */
        @JavascriptInterface
        public void exec(String id, String command) {
            pool.execute(() -> {
                String[] r = output(command, 600);
                a.runOnUiThread(() -> {
                    if (home != null) home.evaluateJavascript("window.done&&done(" + JSONObject.quote(id) + "," + r[0] + "," + JSONObject.quote(r[1]) + ")", null);
                });
            });
        }

        @JavascriptInterface
        public boolean listening(int port) {
            return open(port);
        }

        /** A tool with a web page: started if its port is closed. An address that begins with ! is a command that prints it. */
        @JavascriptInterface
        public void tool(String name, int port, String start, String address) {
            pool.execute(() -> {
                try {
                    if (port > 0 && !open(port)) {
                        if (TextUtils.isEmpty(start)) { toast(name + " is not running"); return; }
                        toast("Starting " + name + "…");
                        // A task of the service, so Android keeps it running when the screen is elsewhere.
                        a.runOnUiThread(() -> {
                            TermuxService service = a.getTermuxService();
                            if (service == null) return;
                            a.startService(new Intent(a, TermuxService.class));
                            service.createTermuxTask(BASH, new String[]{"-lc", start}, null, TermuxConstants.TERMUX_HOME_DIR_PATH);
                        });
                        for (int i = 0; i < 120 && !open(port); i++) Thread.sleep(500);
                        if (!open(port)) { toast(name + " did not start"); return; }
                    }
                    String url = address;
                    if (url.startsWith("!")) {
                        String[] r = output(url.substring(1), 30);
                        url = r[1].trim();
                        if (!"0".equals(r[0]) || url.isEmpty()) { toast(name + ": no address. " + url); return; }
                    }
                    final String to = url;
                    a.runOnUiThread(() -> showWeb(name, to));
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
            });
        }

        @JavascriptInterface
        public void web(String name, String url) {
            a.runOnUiThread(() -> showWeb(name, url));
        }

        /** One of this app's own screens, such as scouterkit.ssh.PodcastActivity. */
        @JavascriptInterface
        public void screen(String name) {
            a.runOnUiThread(() -> {
                try {
                    a.startActivity(new Intent().setClassName(a, name));
                } catch (RuntimeException e) {
                    toast("Not in this build: " + name);
                }
            });
        }

        /** Another installed app. */
        @JavascriptInterface
        public void app(String id) {
            a.runOnUiThread(() -> {
                Intent i = a.getPackageManager().getLaunchIntentForPackage(id);
                if (i == null) toast("Not installed: " + id); else a.startActivity(i);
            });
        }

        @JavascriptInterface
        public void terminal(int session) {
            a.runOnUiThread(() -> {
                if (session >= 0) a.getTermuxTerminalSessionClient().switchToSession(session);
                showTerminal();
            });
        }

        @JavascriptInterface
        public void end(int session) {
            a.runOnUiThread(() -> {
                TermuxService service = a.getTermuxService();
                TermuxSession s = service == null || session >= service.getTermuxSessionsSize() ? null : service.getTermuxSession(session);
                if (s != null) s.getTerminalSession().finishIfRunning();
            });
        }

        @JavascriptInterface
        public void allow(String what) {
            a.runOnUiThread(() -> {
                Uri me = Uri.parse("package:" + a.getPackageName());
                try {
                    if ("files".equals(what)) a.requestStoragePermission(false);
                    else if ("overlay".equals(what)) a.startActivity(new Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, me));
                    else if ("awake".equals(what)) a.startActivity(new Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, me));
                    else a.startActivity(new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, me));
                } catch (RuntimeException e) {
                    toast(String.valueOf(e.getMessage()));
                }
            });
        }

        @JavascriptInterface
        public void settings() {
            a.runOnUiThread(() -> a.startActivity(new Intent(a, SettingsActivity.class)));
        }

        /** Loads the page again, after ~/ui changed. */
        @JavascriptInterface
        public void reload() {
            a.runOnUiThread(() -> { if (home != null) home.loadUrl(homeUrl()); });
        }
    }
}
