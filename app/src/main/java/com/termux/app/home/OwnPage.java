package com.termux.app.home;

import android.annotation.SuppressLint;
import android.graphics.Color;
import android.view.View;
import android.webkit.RenderProcessGoneDetail;
import android.webkit.WebResourceRequest;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.FrameLayout;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;

/**
 * One of the app's own pages: ~/ui/NAME when that exists, else the one that came with the app (assets/ui/NAME).
 *
 * Its view is made when it is first shown and dropped when memory is short, so a page keeps what matters in files.
 * Only these pages get the "Android" object (Bridge): they cannot load anything from the network, and every other
 * address opens in WebPanel, which does not have it.
 */
final class OwnPage {

    private static final String BUILT_IN = "file:///android_asset/ui/";

    final String name;
    private final HomePanel panel;
    private WebView view;

    OwnPage(HomePanel panel, String name) {
        this.panel = panel;
        this.name = name;
    }

    static File dir() {
        return new File(Commands.HOME, "ui");
    }

    private String address() {
        File mine = new File(dir(), name);
        return mine.isFile() ? "file://" + mine.getAbsolutePath() : BUILT_IN + name;
    }

    private static boolean isOurs(String url) {
        return !url.contains("..") && (url.startsWith(BUILT_IN) || url.startsWith("file://" + dir().getAbsolutePath() + "/"));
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
        view.setBackgroundColor(Color.BLACK);
        view.setVerticalScrollBarEnabled(false);
        view.setRendererPriorityPolicy(WebView.RENDERER_PRIORITY_BOUND, true);
        view.addJavascriptInterface(new Bridge(panel, this), "Android");
        view.setWebChromeClient(panel.new Chrome(false));
        view.setWebViewClient(new WebViewClient() {
            @Override
            public boolean shouldOverrideUrlLoading(WebView v, WebResourceRequest r) {
                String url = r.getUrl().toString();
                if (isOurs(url)) {
                    if (r.isForMainFrame()) panel.show(r.getUrl().getLastPathSegment());
                } else if (WebPanel.isWeb(r.getUrl())) {
                    panel.web.show(r.getUrl().getHost(), url);
                }
                return true;
            }

            @Override
            public boolean onRenderProcessGone(WebView v, RenderProcessGoneDetail d) {
                panel.rendererGone(); // Android took the memory back: the page is made again when it is looked at
                return true;
            }
        });
        panel.layer.addView(view, 0, new FrameLayout.LayoutParams(-1, -1));
        view.loadUrl(address());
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
        view.onPause();
    }

    /** The screen is off or another app is in front. Commands and speech still reach the page. */
    void pause() {
        if (view != null) view.onPause();
    }

    void drop() {
        if (view == null) return;
        panel.layer.removeView(view);
        view.destroy();
        view = null;
    }

    boolean made() {
        return view != null;
    }

    void reload() {
        if (view != null) view.loadUrl(address());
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
