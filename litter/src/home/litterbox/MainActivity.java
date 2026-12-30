package home.litterbox;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.app.TimePickerDialog;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.content.res.ColorStateList;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.PowerManager;
import android.os.SystemClock;
import android.provider.Settings;
import android.text.Editable;
import android.text.InputType;
import android.text.TextWatcher;
import android.text.format.DateFormat;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.Switch;
import android.widget.TextView;
import android.widget.Toast;
import java.util.function.Consumer;

/** The app screen: count, chart, vacuum buttons, the sensor's rules and the app's notifications. */
public class MainActivity extends Activity {
  static final int BG = 0xFF0F1115, CARD = 0xFF1A1D24, FG = 0xFFE8E8EA, DIM = 0xFF9AA0A8, BTN = 0xFF2A2F39;
  static final int GREEN = 0xFF3FB27F, AMBER = 0xFFE0A030, RED = 0xFFE5534B;

  private TextView stateV, bigV, subV, etaV, todayV, vacV, vacLastV, histV, logV, sensorV;
  private ProgressBar bar;
  private Bars bars;
  private Button undoB, resumeB, batteryB;
  private Switch rVac, rNight;
  private EditText rQuiet, rCool, rIgnore, rGap, rCpause, rThr;
  private Button rFrom, rTo;
  private int nightStart = 21 * 60, nightEnd = 6 * 60 + 45;
  private boolean rulesDirty, filling;
  private long lastFetch;
  private TextView testV, testInfoV, testLogV;
  private Button testB;
  private final java.util.ArrayList<String> testLog = new java.util.ArrayList<>();
  private int lastPir = -1;
  private long pirOnAt;
  private final Runnable testTick = this::render;
  private final Runnable onChange = this::onSensorChange;

  @Override protected void onCreate(Bundle b) {
    super.onCreate(b);
    getWindow().setStatusBarColor(BG);
    getWindow().setNavigationBarColor(BG);
    setContentView(build());
    LitterService.start(this);
    if (Build.VERSION.SDK_INT >= 33
        && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
      requestPermissions(new String[] {Manifest.permission.POST_NOTIFICATIONS}, 1);
    }
  }

  @Override protected void onResume() {
    super.onResume();
    LitterService.listeners.add(onChange);
    render();
    fetch();
  }

  @Override protected void onPause() {
    LitterService.listeners.remove(onChange);
    testV.removeCallbacks(testTick);
    super.onPause();
  }

  private void onSensorChange() {
    render();
    Status s = LitterService.last;
    if (s != null && (s.days == null || s.hist == null || SystemClock.elapsedRealtime() - lastFetch > 60_000)) fetch();
  }

  /** Gets the full report (chart, history, log). */
  private void fetch() {
    if (SystemClock.elapsedRealtime() - lastFetch < 3000) return;
    lastFetch = SystemClock.elapsedRealtime();
    LitterService.act(this, "/api", null);
  }

  // ---------------------------------------------------------------- layout

  private View build() {
    LinearLayout col = new LinearLayout(this);
    col.setOrientation(LinearLayout.VERTICAL);
    col.setPadding(dp(16), dp(20), dp(16), dp(32));

    LinearLayout head = new LinearLayout(this);
    head.setGravity(Gravity.CENTER_VERTICAL);
    TextView title = text("Litter box", 24, FG, true);
    head.addView(title, new LinearLayout.LayoutParams(0, -2, 1));
    stateV = text("", 13, DIM, false);
    stateV.setPadding(dp(10), dp(4), dp(10), dp(4));
    head.addView(stateV);
    col.addView(head, margins(-1, -2, 0, 0, 12));

    // Count
    LinearLayout c = card(col);
    bigV = text("–", 60, FG, true);
    c.addView(bigV);
    subV = text("", 14, DIM, false);
    c.addView(subV);
    bar = new ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal);
    bar.setProgressBackgroundTintList(ColorStateList.valueOf(BTN));
    c.addView(bar, margins(-1, dp(14), 0, 10, 4));
    etaV = text("", 14, DIM, false);
    c.addView(etaV);
    LinearLayout row = row(c);
    row.addView(button("Litter changed", true, v -> confirm("Mark the litter as changed now? The count goes back to 0.",
        () -> send("/changed", "Count reset"))), weight());
    undoB = button("Undo", false, v -> confirm("Undo the last \"Litter changed\"?", () -> send("/undo", "Undone")));
    row.addView(undoB, weight());

    // Motion test: see every trigger live
    c = card(col);
    c.addView(heading("Motion test"));
    testV = text("", 24, FG, true);
    testV.setGravity(Gravity.CENTER);
    testV.setPadding(0, dp(16), 0, dp(16));
    testV.setVisibility(View.GONE);
    c.addView(testV, margins(-1, -2, 0, 4, 8));
    testInfoV = text(TEST_HELP, 14, DIM, false);
    c.addView(testInfoV);
    testLogV = text("", 14, FG, false);
    testLogV.setTypeface(Typeface.MONOSPACE);
    testLogV.setVisibility(View.GONE);
    c.addView(testLogV, margins(-1, -2, 0, 8, 0));
    testB = button("Start 10-min test", false, v -> toggleTest());
    c.addView(testB, margins(-1, -2, 0, 10, 0));

    // Chart
    c = card(col);
    c.addView(heading("Last 14 days"));
    todayV = text("", 15, FG, false);
    c.addView(todayV);
    bars = new Bars(this);
    c.addView(bars, margins(-1, dp(120), 0, 8, 0));

    // Vacuum
    c = card(col);
    c.addView(heading("Vacuum"));
    vacV = text("", 16, FG, true);
    c.addView(vacV);
    vacLastV = text("", 14, DIM, false);
    c.addView(vacLastV);
    row = row(c);
    row.addView(button("Run now", false, v -> confirm("Start the vacuum now?", () -> send("/run", "Vacuum started"))), weight());
    row.addView(button("Pause 30 min", false, v -> send("/pause?m=30", "Paused 30 minutes")), weight());
    row = row(c);
    row.addView(button("Pause 2 h", false, v -> send("/pause?m=120", "Paused 2 hours")), weight());
    resumeB = button("Resume", false, v -> send("/pause?m=0", "Resumed"));
    row.addView(resumeB, weight());

    // Rules (kept on the sensor)
    c = card(col);
    c.addView(heading("Rules"));
    rVac = toggle(c, "Start the vacuum after a visit");
    rQuiet = number(c, "Wait after the cat leaves", "min");
    rCool = number(c, "At most one run every", "min");
    rIgnore = number(c, "Ignore motion after a run", "min");
    rGap = number(c, "Count a new visit after", "min still");
    rCpause = number(c, "Stop counting after \"Litter changed\"", "min");
    rThr = number(c, "Change the litter at", "visits");
    rNight = toggle(c, "Quiet hours (no vacuum)");
    row = row(c);
    rFrom = button("", false, v -> pickTime(true));
    rTo = button("", false, v -> pickTime(false));
    row.addView(text("From", 15, DIM, false));
    row.addView(rFrom, weight());
    row.addView(text("to", 15, DIM, false));
    row.addView(rTo, weight());
    TextView note = text("A night visit runs the vacuum when quiet hours end.", 13, DIM, false);
    c.addView(note, margins(-1, -2, 0, 6, 0));
    row = row(c);
    row.addView(button("Save rules", true, v -> saveRules()), weight());
    row.addView(button("Defaults", false, v -> confirm("Put every rule back to its default?", () -> {
      rulesDirty = false;
      send("/settings?defaults=1", "Rules reset");
    })), weight());

    // Notifications (kept in the app)
    c = card(col);
    c.addView(heading("Notify me"));
    pref(c, "nVisit", "Each cat visit (silent)");
    pref(c, "nDue", "Time to change the litter (again every 10 more visits)");
    pref(c, "nVac", "The vacuum didn't start");
    pref(c, "nOff", "The sensor goes offline while I'm home");
    c.addView(button("Sounds and style…", false, v -> startActivity(new Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
        .putExtra(Settings.EXTRA_APP_PACKAGE, getPackageName()))), margins(-2, -2, 0, 8, 0));

    // History
    c = card(col);
    c.addView(heading("Past changes"));
    histV = text("", 15, FG, false);
    c.addView(histV);

    // Sensor
    c = card(col);
    c.addView(heading("Sensor"));
    sensorV = text("", 14, DIM, false);
    c.addView(sensorV);
    row = row(c);
    row.addView(button("Find sensor", false, v -> {
      toast("Looking for the sensor…");
      LitterService.find(this, ip -> {
        toast(ip == null ? "Not found. Is the phone on the home Wi-Fi?" : "Found it at " + ip);
        render();
      });
    }), weight());
    row.addView(button("Web page", false, v -> startActivity(new Intent(Intent.ACTION_VIEW,
        Uri.parse("http://" + LitterService.host(this) + "/")))), weight());
    batteryB = button("Keep running in the background", false, v -> startActivity(
        new Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:" + getPackageName()))));
    c.addView(batteryB, margins(-1, -2, 0, 8, 0));
    c.addView(heading("Log"), margins(-1, -2, 0, 14, 0));
    logV = text("", 13, DIM, false);
    c.addView(logV);

    ScrollView sv = new ScrollView(this);
    sv.setBackgroundColor(BG);
    sv.setFocusableInTouchMode(true);  // open at the top, not on the first number box
    sv.setDescendantFocusability(ViewGroup.FOCUS_BEFORE_DESCENDANTS);
    sv.addView(col);
    sv.requestFocus();
    return sv;
  }

  // ---------------------------------------------------------------- showing a report

  private void render() {
    Status s = LitterService.last;
    boolean live = LitterService.live;
    stateV.setText(live ? "● Live" : LitterService.state);
    stateV.setTextColor(live ? GREEN : DIM);
    stateV.setBackground(round(BTN, 12));
    PowerManager pm = getSystemService(PowerManager.class);
    batteryB.setVisibility(pm.isIgnoringBatteryOptimizations(getPackageName()) ? View.GONE : View.VISIBLE);
    if (s == null) {
      subV.setText("Waiting for the sensor. The phone needs to be on the home Wi-Fi.");
      sensorV.setText("Sensor address: " + LitterService.host(this));
      return;
    }
    bigV.setText(s.since + "");
    android.text.SpannableString big = new android.text.SpannableString(s.since + "  / " + s.thr);
    big.setSpan(new android.text.style.RelativeSizeSpan(0.4f), String.valueOf(s.since).length(), big.length(), 0);
    big.setSpan(new android.text.style.ForegroundColorSpan(DIM), String.valueOf(s.since).length(), big.length(), 0);
    bigV.setText(big);
    subV.setText(s.changed > 0
        ? "visits since the litter was changed " + LitterService.dateOf(s.changed) + " (" + ago(s.changed, s) + ")"
        : "visits counted so far. Tap \"Litter changed\" when you change it.");
    float p = Math.min(1f, s.since / (float) s.thr);
    int color = s.due() ? RED : p >= 0.8f ? AMBER : GREEN;
    bar.setMax(s.thr);
    bar.setProgress(Math.min(s.since, s.thr));
    bar.setProgressTintList(ColorStateList.valueOf(color));
    if (s.due()) {
      etaV.setText("Time to change the litter");
      etaV.setTextColor(0xFFFF8A80);
    } else {
      etaV.setText(s.eta >= 0 ? LitterService.etaText(s, "").substring(0, 1).toUpperCase()
          + LitterService.etaText(s, "").substring(1) + String.format(" at %.1f visits a day", s.rate)
          : "Learning how often the cat goes…");
      etaV.setTextColor(DIM);
    }
    undoB.setVisibility(s.hist != null && s.hist.length > 0 ? View.VISIBLE : View.GONE);

    todayV.setText("Today: " + plural(s.today, "visit")
        + (s.lastVisit > 0 ? " · last one " + LitterService.timeOf(s.lastVisit) + " (" + ago(s.lastVisit, s) + ")" : ""));
    bars.set(s.days);
    renderTest(s);

    vacV.setText(s.status);
    vacLastV.setText("Last vacuum: " + s.last);
    resumeB.setEnabled(s.paused > 0);
    resumeB.setAlpha(s.paused > 0 ? 1f : 0.4f);

    if (!rulesDirty) fillRules(s.rules);

    if (s.hist != null) {
      StringBuilder h = new StringBuilder();
      for (long[] e : s.hist) {
        if (h.length() > 0) h.append('\n');
        h.append(e[0] > 0 ? LitterService.dateOf(e[0]) + " → " : "Until ").append(LitterService.dateOf(e[1]))
            .append(": ").append(plural((int) e[2], "visit"));
        if (e[0] > 0) h.append(" in ").append(plural((int) Math.max(1, Math.round((e[1] - e[0]) / 86400.0)), "day"));
      }
      histV.setText(h.length() > 0 ? h : "None yet");
    }
    if (s.logT != null) {
      StringBuilder l = new StringBuilder();
      for (int i = 0; i < Math.min(10, s.logT.length); i++) {
        if (i > 0) l.append('\n');
        l.append(s.logT[i] > 0 ? LitterService.timeOf(s.logT[i]) : "--:--").append("  ").append(s.logM[i]);
      }
      logV.setText(l);
    }
    sensorV.setText("At " + LitterService.host(this) + " · firmware v" + s.fw + " · up " + plural((int) (s.up / 3600), "hour")
        + "\nWi-Fi signal " + s.rssi + " dBm · " + s.total + " visits counted in all");
  }

  private void fillRules(Status.Rules r) {
    filling = true;
    rVac.setChecked(r.vac != 0);
    rQuiet.setText(r.quiet + "");
    rCool.setText(r.cool + "");
    rIgnore.setText(r.ignore + "");
    rGap.setText(r.gap + "");
    rCpause.setText(r.cpause + "");
    rThr.setText(r.thr + "");
    rNight.setChecked(r.night != 0);
    nightStart = r.ns;
    nightEnd = r.ne;
    rFrom.setText(clock(nightStart));
    rTo.setText(clock(nightEnd));
    filling = false;
  }

  // ---------------------------------------------------------------- actions

  private void saveRules() {
    Status.Rules r = new Status.Rules();
    try {
      r.vac = rVac.isChecked() ? 1 : 0;
      r.quiet = num(rQuiet, 1, 120, "Wait after the cat leaves");
      r.cool = num(rCool, 0, 720, "One run every");
      r.ignore = num(rIgnore, 0, 180, "Ignore motion after a run");
      r.gap = num(rGap, 1, 60, "New visit after");
      r.cpause = num(rCpause, 0, 120, "Stop counting after a change");
      r.thr = num(rThr, 5, 500, "Change the litter at");
    } catch (IllegalArgumentException e) {
      toast(e.getMessage());
      return;
    }
    r.night = rNight.isChecked() ? 1 : 0;
    r.ns = nightStart;
    r.ne = nightEnd;
    rulesDirty = false;
    send("/settings?" + r.query(), "Rules saved on the sensor");
  }

  private int num(EditText e, int lo, int hi, String what) {
    int v;
    try {
      v = Integer.parseInt(e.getText().toString().trim());
    } catch (NumberFormatException x) {
      throw new IllegalArgumentException(what + ": type a number");
    }
    if (v < lo || v > hi) throw new IllegalArgumentException(what + ": " + lo + " to " + hi);
    return v;
  }

  private void pickTime(boolean start) {
    int m = start ? nightStart : nightEnd;
    new TimePickerDialog(this, (tp, h, min) -> {
      if (start) nightStart = h * 60 + min; else nightEnd = h * 60 + min;
      rFrom.setText(clock(nightStart));
      rTo.setText(clock(nightEnd));
      rulesDirty = true;
    }, m / 60, m % 60, DateFormat.is24HourFormat(this)).show();
  }

  static final String TEST_HELP = "See live when the sensor goes off: walk past the box, then reach into it. "
      + "The phone buzzes on each trigger. Nothing is counted and the vacuum won't run during the test.";

  private long testLeft(Status s) {
    return s.test <= 0 ? 0 : s.test - (System.currentTimeMillis() - s.receivedAt) / 1000;
  }

  private void toggleTest() {
    Status s = LitterService.last;
    boolean on = s != null && testLeft(s) > 0;
    if (!on) { testLog.clear(); lastPir = -1; }
    send(on ? "/test?m=0" : "/test?m=10", on ? "Test stopped" : "Test on for 10 minutes");
  }

  private void renderTest(Status s) {
    long left = testLeft(s);
    testV.removeCallbacks(testTick);
    if (left <= 0) {
      lastPir = -1;
      testV.setVisibility(View.GONE);
      testInfoV.setText(testLog.isEmpty() ? TEST_HELP : "Test over. Last results:");
      testLogV.setVisibility(testLog.isEmpty() ? View.GONE : View.VISIBLE);
      testB.setText("Start 10-min test");
      return;
    }
    if (lastPir != -1 && s.pir != lastPir) {
      String t = java.text.DateFormat.getTimeInstance(java.text.DateFormat.MEDIUM).format(new java.util.Date());
      if (s.pir == 1) {
        pirOnAt = SystemClock.elapsedRealtime();
        testLog.add(0, t + "  MOTION #" + s.testHits);
        buzz();
      } else {
        testLog.add(0, t + "  clear (held " + Math.max(1, (SystemClock.elapsedRealtime() - pirOnAt) / 1000) + " s)");
      }
      while (testLog.size() > 10) testLog.remove(testLog.size() - 1);
    }
    lastPir = s.pir;
    boolean m = s.pir == 1;
    testV.setVisibility(View.VISIBLE);
    testV.setText(m ? "● MOTION" : "○ clear");
    testV.setTextColor(m ? 0xFFFFFFFF : GREEN);
    testV.setBackground(round(m ? RED : BTN, 12));
    testInfoV.setText(plural(s.testHits, "trigger") + " so far · " + ((left + 59) / 60) + " min left");
    testLogV.setText(testLog.isEmpty() ? "Waiting for motion…" : String.join("\n", testLog));
    testLogV.setVisibility(View.VISIBLE);
    testB.setText("Stop test");
    testV.postDelayed(testTick, 15000);  // keeps the minutes left current
  }

  private void buzz() {
    android.os.Vibrator v = getSystemService(android.os.Vibrator.class);
    if (v != null) v.vibrate(android.os.VibrationEffect.createOneShot(250, android.os.VibrationEffect.DEFAULT_AMPLITUDE));
    try {
      android.media.ToneGenerator tg = new android.media.ToneGenerator(android.media.AudioManager.STREAM_NOTIFICATION, 70);
      tg.startTone(android.media.ToneGenerator.TONE_PROP_BEEP, 200);
      testV.postDelayed(tg::release, 400);
    } catch (RuntimeException ignored) { }
  }

  private void send(String path, String okText) {
    LitterService.act(this, path, err -> {
      toast(err == null ? okText : err);
      render();
    });
  }

  private void confirm(String q, Runnable yes) {
    new AlertDialog.Builder(this, android.R.style.Theme_Material_Dialog_Alert)
        .setMessage(q)
        .setPositiveButton("Yes", (d, w) -> yes.run())
        .setNegativeButton("Cancel", null)
        .show();
  }

  // ---------------------------------------------------------------- small helpers

  private String clock(int m) {
    java.util.Calendar c = java.util.Calendar.getInstance();
    c.set(java.util.Calendar.HOUR_OF_DAY, m / 60);
    c.set(java.util.Calendar.MINUTE, m % 60);
    return DateFormat.getTimeFormat(this).format(c.getTime());
  }

  static String plural(int n, String w) { return n + " " + w + (n == 1 ? "" : "s"); }

  static String ago(long t, Status s) {
    long now = s.now > 0 ? s.now + (System.currentTimeMillis() - s.receivedAt) / 1000 : System.currentTimeMillis() / 1000;
    long d = Math.max(0, now - t);
    if (d < 90) return "just now";
    if (d < 5400) return Math.round(d / 60.0) + " min ago";
    if (d < 129600) return plural((int) Math.round(d / 3600.0), "hour") + " ago";
    return plural((int) Math.round(d / 86400.0), "day") + " ago";
  }

  private void toast(String t) { Toast.makeText(this, t, Toast.LENGTH_SHORT).show(); }

  private int dp(int v) { return Math.round(v * getResources().getDisplayMetrics().density); }

  private GradientDrawable round(int color, int radiusDp) {
    GradientDrawable g = new GradientDrawable();
    g.setColor(color);
    g.setCornerRadius(dp(radiusDp));
    return g;
  }

  private LinearLayout.LayoutParams margins(int w, int h, int top, int topDp, int bottomDp) {
    LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(w, h);
    lp.topMargin = dp(topDp) + top;
    lp.bottomMargin = dp(bottomDp);
    return lp;
  }

  private LinearLayout.LayoutParams weight() {
    LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, -2, 1);
    lp.setMarginEnd(dp(8));
    return lp;
  }

  private LinearLayout card(LinearLayout parent) {
    LinearLayout c = new LinearLayout(this);
    c.setOrientation(LinearLayout.VERTICAL);
    c.setPadding(dp(16), dp(14), dp(16), dp(16));
    c.setBackground(round(CARD, 16));
    parent.addView(c, margins(-1, -2, 0, 0, 12));
    return c;
  }

  private LinearLayout row(LinearLayout parent) {
    LinearLayout r = new LinearLayout(this);
    r.setGravity(Gravity.CENTER_VERTICAL);
    parent.addView(r, margins(-1, -2, 0, 8, 0));
    return r;
  }

  private TextView text(String s, float sp, int color, boolean bold) {
    TextView t = new TextView(this);
    t.setText(s);
    t.setTextSize(sp);
    t.setTextColor(color);
    if (bold) t.setTypeface(Typeface.DEFAULT_BOLD);
    t.setPadding(0, 0, dp(6), 0);
    return t;
  }

  private TextView heading(String s) {
    TextView t = text(s.toUpperCase(), 13, DIM, true);
    t.setLetterSpacing(0.06f);
    t.setPadding(0, 0, 0, dp(6));
    return t;
  }

  private Button button(String label, boolean primary, View.OnClickListener l) {
    Button b = new Button(this);
    b.setText(label);
    b.setAllCaps(false);
    b.setTextSize(15);
    b.setTextColor(primary ? 0xFF06150E : FG);
    b.setTypeface(primary ? Typeface.DEFAULT_BOLD : Typeface.DEFAULT);
    b.setBackground(round(primary ? GREEN : BTN, 12));
    b.setStateListAnimator(null);
    b.setMinHeight(dp(46));
    b.setPadding(dp(10), 0, dp(10), 0);
    b.setOnClickListener(l);
    return b;
  }

  private Switch toggle(LinearLayout parent, String label) {
    Switch s = new Switch(this);
    s.setText(label);
    s.setTextSize(15);
    s.setTextColor(FG);
    s.setPadding(0, dp(6), 0, dp(6));
    s.setOnCheckedChangeListener((v, on) -> { if (!filling) rulesDirty = true; });
    parent.addView(s, margins(-1, -2, 0, 4, 0));
    return s;
  }

  private void pref(LinearLayout parent, String key, String label) {
    SharedPreferences p = LitterService.prefs(this);
    Switch s = new Switch(this);
    s.setText(label);
    s.setTextSize(15);
    s.setTextColor(FG);
    s.setPadding(0, dp(6), 0, dp(6));
    s.setChecked(p.getBoolean(key, true));
    s.setOnCheckedChangeListener((v, on) -> p.edit().putBoolean(key, on).apply());
    parent.addView(s, margins(-1, -2, 0, 4, 0));
  }

  private EditText number(LinearLayout parent, String label, String unit) {
    LinearLayout r = row(parent);
    r.addView(text(label, 15, FG, false), new LinearLayout.LayoutParams(0, -2, 1));
    EditText e = new EditText(this);
    e.setInputType(InputType.TYPE_CLASS_NUMBER);
    e.setTextColor(FG);
    e.setTextSize(15);
    e.setGravity(Gravity.CENTER);
    e.setBackground(round(BG, 8));
    e.setPadding(dp(6), dp(8), dp(6), dp(8));
    e.setSelectAllOnFocus(true);
    e.addTextChangedListener(new TextWatcher() {
      @Override public void beforeTextChanged(CharSequence s, int a, int b, int c) {}
      @Override public void onTextChanged(CharSequence s, int a, int b, int c) {}
      @Override public void afterTextChanged(Editable s) { if (!filling) rulesDirty = true; }
    });
    r.addView(e, new LinearLayout.LayoutParams(dp(64), ViewGroup.LayoutParams.WRAP_CONTENT));
    TextView u = text(unit, 14, DIM, false);
    u.setPadding(dp(8), 0, 0, 0);
    u.setMinWidth(dp(70));
    r.addView(u);
    return e;
  }
}
