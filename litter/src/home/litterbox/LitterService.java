package home.litterbox;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.ServiceInfo;
import android.net.ConnectivityManager;
import android.net.LinkProperties;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.net.NetworkRequest;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.PowerManager;
import android.os.SystemClock;
import android.util.Log;
import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.text.DateFormat;
import java.util.Date;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Consumer;
import org.json.JSONException;

/**
 * Keeps a live connection to the litter-box sensor while the phone is on the home Wi-Fi
 * (http://sensor:81/events: a report on every visit and every 90 s) and turns the reports into
 * notifications. Only talks to the sensor on the local network; nothing goes to the internet.
 */
public class LitterService extends Service {
  static final String TAG = "LitterBox";
  static final String CH_STATUS = "status", CH_VISIT = "visits", CH_DUE = "change", CH_ALERT = "alerts";
  static final int ID_STATUS = 1, ID_VISIT = 2, ID_DUE = 3, ID_VAC = 4, ID_OFF = 5;
  static final String DEFAULT_HOST = "192.168.4.32";
  static final long READ_TIMEOUT_MS = 4 * 60_000L;   // the sensor sends something every 90 s
  static final long STALE_MS = 5 * 60_000L;          // watchdog: reconnect if silent this long
  static final long OFFLINE_MS = 20 * 60_000L;       // at home and no word this long: tell the user

  static volatile LitterService instance;
  static volatile Status last;
  static volatile String state = "Starting…";
  static volatile boolean live;
  static final CopyOnWriteArrayList<Runnable> listeners = new CopyOnWriteArrayList<>();
  static final Handler main = new Handler(Looper.getMainLooper());

  private final Object lock = new Object();
  private boolean kicked;
  private ConnectivityManager cm;
  private NotificationManager nm;
  private SharedPreferences prefs;
  private PowerManager.WakeLock wake;
  private volatile Network wifi;
  private volatile String wifiGateway;
  private volatile Socket sock;
  private volatile boolean running;
  private volatile long lastMsg;       // elapsedRealtime of the last report
  private volatile long homeFailSince; // elapsedRealtime when reaching the sensor at home started failing
  private int fails;
  private String shownTitle, shownText;

  static SharedPreferences prefs(Context c) { return c.getSharedPreferences("litter", MODE_PRIVATE); }
  static String host(Context c) { return prefs(c).getString("host", DEFAULT_HOST); }

  static void start(Context c) {
    try {
      c.startForegroundService(new Intent(c, LitterService.class));
    } catch (RuntimeException e) {
      Log.w(TAG, "can't start the service now", e);
    }
  }

  // ---------------------------------------------------------------- lifecycle

  @Override public void onCreate() {
    super.onCreate();
    instance = this;
    cm = getSystemService(ConnectivityManager.class);
    nm = getSystemService(NotificationManager.class);
    prefs = prefs(this);
    wake = getSystemService(PowerManager.class).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "litterbox:net");
    wake.setReferenceCounted(false);
    makeChannels(this);
    startForeground(ID_STATUS, statusNote(), ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE);
    running = true;
    cm.registerNetworkCallback(
        new NetworkRequest.Builder().addTransportType(NetworkCapabilities.TRANSPORT_WIFI).build(), netCb);
    Thread t = new Thread(this::loop, "litter-stream");
    t.setDaemon(true);
    t.start();
    Events.scheduleWatchdog(this);
  }

  @Override public int onStartCommand(Intent intent, int flags, int id) {
    kick();
    return START_STICKY;
  }

  @Override public IBinder onBind(Intent intent) { return null; }

  @Override public void onDestroy() {
    running = false;
    instance = null;
    live = false;
    try { cm.unregisterNetworkCallback(netCb); } catch (RuntimeException ignored) {}
    closeSock();
    kick();
    super.onDestroy();
  }

  private final ConnectivityManager.NetworkCallback netCb = new ConnectivityManager.NetworkCallback() {
    @Override public void onAvailable(Network n) {
      wifi = n;
      wifiGateway = Net.gatewayOf(cm.getLinkProperties(n));
      kick();
    }
    @Override public void onLinkPropertiesChanged(Network n, LinkProperties lp) {
      if (n.equals(wifi)) wifiGateway = Net.gatewayOf(lp);
    }
    @Override public void onLost(Network n) {
      if (n.equals(wifi)) {
        wifi = null;
        wifiGateway = null;
        closeSock();
        kick();
      }
    }
  };

  // ---------------------------------------------------------------- connection

  private void loop() {
    while (running) {
      Network net = wifi;
      if (net == null) {
        homeFailSince = 0;
        setLive(false, "Not on Wi-Fi");
        pause(0);
        continue;
      }
      String host = host(this);
      try {
        if (!live) setLive(false, "Connecting…");
        stream(net, host);
        setLive(false, "Reconnecting…");
      } catch (IOException e) {
        Log.i(TAG, "stream " + host + ": " + e);
        if (!running) break;
        fails++;
        boolean home = atHome();
        if (home && homeFailSince == 0) homeFailSince = SystemClock.elapsedRealtime();
        setLive(false, wifi == null ? "Not on Wi-Fi" : home || !prefs.contains("gw")
            ? "Can't reach the litter box" : "Away from home");
        if (fails % 2 == 0 && wifi == net && (home || !prefs.contains("gw"))) {  // maybe it got a new IP
          hold(20_000);
          String found = Net.discover(this, net, 8000);
          if (found != null && !found.equals(host)) {
            Log.i(TAG, "sensor found at " + found);
            prefs.edit().putString("host", found).apply();
            continue;
          }
        }
        checkOffline();
      }
      if (running) pause(Math.min(5 * 60_000L, 5_000L << Math.min(fails, 6)));
    }
  }

  private void stream(Network net, String host) throws IOException {
    Socket s = net.getSocketFactory().createSocket();
    sock = s;
    try {
      hold(15_000);
      s.connect(new InetSocketAddress(net.getByName(host), Net.EVENT_PORT), 6000);
      s.setSoTimeout((int) READ_TIMEOUT_MS);
      s.setKeepAlive(true);
      OutputStream out = s.getOutputStream();
      out.write(("GET /events HTTP/1.1\r\nHost: " + host + "\r\nAccept: text/event-stream\r\n\r\n")
          .getBytes(StandardCharsets.US_ASCII));
      out.flush();
      BufferedReader in = new BufferedReader(new InputStreamReader(s.getInputStream(), StandardCharsets.UTF_8));
      String line = in.readLine();
      if (line == null || !line.startsWith("HTTP/1.1 200")) throw new IOException("not the sensor: " + line);
      while ((line = in.readLine()) != null && !line.isEmpty()) { /* headers */ }
      while (running && (line = in.readLine()) != null) {
        if (line.startsWith("data: ")) {
          hold(5_000);
          onReport(line.substring(6));
        }
      }
    } finally {
      sock = null;
      try { s.close(); } catch (IOException ignored) {}
    }
  }

  private void onReport(String json) {
    Status s;
    try {
      s = Status.parse(json);
    } catch (JSONException e) {
      Log.w(TAG, "bad report", e);
      return;
    }
    lastMsg = SystemClock.elapsedRealtime();
    fails = 0;
    homeFailSince = 0;
    SharedPreferences.Editor ed = prefs.edit().putLong("seenAt", System.currentTimeMillis());
    if (wifiGateway != null) ed.putString("gw", wifiGateway);
    ed.apply();
    last = s.withDetailsFrom(last);
    alerts(s);
    setLive(true, "Connected");
  }

  private boolean atHome() {
    String gw = wifiGateway, home = prefs.getString("gw", null);
    return wifi != null && home != null && home.equals(gw);
  }

  /** Called by the watchdog alarm (every ~15 min, even in Doze). */
  void watchdog() {
    hold(30_000);
    if (wifi != null && live && SystemClock.elapsedRealtime() - lastMsg > STALE_MS) {
      Log.i(TAG, "watchdog: no report for a while, reconnecting");
      closeSock();
    }
    checkOffline();
    kick();
  }

  private void checkOffline() {
    long seen = prefs.getLong("seenAt", 0);
    if (seen == 0 || homeFailSince == 0 || !atHome()) return;
    boolean gone = System.currentTimeMillis() - seen >= OFFLINE_MS
        && SystemClock.elapsedRealtime() - homeFailSince >= 10 * 60_000L;
    if (gone && !prefs.getBoolean("offNote", false)) {
      prefs.edit().putBoolean("offNote", true).apply();
      if (prefs.getBoolean("nOff", true)) {
        post(ID_OFF, CH_ALERT, "Litter box sensor is offline",
            "No word from it since " + timeOf(seen / 1000) + ". Check that it has power.", null);
      }
    }
  }

  private void pause(long ms) {
    synchronized (lock) {
      if (!kicked) {
        try { lock.wait(ms); } catch (InterruptedException ignored) {}
      }
      kicked = false;
    }
  }

  void kick() {
    synchronized (lock) {
      kicked = true;
      lock.notifyAll();
    }
  }

  private void closeSock() {
    Socket s = sock;
    if (s != null) try { s.close(); } catch (IOException ignored) {}
  }

  private void hold(long ms) { wake.acquire(ms); }

  // ---------------------------------------------------------------- notifications

  /** Visits, change reminder, vacuum problems, sensor back online. */
  void alerts(Status s) {
    SharedPreferences.Editor ed = prefs.edit();
    long seenTotal = prefs.getLong("total", -1);
    if (seenTotal >= 0 && s.total > seenTotal && prefs.getBoolean("nVisit", true)) {
      int n = (int) Math.min(99, s.total - seenTotal);
      Notification.Builder b = builder(CH_VISIT, n == 1 ? "Cat visit" : n + " cat visits",
          s.since + " of " + s.thr + " visits since the litter change");
      if (s.lastVisit > 0) b.setWhen(s.lastVisit * 1000).setShowWhen(true);
      nm.notify(ID_VISIT, b.build());
    }
    ed.putLong("total", s.total);

    int dueAt = prefs.getInt("dueAt", -1);
    if (!s.due()) {
      if (dueAt >= 0) { ed.remove("dueAt"); nm.cancel(ID_DUE); }
    } else if (dueAt < 0 || s.since >= dueAt + 10) {  // at the limit, then every 10 more visits
      ed.putInt("dueAt", s.since);
      if (prefs.getBoolean("nDue", true)) {
        String since = s.changed > 0 ? " since " + dateOf(s.changed) : "";
        Notification.Builder b = builder(CH_DUE, "Time to change the litter", s.since + " visits" + since + ".");
        Intent i = new Intent(this, Events.class).setAction(Events.CHANGED);
        b.addAction(new Notification.Action.Builder(null, "Litter changed",
            PendingIntent.getBroadcast(this, 3, i, PendingIntent.FLAG_IMMUTABLE)).build());
        nm.notify(ID_DUE, b.build());
      }
    }

    if (prefs.getLong("boot", 0) != s.boot) {  // the sensor restarted: its counters start again
      ed.putLong("boot", s.boot).putInt("vacFail", 0);
      if (s.vacFail > 0) vacFailed(s);
    } else if (s.vacFail > prefs.getInt("vacFail", 0)) {
      vacFailed(s);
    }
    ed.putInt("vacFail", s.vacFail);

    if (prefs.getBoolean("offNote", false)) {
      ed.putBoolean("offNote", false);
      nm.cancel(ID_OFF);
    }
    ed.apply();
  }

  private void vacFailed(Status s) {
    if (prefs.getBoolean("nVac", true)) post(ID_VAC, CH_ALERT, "The vacuum didn't start", "Sensor says: " + s.last, null);
  }

  private void post(int id, String ch, String title, String text, Long when) {
    nm.notify(id, builder(ch, title, text).build());
  }

  private Notification.Builder builder(String ch, String title, String text) {
    return new Notification.Builder(this, ch)
        .setSmallIcon(R.drawable.ic_stat)
        .setContentTitle(title)
        .setContentText(text)
        .setStyle(new Notification.BigTextStyle().bigText(text))
        .setColor(0xFF3FB27F)
        .setAutoCancel(true)
        .setContentIntent(openApp(this));
  }

  static PendingIntent openApp(Context c) {
    Intent i = new Intent(c, MainActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_SINGLE_TOP);
    return PendingIntent.getActivity(c, 0, i, PendingIntent.FLAG_IMMUTABLE);
  }

  private Notification statusNote() {
    Status s = last;
    String title, text;
    if (s == null) {
      title = "Litter box";
      text = state;
    } else {
      title = s.due() ? "Time to change the litter (" + s.since + " visits)"
          : s.since + " of " + s.thr + " visits since the litter change";
      String lastVisit = s.lastVisit > 0 ? " · last visit " + timeOf(s.lastVisit) : "";
      text = live ? "Today " + s.today + lastVisit + etaText(s, " · ") : state;
    }
    shownTitle = title;
    shownText = text;
    Notification.Builder b = new Notification.Builder(this, CH_STATUS)
        .setSmallIcon(R.drawable.ic_stat)
        .setContentTitle(title)
        .setContentText(text)
        .setOngoing(true)
        .setOnlyAlertOnce(true)
        .setShowWhen(false)
        .setColor(0xFF3FB27F)
        .setContentIntent(openApp(this));
    if (s != null) b.setProgress(s.thr, Math.min(s.since, s.thr), false);
    return b.build();
  }

  private void setLive(boolean isLive, String st) {
    live = isLive;
    state = st;
    Notification n = statusNote();
    if (running) nm.notify(ID_STATUS, n);
    changed();
  }

  static void changed() {
    main.post(() -> { for (Runnable r : listeners) r.run(); });
  }

  static void makeChannels(Context c) {
    NotificationManager nm = c.getSystemService(NotificationManager.class);
    NotificationChannel st = new NotificationChannel(CH_STATUS, "Live count", NotificationManager.IMPORTANCE_MIN);
    st.setDescription("The always-on notification with the visit count");
    st.setShowBadge(false);
    NotificationChannel v = new NotificationChannel(CH_VISIT, "Cat visits", NotificationManager.IMPORTANCE_LOW);
    v.setDescription("Each time a cat uses the box (silent)");
    NotificationChannel d = new NotificationChannel(CH_DUE, "Time to change the litter", NotificationManager.IMPORTANCE_HIGH);
    NotificationChannel a = new NotificationChannel(CH_ALERT, "Problems", NotificationManager.IMPORTANCE_DEFAULT);
    a.setDescription("The vacuum didn't start, or the sensor is offline");
    nm.createNotificationChannel(st);
    nm.createNotificationChannel(v);
    nm.createNotificationChannel(d);
    nm.createNotificationChannel(a);
  }

  // ---------------------------------------------------------------- actions (app + notification buttons)

  /**
   * Sends a command to the sensor (e.g. "/changed", "/settings?thr=50") on a background thread;
   * done gets null on success or an error message, on the main thread.
   */
  static void act(Context c, String path, Consumer<String> done) {
    Context app = c.getApplicationContext();
    new Thread(() -> {
      String err = null;
      try {
        LitterService svc = instance;
        Network net = svc != null && svc.wifi != null ? svc.wifi : Net.wifi(app);
        Status s = null;
        for (int t = 0; ; t++) {  // a Wi-Fi blip: try again a few times before giving up
          try {
            s = Status.parse(Net.request(net, host(app), path, !path.startsWith("/api")));
            break;
          } catch (IOException e) {
            if (t >= 3) throw e;
            Thread.sleep(2000L * (t + 1));
            net = svc != null && svc.wifi != null ? svc.wifi : Net.wifi(app);
          }
        }
        last = s;
        if (svc != null) {
          svc.alerts(s);
          svc.setLive(live, state);
        } else {
          changed();
        }
      } catch (IOException | JSONException | InterruptedException e) {
        Log.i(TAG, path + ": " + e);
        err = Net.wifi(app) == null ? "Not on Wi-Fi" : "Couldn't reach the litter box";
      }
      String fe = err;
      main.post(() -> { if (done != null) done.accept(fe); });
    }, "litter-act").start();
  }

  /** Looks for the sensor again (it may have a new IP); done gets the IP or null. */
  static void find(Context c, Consumer<String> done) {
    Context app = c.getApplicationContext();
    new Thread(() -> {
      Network net = Net.wifi(app);
      String ip = net == null ? null : Net.discover(app, net, 10_000);
      if (ip != null) prefs(app).edit().putString("host", ip).apply();
      LitterService svc = instance;
      if (svc != null) { svc.closeSock(); svc.kick(); }
      main.post(() -> done.accept(ip));
    }, "litter-find").start();
  }

  // ---------------------------------------------------------------- text

  static String timeOf(long epochSec) {
    return DateFormat.getTimeInstance(DateFormat.SHORT).format(new Date(epochSec * 1000));
  }

  static String dateOf(long epochSec) {
    return new java.text.SimpleDateFormat("EEE MMM d", java.util.Locale.getDefault()).format(new Date(epochSec * 1000));
  }

  static String etaText(Status s, String sep) {
    if (s.due() || s.eta < 0) return "";
    long d = Math.round(s.eta);
    return sep + (s.eta < 1 ? "change within a day" : "about " + d + (d == 1 ? " day" : " days") + " left");
  }
}
