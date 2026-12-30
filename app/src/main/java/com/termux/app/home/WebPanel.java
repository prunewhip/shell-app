package com.termux.app.home;

import android.annotation.SuppressLint;
import android.content.res.ColorStateList;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.RippleDrawable;
import android.net.Uri;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.webkit.RenderProcessGoneDetail;
import android.webkit.WebResourceRequest;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

/** Web tools, web sites and HTML files. There is no "Android" object in here: such a page cannot run anything. */
final class WebPanel {

    private final HomePanel panel;
    private final LinearLayout box;
    private final TextView title;
    private final ImageView[] buttons = new ImageView[4];
    private WebView view;
    private boolean files;
    private String asked = "";

    WebPanel(HomePanel panel) {
        this.panel = panel;
        box = new LinearLayout(panel.a);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setVisibility(View.GONE);
        LinearLayout bar = new LinearLayout(panel.a);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        bar.addView(button(0, "Back", v -> panel.showLast()));
        title = new TextView(panel.a);
        title.setTextSize(16);
        title.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        title.setSingleLine(true);
        title.setEllipsize(TextUtils.TruncateAt.END);
        bar.addView(title, new LinearLayout.LayoutParams(0, -2, 1));
        bar.addView(button(1, "Reload", v -> { if (view != null) view.reload(); }));
        bar.addView(button(2, "Open in browser", v -> { if (view != null) panel.outside(view.getUrl()); }));
        bar.addView(button(3, "Close", v -> close()));
        box.addView(bar, new LinearLayout.LayoutParams(-1, (int) (52 * panel.dp)));
        panel.layer.addView(box, new FrameLayout.LayoutParams(-1, -1));
    }

    private ImageView button(int n, String says, View.OnClickListener tap) {
        ImageView v = buttons[n] = new ImageView(panel.a);
        int side = (int) (12 * panel.dp), top = (int) (14 * panel.dp);
        v.setPadding(side, top, side, top);
        v.setBackground(new RippleDrawable(ColorStateList.valueOf(0x33808080), null, null));
        v.setContentDescription(says);
        v.setLayoutParams(new LinearLayout.LayoutParams((int) (48 * panel.dp), -1));
        v.setOnClickListener(tap);
        return v;
    }

    /** The bar in the colours of the pages. */
    private void look() {
        int ink = panel.light() ? 0xFF171716 : 0xFFFAF9F5;
        box.setBackgroundColor(panel.paper);
        title.setTextColor(ink);
        String[] signs = {Glyph.BACK, Glyph.AGAIN, Glyph.OUT, Glyph.CLOSE};
        for (int i = 0; i < signs.length; i++) buttons[i].setImageDrawable(new Glyph(signs[i], ink));
    }

    static boolean isWeb(Uri u) {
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

    @SuppressLint("SetJavaScriptEnabled")
    private void make(boolean withFiles) {
        files = withFiles;
        view = new WebView(panel.a);
        WebSettings s = view.getSettings();
        s.setJavaScriptEnabled(true);
        s.setDomStorageEnabled(true);
        s.setMediaPlaybackRequiresUserGesture(false);
        s.setAllowFileAccess(withFiles); // an HTML file can show the pictures next to it, and read nothing
        s.setAllowFileAccessFromFileURLs(false);
        s.setAllowUniversalAccessFromFileURLs(false);
        s.setAllowContentAccess(false);
        s.setUseWideViewPort(true);
        s.setLoadWithOverviewMode(true);
        s.setBuiltInZoomControls(true);
        s.setDisplayZoomControls(false);
        view.setBackgroundColor(withFiles ? Color.WHITE : Color.BLACK);
        view.setRendererPriorityPolicy(WebView.RENDERER_PRIORITY_BOUND, true);
        view.setWebViewClient(new WebViewClient() {
            @Override
            public boolean shouldOverrideUrlLoading(WebView v, WebResourceRequest r) {
                String safe = safe(r.getUrl());
                if (safe != null) {
                    if (r.isForMainFrame()) v.loadUrl(safe);
                    return true;
                }
                if (isWeb(r.getUrl()) || files && "file".equals(r.getUrl().getScheme())) return false;
                if (r.hasGesture()) panel.outside(r.getUrl().toString());
                return true;
            }

            @Override
            public boolean onRenderProcessGone(WebView v, RenderProcessGoneDetail d) {
                panel.rendererGone();
                return true;
            }
        });
        view.setWebChromeClient(panel.new Chrome(true));
        view.setDownloadListener((url, agent, disposition, type, size) -> panel.outside(url));
        box.addView(view, new LinearLayout.LayoutParams(-1, 0, 1));
    }

    void show(String name, String address) {
        Uri u = Uri.parse(address);
        boolean file = "file".equals(u.getScheme());
        if (!isWeb(u) && !file) { panel.toast("Not a web address: " + address); return; }
        String https = file ? null : safe(u), url = https == null ? address : https;
        if (view != null && files != file) drop();
        boolean isNew = view == null;
        if (isNew) make(file);
        title.setText(name);
        if (isNew || !url.equals(asked)) view.loadUrl(url); // the same tool again: as it was left
        asked = url;
        view.onResume();
        look();
        box.setVisibility(View.VISIBLE);
        panel.webShown();
        view.requestFocus();
    }

    boolean visible() {
        return box.getVisibility() == View.VISIBLE;
    }

    void hide() {
        if (view != null) view.onPause();
        box.setVisibility(View.GONE);
    }

    void pause(boolean on) {
        if (view == null || !visible()) return;
        if (on) view.onPause(); else view.onResume();
    }

    boolean back() {
        if (view == null || !view.canGoBack()) return false;
        view.goBack();
        return true;
    }

    /** Ends the page, and lets the tool behind it end too. */
    void close() {
        drop();
        panel.parts.closed();
        panel.showLast();
    }

    void drop() {
        if (view == null) return;
        box.removeView(view);
        view.destroy();
        view = null;
        asked = "";
    }
}
