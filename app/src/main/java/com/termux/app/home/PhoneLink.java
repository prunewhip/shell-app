package com.termux.app.home;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.RemoteInput;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.net.nsd.NsdManager;
import android.net.nsd.NsdServiceInfo;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;

import com.termux.R;

import org.json.JSONException;
import org.json.JSONObject;

import java.io.File;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.NetworkInterface;
import java.net.Socket;
import java.net.SocketException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * adb to this phone itself, without a computer: linked once with a six-digit code, typed into a notification.
 *
 * After that Shell switches wireless debugging on when something needs it, finds its port, and switches it off again
 * when nothing has used it for a while (if it was Shell that switched it on). The adb server listens on a file only
 * this app can open (ADB_SERVER_SOCKET in etc/profile.d/shell-adb.sh): on its usual port every app on the phone could
 * use the link.
 */
final class PhoneLink {

    private static final String CHANNEL = "link", WIRELESS = "adb_wifi_enabled", PHANTOM = "settings_enable_monitor_phantom_procs";
    private static final long UNUSED = 10 * 60_000;
    private static PhoneLink now;

    private final HomePanel panel;
    private final Handler main = new Handler(Looper.getMainLooper());
    private volatile int pairingPort;
    private boolean ours; // wireless debugging was switched on here
    private final Runnable check = this::endIfUnused;

    PhoneLink(HomePanel panel) {
        this.panel = panel;
        now = this;
    }

    private String[] adb(String command, int seconds) {
        return Commands.output(panel.a, "adb " + command, seconds);
    }

    private boolean maySwitch() {
        return panel.has(android.Manifest.permission.WRITE_SECURE_SETTINGS);
    }

    private boolean wirelessOn() {
        return Settings.Global.getInt(panel.a.getContentResolver(), WIRELESS, 0) == 1;
    }

    /** linked: the phone knows this app. can: Shell can switch the link on by itself. keep: Android leaves background work alone. */
    String state() throws JSONException {
        return new JSONObject().put("linked", new File(Commands.HOME, ".android/linked").exists()).put("can", maySwitch()).put("on", wirelessOn())
            .put("keep", "false".equals(Settings.Global.getString(panel.a.getContentResolver(), PHANTOM))).toString();
    }

    // ---- finding the ports, which change each time

    /** The port this phone announces for the service, or 0. Another phone's announcement does not count. */
    private int announced(String type, int seconds) {
        NsdManager nsd = (NsdManager) panel.a.getSystemService(Context.NSD_SERVICE);
        AtomicInteger port = new AtomicInteger();
        CountDownLatch done = new CountDownLatch(1);
        NsdManager.DiscoveryListener l = new NsdManager.DiscoveryListener() {
            @Override
            public void onServiceFound(NsdServiceInfo s) {
                nsd.resolveService(s, new NsdManager.ResolveListener() {
                    @Override
                    public void onServiceResolved(NsdServiceInfo r) {
                        try {
                            if (r.getHost() == null || NetworkInterface.getByInetAddress(r.getHost()) == null) return;
                            port.set(r.getPort());
                            done.countDown();
                        } catch (SocketException e) {
                            // not this phone
                        }
                    }

                    @Override public void onResolveFailed(NsdServiceInfo r, int e) { }
                });
            }

            @Override public void onStartDiscoveryFailed(String t, int e) { done.countDown(); }
            @Override public void onStopDiscoveryFailed(String t, int e) { }
            @Override public void onDiscoveryStarted(String t) { }
            @Override public void onDiscoveryStopped(String t) { }
            @Override public void onServiceLost(NsdServiceInfo s) { }
        };
        try {
            nsd.discoverServices(type, NsdManager.PROTOCOL_DNS_SD, l);
            //noinspection ResultOfMethodCallIgnored
            done.await(seconds, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } finally {
            try {
                nsd.stopServiceDiscovery(l);
            } catch (IllegalArgumentException e) {
                // it never started
            }
        }
        return port.get();
    }

    /** Open ports in the range Android takes them from, when nothing is announced (some routers swallow that). */
    private static List<Integer> openPorts() {
        List<Integer> found = Collections.synchronizedList(new ArrayList<>());
        AtomicInteger next = new AtomicInteger(30000);
        Thread[] all = new Thread[8];
        for (int i = 0; i < all.length; i++) {
            all[i] = new Thread(() -> {
                for (int p; (p = next.getAndIncrement()) < 61000; ) {
                    try (Socket s = new Socket()) {
                        s.connect(new InetSocketAddress("127.0.0.1", p), 200);
                        found.add(p);
                    } catch (IOException e) {
                        // closed
                    }
                }
            });
            all[i].start();
        }
        try {
            for (Thread t : all) t.join();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
        return found;
    }

    private List<Integer> ports(String type, int seconds) {
        int p = announced(type, seconds);
        return p > 0 ? Collections.singletonList(p) : openPorts();
    }

    // ---- linking, once

    /** Opens the right settings screen, with the place for the code in a notification: that dialog closes when it is left. */
    void pair() {
        pairingPort = 0;
        ask("1. Turn on Wireless debugging and open it.\n2. Tap “Pair device with pairing code”.\n3. Pull this down and type the code here.");
        try {
            panel.a.startActivity(new Intent(Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS).putExtra(":settings:fragment_args_key", "toggle_adb_wireless"));
        } catch (RuntimeException e) {
            panel.toast("Turn on Developer options first: Settings > About phone > Software information > tap Build number 7 times");
        }
        panel.pool.execute(() -> {
            int p = announced("_adb-tls-pairing._tcp", 300);
            if (p > 0) { pairingPort = p; ask("Type the 6 digits from the screen here."); }
        });
    }

    private void ask(String text) {
        Intent i = new Intent(panel.a, Receiver.class).setAction("code");
        PendingIntent answer = PendingIntent.getBroadcast(panel.a, 1, i, PendingIntent.FLAG_MUTABLE | PendingIntent.FLAG_UPDATE_CURRENT); // Android writes the answer into it
        Notification.Action type = new Notification.Action.Builder(null, "Type the code", answer)
            .addRemoteInput(new RemoteInput.Builder("code").setLabel("6 digits").build()).build();
        show("Link Shell to this phone", text, type);
    }

    private void show(String title, String text, Notification.Action action) {
        panel.main(() -> {
            NotificationManager m = (NotificationManager) panel.a.getSystemService(Context.NOTIFICATION_SERVICE);
            m.createNotificationChannel(new NotificationChannel(CHANNEL, "Linking to this phone", NotificationManager.IMPORTANCE_HIGH));
            Notification.Builder b = new Notification.Builder(panel.a, CHANNEL).setSmallIcon(R.drawable.ic_service_notification).setContentTitle(title)
                .setContentText(text).setStyle(new Notification.BigTextStyle().bigText(text)).setOnlyAlertOnce(true).setAutoCancel(true);
            if (action != null) b.addAction(action);
            m.notify(CHANNEL, 1, b.build());
        });
    }

    private void code(String typed) {
        String code = typed.replaceAll("\\D", "");
        if (code.length() != 6) { ask("The code has 6 digits. Type it again."); return; }
        show("Link Shell to this phone", "Linking…", null);
        String last = "";
        for (int p : pairingPort > 0 ? Collections.singletonList(pairingPort) : openPorts()) {
            last = adb("pair 127.0.0.1:" + p + " " + code, 15)[1];
            if (!last.contains("Successfully paired")) continue;
            Commands.output(panel.a, "touch ~/.android/linked", 5);
            String wrong = connect();
            show(wrong.isEmpty() ? "Shell is linked to this phone" : "Linked, but not connected yet", wrong.isEmpty() ? "You will not need the code again. Go back to Shell." : wrong, null);
            return;
        }
        ask("That did not work. Tap “Pair device with pairing code” again for a new code, and type it here.");
    }

    // ---- using it

    private boolean connected() {
        return adb("devices", 15)[1].matches("(?s).*127\\.0\\.0\\.1:\\d+\\tdevice.*");
    }

    /** Makes `adb shell` work here; "" or why it does not. */
    synchronized String connect() {
        main.removeCallbacks(check);
        main.postDelayed(check, UNUSED);
        if (connected()) return "";
        if (!wirelessOn()) {
            if (!maySwitch()) return "Turn on Wireless debugging in Developer options.";
            Settings.Global.putInt(panel.a.getContentResolver(), WIRELESS, 1);
            ours = true;
            try {
                Thread.sleep(1200);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            if (!wirelessOn()) return "Android did not allow wireless debugging on this Wi-Fi. It needs a Wi-Fi network, and asks once for each new one.";
        }
        for (int p : ports("_adb-tls-connect._tcp", 4)) {
            String to = "127.0.0.1:" + p;
            if (adb("connect " + to, 12)[1].contains("connected to") && connected()) {
                if (!maySwitch()) adb("shell pm grant " + panel.a.getPackageName() + " " + android.Manifest.permission.WRITE_SECURE_SETTINGS, 15);
                return "";
            }
            adb("disconnect " + to, 5); // no "offline" entry stays behind
        }
        return "Wireless debugging is on, but this phone does not know Shell. Link it once more.";
    }

    synchronized void end() {
        main.removeCallbacks(check);
        adb("kill-server", 10);
        if (ours && maySwitch()) Settings.Global.putInt(panel.a.getContentResolver(), WIRELESS, 0);
        ours = false;
    }

    private void endIfUnused() {
        panel.pool.execute(() -> {
            if (panel.parts.usesAdb()) main.postDelayed(check, UNUSED); else end();
        });
    }

    /** What Shell needs from Android, all at once instead of one screen for each. */
    String allowAll() throws IOException {
        String wrong = connect();
        if (!wrong.isEmpty()) throw new IOException(wrong);
        String me = panel.a.getPackageName();
        String[] r = adb("shell '"
            + "for p in RECORD_AUDIO POST_NOTIFICATIONS READ_EXTERNAL_STORAGE WRITE_EXTERNAL_STORAGE; do pm grant " + me + " android.permission.$p; done; "
            + "appops set " + me + " MANAGE_EXTERNAL_STORAGE allow; appops set " + me + " SYSTEM_ALERT_WINDOW allow; "
            + "cmd deviceidle whitelist +" + me + " >/dev/null'", 40);
        if (!"0".equals(r[0])) throw new IOException(r[1].trim());
        return "{}";
    }

    /** Android ends programs of an app that has more than 32 of them, or that use much power in the background: not any more. */
    String keepWork(boolean on) throws IOException {
        String wrong = connect();
        if (!wrong.isEmpty()) throw new IOException(wrong);
        String[] r = adb("shell settings " + (on ? "put global " + PHANTOM + " false" : "delete global " + PHANTOM), 15);
        if (!"0".equals(r[0])) throw new IOException(r[1].trim());
        return "{}";
    }

    void destroy() {
        main.removeCallbacksAndMessages(null);
        if (now == this) now = null;
    }

    /** Not exported: the notification's answer, and `adb-on` in the terminal. */
    public static final class Receiver extends BroadcastReceiver {
        @Override
        public void onReceive(Context c, Intent i) {
            PhoneLink link = now;
            if (link == null) return;
            Bundle typed = RemoteInput.getResultsFromIntent(i);
            String action = String.valueOf(i.getAction());
            link.panel.pool.execute(() -> {
                if (action.equals("code") && typed != null) link.code(String.valueOf(typed.getCharSequence("code")));
                else if (action.equals("on")) { String wrong = link.connect(); if (!wrong.isEmpty()) link.panel.toast(wrong); }
                else if (action.equals("off")) link.end();
            });
        }
    }
}
