package com.termux.app.home;

import android.annotation.SuppressLint;
import android.view.View;
import android.webkit.ConsoleMessage;
import android.webkit.RenderProcessGoneDetail;
import android.webkit.WebResourceRequest;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.FrameLayout;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.function.Consumer;

/**
 * One of the app's own pages (Screens says where its file is).
 *
 * Its view is made when it is first shown and dropped when memory is short, so a page keeps what matters in files.
 * Only these pages get the "Android" object (Bridge): they cannot load anything from the network, and every other
 * address opens in WebPanel, which does not have it.
 */
final class OwnPage {

    final String name;
    private final HomePanel panel;
    private WebView view;
    private Consumer<String> tried; // a test out of sight: gets "" or what is wrong
    private String broke = "";
    private int loads;

    OwnPage(HomePanel panel, String name) {
        this.panel = panel;
        this.name = name;
    }

    @SuppressLint({"SetJavaScriptEnabled", "AddJavascriptInterface"})
    private void make() {
        view = new WebView(panel.a);
        WebSettings s = view.getSettings();
        s.setJavaScriptEnabled(true);
        s.setDomStorageEnabled(true);
        s.setAllowFileAccess(true);
        s.setAllowContentAccess(false);
        s.setAllowFileAccessFromFileURLs(false);
        s.setAllowUniversalAccessFromFileURLs(false);
        s.setBlockNetworkLoads(true);
        s.setMediaPlaybackRequiresUserGesture(false);
        s.setTextZoom(100);
        view.setBackgroundColor(panel.paper);
        view.setVerticalScrollBarEnabled(false);
        view.setRendererPriorityPolicy(WebView.RENDERER_PRIORITY_BOUND, true);
        view.addJavascriptInterface(new Bridge(panel, this), "Android");
        view.setWebChromeClient(panel.new Chrome(false) {
            @Override
            public boolean onConsoleMessage(ConsoleMessage m) {
                // An error while it starts, not one of something it loads later.
                if (broke.isEmpty() && m.message().startsWith("Uncaught") && !m.message().contains("in promise"))
                    broke = m.message() + " (" + String.valueOf(m.sourceId()).replaceFirst(".*/", "") + ", line " + m.lineNumber() + ")";
                return false;
            }
        });
        view.setWebViewClient(new WebViewClient() {
            @Override
            public boolean shouldOverrideUrlLoading(WebView v, WebResourceRequest r) {
                String url = r.getUrl().toString();
                if (Screens.isOurs(url)) {
                    if (r.isForMainFrame()) panel.show(r.getUrl().getLastPathSegment());
                } else if (WebPanel.isWeb(r.getUrl())) {
                    panel.web.show(r.getUrl().getHost(), url);
                }
                return true;
            }

            @Override
            public void onPageFinished(WebView v, String url) {
                int n = loads;
                v.postDelayed(() -> { if (view == v && n == loads) look(); }, 700);
            }

            @Override
            public boolean onRenderProcessGone(WebView v, RenderProcessGoneDetail d) {
                panel.rendererGone(); // Android took the memory back: the page is made again when it is looked at
                return true;
            }
        });
        panel.layer.addView(view, 0, new FrameLayout.LayoutParams(-1, -1));
        load();
    }

    private void load() {
        loads++;
        broke = "";
        view.loadUrl(panel.screens.address(name) + (tried == null ? "" : "#test"));
    }

    /** Whether the page has started: every one has its bar at the bottom by now. */
    private void look() {
        view.evaluateJavascript("!!(window.onShell&&document.querySelector('nav'))", is -> {
            String wrong = "true".equals(is) ? tried == null ? "" : broke : broke.isEmpty() ? "It shows nothing." : broke;
            if (tried != null) { tried.accept(wrong); drop(); }
            else if (!wrong.isEmpty()) panel.broken(wrong);
        });
    }

    /** Loads the page where nobody sees it (shell.js lets it only read then) and says how that went: "" is well. */
    void test(Consumer<String> done) {
        tried = done;
        make();
        view.setVisibility(View.INVISIBLE);
    }

    void show() {
        boolean isNew = view == null;
        if (isNew) make();
        view.setVisibility(View.VISIBLE);
        view.onResume();
        view.requestFocus();
        if (!isNew) call("onShell", "shown");
    }

    void hide() {
        if (view == null) return;
        call("onShell", "hidden");
        view.setVisibility(View.GONE);
        if (!(panel.car.on() && name.equals(HomePanel.CLAUDE))) view.onPause();
    }

    /** The screen is off or another app is in front. Commands and speech still reach the page. */
    void pause() {
        if (view != null) view.onPause();
    }

    /** In car mode it goes on working while maps are in front, or the screen is off. */
    void working(boolean on) {
        if (view != null) view.setRendererPriorityPolicy(on ? WebView.RENDERER_PRIORITY_IMPORTANT : WebView.RENDERER_PRIORITY_BOUND, !on);
    }

    void drop() {
        if (view == null) return;
        if (tried == null && name.equals(HomePanel.CLAUDE)) { panel.left(); panel.car.stop(); }
        panel.layer.removeView(view);
        view.destroy();
        view = null;
    }

    boolean made() {
        return view != null;
    }

    void reload() {
        if (view != null) load();
    }

    /** window.FUNCTION(arguments) in the page, from any thread; nothing when the page is not there. */
    void call(String function, Object... args) {
        StringBuilder js = new StringBuilder("window.").append(function).append("&&").append(function).append('(');
        for (int i = 0; i < args.length; i++) {
            Object x = args[i];
            if (i > 0) js.append(',');
            js.append(x == null ? "null" : x instanceof Number || x instanceof Boolean || x instanceof JSONObject || x instanceof JSONArray
                ? x.toString() : JSONObject.quote(x.toString()));
        }
        js.append(')');
        panel.main(() -> { if (view != null) view.evaluateJavascript(js.toString(), null); });
    }

    /** Asks the page to go one step back; `other` runs when it has nowhere to go. */
    void back(Runnable other) {
        if (view == null) { other.run(); return; }
        view.evaluateJavascript("window.goBack&&goBack()===true", used -> { if (!"true".equals(used)) other.run(); });
    }
}
