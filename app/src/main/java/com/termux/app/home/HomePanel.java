package com.termux.app.home;

import android.annotation.SuppressLint;
import android.app.AlertDialog;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.ComponentCallbacks2;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ActivityInfo;
import android.content.pm.PackageManager;
import android.content.res.ColorStateList;
import android.graphics.Color;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.inputmethod.InputMethodManager;
import android.webkit.PermissionRequest;
import android.webkit.ValueCallback;
import android.webkit.WebChromeClient;
import android.webkit.WebView;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import androidx.core.app.NotificationCompat;

import com.termux.R;
import com.termux.app.TermuxActivity;
import com.termux.app.TermuxService;
import com.termux.shared.termux.TermuxConstants;
import com.termux.shared.termux.shell.command.runner.terminal.TermuxSession;
import com.termux.shared.theme.NightMode;
import com.termux.terminal.TerminalSession;

import org.json.JSONException;
import org.json.JSONObject;

import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/**
 * What is on the screen: the app's own pages, the web panel, or the terminal with its tabs.
 *
 * OwnPage   the pages (Claude, Home, Files, yours), HTML in assets/ui or ~/ui
 * Bridge    what those pages can do (window.Android)
 * WebPanel  web tools and sites, which can do nothing here
 * Screens   the pages' files, yours over the app's, and how a change is taken back
 * Changer   "make the text bigger": Claude changes the pages
 * ChatLink  the line to Claude Code     Tools   what Claude can do in the app
 * Now       what plays, is made or works at the moment, with pause, play and stop
 * Car       the steering wheel's buttons talk with Claude    Mouth  the natural voice
 * Voice     listening and speaking      Viewer  files of every kind     Commands  programs without a terminal
 * Parts     heavier parts, on demand    PhoneLink adb to this phone itself
 * Glyph     the signs of the native bars   FirstStart "Getting ready", the first time
 *
 * Only the page that is looked at is made. Pages that are not are dropped after five minutes in the background, all
 * of them after twenty when Claude is not working, or when Android asks for memory.
 */
public final class HomePanel {

    public static final int PICK_FILE = 7301, MICROPHONE = 7302, ALLOW = 7303;
    static final String CLAUDE = "claude.html", HOME = "index.html", FILES = "files.html";
    private static final String CHANNEL = "claude";

    final TermuxActivity a;
    final float dp;
    final FrameLayout layer;
    final ExecutorService pool = Executors.newCachedThreadPool(); // its threads end after a minute without work
    final Screens screens;
    final Changer changer;
    final Now going;
    final Tools tools;
    final Parts parts;
    final WebPanel web;
    final ChatLink chat;
    final Voice voice;
    final Car car;
    final Viewer viewer;
    final PhoneLink phone;

    private final Handler handler = new Handler(Looper.getMainLooper());
    private final Map<String, OwnPage> pages = new HashMap<>();
    private final Map<String, String> messages = new HashMap<>();
    private final Set<TerminalSession> called = new HashSet<>();
    private final LinearLayout tabs;
    private String now = CLAUDE;
    private String drawn; // how the tabs look
    private static int lastPaper = Color.BLACK;
    int paper; // behind the pages until they have drawn themselves: the colour they had last
    private boolean front, dead, told, reported;
    private long rendererGoneAt;
    private View fullScreen;
    private WebChromeClient.CustomViewCallback fullScreenDone;
    private ValueCallback<Uri[]> filePicked;
    private final Runnable rest = () -> dropPages(false), sleep = this::sleep;

    public HomePanel(TermuxActivity activity) {
        a = activity;
        dp = a.getResources().getDisplayMetrics().density;
        tabs = a.findViewById(R.id.shell_tabs);
        layer = new FrameLayout(a);
        // As far as the edges of the screen; the root view keeps what is in it clear of the bars.
        a.getWindow().getDecorView().setSystemUiVisibility(View.SYSTEM_UI_FLAG_LAYOUT_STABLE | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION);
        paper = a.getPreferences(Context.MODE_PRIVATE).getInt("paper", a.getColor(R.color.shell_paper));
        lastPaper = paper;
        paint(paper);
        layer.setClickable(true);
        ((ViewGroup) a.findViewById(R.id.activity_termux_root_relative_layout)).addView(layer,
            new ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        screens = new Screens(a.getApplicationContext());
        changer = new Changer(this);
        tools = new Tools(this);
        parts = new Parts(this);
        web = new WebPanel(this);
        chat = new ChatLink(this);
        car = new Car(this);
        voice = new Voice(this);
        viewer = new Viewer(this);
        phone = new PhoneLink(this);
        going = new Now(this);
        if (HOME.equals(startWith())) now = HOME;
        show(now);
        refresh();
    }

    void main(Runnable r) {
        if (dead) return;
        if (Looper.myLooper() == Looper.getMainLooper()) r.run(); else handler.post(() -> { if (!dead) r.run(); });
    }

    /** In the background, after a while. */
    void later(Runnable r, long ms) {
        main(() -> handler.postDelayed(() -> { if (!dead) pool.execute(r); }, ms));
    }

    /** Tells the page on the screen; the others look for themselves when they are shown. */
    void tell(String what) {
        main(() -> { OwnPage p = pages.get(now); if (p != null) p.call("onShell", what); });
    }

    boolean isFront() {
        return front;
    }

    void toast(String text) {
        main(() -> Toast.makeText(a, text, Toast.LENGTH_LONG).show());
    }

    boolean has(String permission) {
        return a.checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED;
    }

    String startWith() {
        String s = Screens.read(new File(Screens.MINE, "start"));
        return TextUtils.isEmpty(s) ? CLAUDE : s.trim();
    }

    // ---- the screens

    void show(String name) {
        if (name == null || !name.matches("[\\w-]+\\.html")) return;
        leaveFullScreen();
        if (web.visible()) { web.hide(); parts.left(); }
        for (OwnPage p : pages.values()) if (!p.name.equals(name)) p.hide();
        now = name;
        OwnPage page = pages.get(name);
        if (page == null) pages.put(name, page = new OwnPage(this, name));
        layer.setVisibility(View.VISIBLE);
        hideKeyboard();
        page.show();
        terminal(false);
        focusTerminal(false);
    }

    void showLast() {
        show(now);
    }

    /** Shows a page and gives it something to do. */
    void send(String name, String message) {
        if (!TextUtils.isEmpty(message)) synchronized (messages) { messages.put(name, message); }
        show(name);
    }

    /** `chats link` in Termux opens the app with the code it shows, `chats move` with "move". Nothing happens before the person taps. */
    public void invited(Intent intent) {
        if (intent != null && "claude".equals(intent.getStringExtra("page"))) { // the command `claude`; it only opens the screen
            intent.removeExtra("page");
            show(CLAUDE);
        }
        String code = intent == null ? null : intent.getStringExtra("code");
        if (code == null) return;
        intent.removeExtra("code");
        if (code.equals("move") && !Commands.ubuntu()) send(HOME, "{\"move\":true}");
        if (code.matches("\\d{6}") && !ChatLink.here()) send(CLAUDE, "{\"code\":\"" + code + "\"}");
    }

    String take(String name) {
        synchronized (messages) {
            String m = messages.remove(name);
            return m == null ? "" : m;
        }
    }

    void webShown() {
        OwnPage page = pages.get(now);
        if (page != null) page.hide();
        layer.setVisibility(View.VISIBLE);
        bars(paper, light());
        terminal(false);
        focusTerminal(false);
    }

    public void showTerminal() {
        TermuxService service = a.getTermuxService();
        if (service == null) return;
        if (service.isTermuxSessionsEmpty()) newSession(null, null);
        if (web.visible()) { web.hide(); parts.left(); }
        OwnPage page = pages.get(now);
        if (page != null) page.hide();
        layer.setVisibility(View.GONE);
        terminal(true);
        bars(Color.BLACK, false);
        a.getTerminalView().requestFocus();
        focusTerminal(true);
        refresh();
    }

    /** With no terminal left: back to where the person was. */
    public void showHome() {
        show(now);
    }

    /** The programs are unpacked and the first session is up. */
    public void ready() {
        for (OwnPage p : pages.values()) p.call("onShell", "ready");
        pool.execute(parts::linuxIcon);
        if ("cli".equals(startWith())) showTerminal(); // Claude opens in it by itself (etc/profile.d/shell-claude.sh)
    }

    /** The back key: true when it was used here. */
    public boolean back() {
        if (fullScreen != null) { leaveFullScreen(); return true; }
        if (layer.getVisibility() != View.VISIBLE) { show(now); return true; }
        if (web.visible()) {
            if (!web.back()) show(now);
            return true;
        }
        pages.get(now).back(() -> {
            String first = HOME.equals(startWith()) ? HOME : CLAUDE;
            if (now.equals(first)) a.moveTaskToBack(true); else show(first);
        });
        return true;
    }

    private void paint(int color) {
        a.getWindow().setBackgroundDrawable(new ColorDrawable(color));
        layer.setBackgroundColor(color);
    }

    private void hideKeyboard() {
        ((InputMethodManager) a.getSystemService(Context.INPUT_METHOD_SERVICE)).hideSoftInputFromWindow(layer.getWindowToken(), 0);
    }

    /** The colour of the page on the screen. */
    void look(int color, boolean light) {
        if (color != paper) { // the next start begins with it
            a.getPreferences(Context.MODE_PRIVATE).edit().putInt("paper", paper = color).apply();
            lastPaper = color;
            a.getSplashScreen().setSplashScreenTheme(light ? R.style.Theme_Shell_LightStart : 0);
        }
        bars(color, light);
    }

    boolean light() {
        return Color.luminance(paper) > .5f;
    }

    /** For the screens that came with Termux: they look as the pages do, unless night-mode in termux.properties says something. */
    public static String night() {
        NightMode own = NightMode.getAppNightMode();
        return (own != NightMode.SYSTEM ? own : Color.luminance(lastPaper) > .5f ? NightMode.FALSE : NightMode.TRUE).getName();
    }

    /** What is behind the bars at the top and the bottom, and whether their signs are dark. */
    @SuppressWarnings("deprecation")
    private void bars(int color, boolean light) {
        paint(color);
        View d = a.getWindow().getDecorView();
        int f = d.getSystemUiVisibility(), l = View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR | View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR;
        d.setSystemUiVisibility(light ? f | l : f & ~l);
    }

    /** A link of a program in the terminal: true when it was opened. */
    public boolean openLink(String link) {
        Uri u = Uri.parse(link);
        if (WebPanel.isWeb(u)) { outside(link); return true; }
        if (!"file".equals(u.getScheme()) || u.getPath() == null) return false;
        send(FILES, u.getPath());
        return true;
    }

    void outside(String url) {
        if (url == null) return;
        try {
            a.startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(url)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        } catch (RuntimeException e) {
            toast("Nothing here opens " + url);
        }
    }

    // ---- in front, behind, short of memory

    public void start() {
        front = true;
        handler.removeCallbacks(rest);
        handler.removeCallbacks(sleep);
        ((NotificationManager) a.getSystemService(Context.NOTIFICATION_SERVICE)).cancel(CHANNEL, 1);
        if (layer.getVisibility() != View.VISIBLE) focusTerminal(true);
        else if (web.visible()) web.pause(false);
        else show(now);
        pool.execute(chat::wake);
    }

    public void stop() {
        front = false;
        focusTerminal(false);
        web.pause(true);
        OwnPage page = pages.get(now);
        if (page != null) { page.call("onShell", "behind"); if (!car.on()) page.pause(); }
        handler.postDelayed(rest, 5 * 60_000);
        handler.postDelayed(sleep, 20 * 60_000);
    }

    /** Pages that are not on the screen go, or every one; they are made again when they are shown. */
    private void dropPages(boolean all) {
        for (OwnPage p : pages.values()) if (all || !p.name.equals(now) && !(p.name.equals(CLAUDE) && (chat.isBusy() || car.on()))) p.drop();
        if (all || !web.visible()) web.drop();
    }

    private void sleep() {
        if (front) return;
        if (chat.isBusy() || voice.active()) handler.postDelayed(sleep, 5 * 60_000);
        else { voice.destroy(); dropPages(true); }
    }

    public void trim(int level) {
        if (level >= ComponentCallbacks2.TRIM_MEMORY_BACKGROUND) sleep();
        else if (level != ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN) dropPages(false); // that one only says that the person left, maybe for a second
    }

    /** Android ended the process that draws the pages. */
    void rendererGone() {
        if (reported) return; // one process draws them all, and each of them reports its end
        reported = true;
        handler.postDelayed(() -> {
            reported = false;
            if (dead) return;
            boolean again = rendererGoneAt == 0 || SystemClock.elapsedRealtime() - rendererGoneAt > 20_000;
            rendererGoneAt = SystemClock.elapsedRealtime();
            dropPages(true);
            if (!front || layer.getVisibility() != View.VISIBLE) return;
            if (again) show(now); else toast("Android stopped this screen twice, probably for memory. Leave Shell and come back to try again.");
        }, 100);
    }

    void reload() {
        main(() -> { for (OwnPage p : pages.values()) if (p.name.equals(now)) p.reload(); else p.drop(); });
    }

    /** The Claude page is gone; it finds what runs when it is back. */
    void left() {
        chat.left();
        try {
            going.claude("", "", 0);
        } catch (JSONException e) {
            toast(e.getMessage());
        }
    }

    /** Loads pages where nobody sees them: null when each of them starts, else what is wrong. Not on the main thread. */
    String tryPages(Iterable<String> names) {
        for (String name : names) {
            CompletableFuture<String> how = new CompletableFuture<>();
            OwnPage page = new OwnPage(this, name);
            main(() -> page.test(how::complete));
            String wrong;
            try {
                wrong = how.get(15, TimeUnit.SECONDS);
            } catch (InterruptedException | ExecutionException | TimeoutException e) {
                wrong = "It did not load.";
            }
            main(page::drop);
            if (!wrong.isEmpty()) return name + ": " + wrong;
        }
        return null;
    }

    /** A page does not start. Those that came with the app do, so it is something the person changed. */
    void broken(String why) {
        if (told || screens.own().isEmpty()) return;
        told = true;
        new AlertDialog.Builder(a).setTitle("This screen does not start").setMessage(why + "\n\nShow the screens as they came with the app? You can take that back.")
            .setPositiveButton("As they came", (d, w) -> pool.execute(() -> {
                try {
                    screens.asItCame(false);
                    told = false;
                    reload();
                } catch (IOException | JSONException e) {
                    toast(e.getMessage());
                }
            })).setNegativeButton("Leave it", null).show();
    }

    public void destroy() {
        voice.destroy();
        chat.destroy();
        phone.destroy();
        dropPages(true);
        tools.destroy();
        going.destroy();
        dead = true;
        handler.removeCallbacksAndMessages(null);
        pool.shutdownNow();
        viewer.artists.shutdownNow();
    }

    // ---- the tab strip over the terminal

    public void refresh() {
        TermuxService service = a.getTermuxService();
        TerminalSession current = a.getCurrentSession();
        if (layer.getVisibility() != View.VISIBLE) called.remove(current);
        // A program at work changes its title all the time: tabs that were made again for it would swallow the person's tap.
        List<TerminalSession> all = new ArrayList<>();
        StringBuilder looks = new StringBuilder();
        for (int i = 0; service != null && i < service.getTermuxSessionsSize(); i++) {
            TerminalSession s = service.getTermuxSession(i).getTerminalSession();
            all.add(s);
            looks.append(System.identityHashCode(s)).append(s == current).append(called.contains(s)).append(s.isRunning()).append(name(s, i)).append('\n');
        }
        called.retainAll(all);
        if (looks.toString().equals(drawn)) return;
        drawn = looks.toString();
        tabs.removeAllViews();
        tabs.addView(sign(Glyph.HOME, "Home", v -> show(HOME)));
        tabs.addView(sign(Glyph.SPARK, "Claude", v -> show(CLAUDE)));
        View at = null;
        for (int i = 0; i < all.size(); i++) {
            TerminalSession s = all.get(i);
            View t = tab(name(s, i), s == current, called.contains(s), v -> a.getTermuxTerminalSessionClient().setCurrentSession(s),
                v -> { a.getTermuxTerminalSessionClient().renameSession(s); return true; });
            if (s == current) at = t;
            tabs.addView(t);
        }
        tabs.addView(sign(Glyph.PLUS, "New terminal", v -> newSession(null, null)));
        tabs.addView(sign(Glyph.SEARCH, "Read and search this terminal", v -> find()));
        if (at != null) {
            final View c = at;
            HorizontalScrollView strip = (HorizontalScrollView) tabs.getParent();
            strip.post(() -> strip.smoothScrollTo(Math.max(0, c.getLeft() - (int) (100 * dp)), 0));
        }
        for (OwnPage p : pages.values()) p.call("onShell", "sessions");
    }

    static String name(TerminalSession s, int i) {
        if (!TextUtils.isEmpty(s.mSessionName)) return s.mSessionName;
        String title = s.getTitle() == null ? "" : s.getTitle().replaceFirst("^[\\s\\p{So}*·•]+", ""); // Claude turns a little star in front of it
        return title.isEmpty() ? "Terminal " + (i + 1) : title;
    }

    private View sign(String d, String says, View.OnClickListener tap) {
        ImageView v = new ImageView(a);
        int side = (int) (11 * dp), top = (int) (9 * dp);
        v.setPadding(side, top, side, top);
        v.setImageDrawable(new Glyph(d, 0xFFB5B2A8));
        v.setBackground(new RippleDrawable(ColorStateList.valueOf(0x33FFFFFF), null, null));
        v.setContentDescription(says);
        v.setLayoutParams(new LinearLayout.LayoutParams((int) (44 * dp), -1));
        v.setOnClickListener(tap);
        return v;
    }

    private View tab(String text, boolean on, boolean calls, View.OnClickListener tap, View.OnLongClickListener hold) {
        TextView t = new TextView(a);
        t.setText(calls ? "● " + text : text);
        t.setTextSize(14);
        t.setMaxWidth((int) (170 * dp));
        t.setSingleLine(true);
        t.setEllipsize(TextUtils.TruncateAt.END);
        t.setGravity(Gravity.CENTER);
        t.setTextColor(calls ? 0xFFD97757 : on ? Color.WHITE : 0xFF9A9AA0);
        t.setPadding((int) (14 * dp), 0, (int) (14 * dp), 0);
        GradientDrawable g = new GradientDrawable();
        g.setCornerRadius(10 * dp);
        g.setColor(on ? 0xFF30302E : Color.TRANSPARENT);
        t.setBackground(g);
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(-2, (int) (38 * dp));
        p.setMargins((int) (2 * dp), (int) (3 * dp), (int) (2 * dp), (int) (3 * dp));
        t.setLayoutParams(p);
        t.setMinWidth((int) (44 * dp));
        t.setOnClickListener(tap);
        if (hold != null) t.setOnLongClickListener(hold);
        return t;
    }

    /** The whole terminal text in the reader, which can search. */
    private void find() {
        TerminalSession s = a.getCurrentSession();
        if (s == null || s.getEmulator() == null) return;
        try {
            send(FILES, new JSONObject().put("title", "Terminal text").put("text", s.getEmulator().getScreen().getTranscriptTextWithoutJoinedLines()).toString());
        } catch (JSONException e) {
            toast(String.valueOf(e.getMessage()));
        }
    }

    // ---- terminal sessions

    private void newSession(String name, String command) {
        TermuxService service = a.getTermuxService();
        if (service == null) return;
        // With no session left the service has stopped itself: without this it would end with the screen.
        a.startService(new Intent(a, TermuxService.class));
        if (TextUtils.isEmpty(command)) {
            a.getTermuxTerminalSessionClient().addNewSession(false, TextUtils.isEmpty(name) ? null : name);
        } else {
            TermuxSession s = service.createTermuxSession(Commands.BASH, new String[]{"-lc", command}, null,
                TermuxConstants.TERMUX_HOME_DIR_PATH, false, name);
            if (s != null) a.getTermuxTerminalSessionClient().setCurrentSession(s.getTerminalSession());
        }
        refresh();
    }

    void run(String name, String command) {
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

    /** Programs that ask for it hear whether they are looked at: Claude Code calls only when it is not. */
    /** Under a page the terminal goes on, but takes no keyboard (its own visibility decides that) and is not read out by a screen reader. */
    private void terminal(boolean on) {
        for (int id : new int[]{R.id.shell_tabs_scroll, R.id.drawer_layout, R.id.terminal_view}) a.findViewById(id).setVisibility(on ? View.VISIBLE : View.INVISIBLE);
        a.findViewById(R.id.terminal_toolbar_view_pager).setImportantForAccessibility(on ? View.IMPORTANT_FOR_ACCESSIBILITY_AUTO : View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS);
    }

    private void focusTerminal(boolean on) {
        TerminalSession s = a.getCurrentSession();
        if (s != null && s.isRunning() && s.getEmulator() != null) s.getEmulator().reportFocus(on);
    }

    /** A program rang the bell: true when that was shown here, because its terminal is not on the screen. */
    public boolean bell(TerminalSession s) {
        if (front && layer.getVisibility() != View.VISIBLE && s == a.getCurrentSession()) return false;
        TermuxService service = a.getTermuxService();
        String name = service == null ? "Terminal" : name(s, Math.max(0, service.getIndexOfSession(s)));
        if (called.add(s) || !front) tellPerson(name, "It wants your attention", "");
        refresh();
        return true;
    }

    // ---- notifications

    void tellPerson(String title, String text, String page) {
        if (front && layer.getVisibility() == View.VISIBLE && !web.visible() && now.equals(page)) return;
        NotificationManager m = (NotificationManager) a.getSystemService(Context.NOTIFICATION_SERVICE);
        m.createNotificationChannel(new NotificationChannel(CHANNEL, "Claude and terminals", NotificationManager.IMPORTANCE_HIGH));
        Intent back = new Intent(a, TermuxActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_SINGLE_TOP);
        m.notify(CHANNEL, 1, new NotificationCompat.Builder(a, CHANNEL).setSmallIcon(R.drawable.ic_service_notification)
            .setContentTitle(title).setContentText(text).setStyle(new NotificationCompat.BigTextStyle().bigText(text))
            .setVisibility(NotificationCompat.VISIBILITY_PRIVATE).setAutoCancel(true)
            .setContentIntent(PendingIntent.getActivity(a, 0, back, PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT)).build());
    }

    // ---- what both kinds of web view need: full screen, choosing files, the microphone

    class Chrome extends WebChromeClient {
        private final boolean mayAsk;

        Chrome(boolean mayAsk) {
            this.mayAsk = mayAsk;
        }

        @Override
        public void onPermissionRequest(PermissionRequest r) {
            // The microphone and camera, for this phone's own web tools only.
            String host = r.getOrigin().getHost();
            boolean own = mayAsk && ("127.0.0.1".equals(host) || "localhost".equals(host));
            main(() -> { if (own) r.grant(r.getResources()); else r.deny(); });
        }

        @Override
        public void onShowCustomView(View v, CustomViewCallback done) {
            leaveFullScreen();
            fullScreen = v;
            fullScreenDone = done;
            v.setBackgroundColor(Color.BLACK);
            ((ViewGroup) a.getWindow().getDecorView()).addView(v, new FrameLayout.LayoutParams(-1, -1)); // over the bars too
            immersive(true);
        }

        @Override
        public void onHideCustomView() {
            leaveFullScreen();
        }

        @Override
        public boolean onShowFileChooser(WebView v, ValueCallback<Uri[]> picked, FileChooserParams p) {
            if (filePicked != null) filePicked.onReceiveValue(null);
            filePicked = picked;
            Intent i = p.createIntent();
            if (p.getMode() == FileChooserParams.MODE_OPEN_MULTIPLE) i.putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true);
            try {
                a.startActivityForResult(i, PICK_FILE);
            } catch (RuntimeException e) {
                filePicked = null;
                return false;
            }
            return true;
        }
    }

    public void onFilePicked(int result, Intent data) {
        if (filePicked == null) return;
        Uri[] all = WebChromeClient.FileChooserParams.parseResult(result, data);
        if (result == android.app.Activity.RESULT_OK && data != null && data.getClipData() != null) {
            all = new Uri[data.getClipData().getItemCount()];
            for (int i = 0; i < all.length; i++) all[i] = data.getClipData().getItemAt(i).getUri();
        }
        filePicked.onReceiveValue(all);
        filePicked = null;
    }

    /** The person answered Android's question: about the microphone while they wanted to speak, or in the settings. */
    public void onPermission(int code, boolean allowed) {
        if (code == MICROPHONE) voice.allowed(allowed); else if (code == ALLOW) tell("shown");
    }

    private void leaveFullScreen() {
        if (fullScreen == null) return;
        ((ViewGroup) fullScreen.getParent()).removeView(fullScreen);
        fullScreen = null;
        immersive(false);
        wide(false);
        if (fullScreenDone != null) fullScreenDone.onCustomViewHidden();
        fullScreenDone = null;
    }

    @SuppressWarnings("deprecation")
    private void immersive(boolean on) {
        View d = a.getWindow().getDecorView();
        int all = View.SYSTEM_UI_FLAG_FULLSCREEN | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION | View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY;
        d.setSystemUiVisibility(on ? d.getSystemUiVisibility() | all : d.getSystemUiVisibility() & ~all);
    }

    @SuppressLint("SourceLockedOrientationActivity")
    void wide(boolean on) {
        a.setRequestedOrientation(on ? ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE : ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED);
    }
}
