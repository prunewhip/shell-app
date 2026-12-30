package home.litterbox;

import android.content.Context;
import android.net.ConnectivityManager;
import android.net.LinkProperties;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.net.RouteInfo;
import android.net.nsd.NsdManager;
import android.net.nsd.NsdServiceInfo;
import android.os.Build;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

/** Talking to the sensor on the home Wi-Fi. Everything is bound to the Wi-Fi network, so it works
 *  even when Android routes other traffic over mobile data, and never leaves the home network. */
final class Net {
  static final int EVENT_PORT = 81;

  private Net() {}

  /** The phone's current Wi-Fi network, or null. */
  static Network wifi(Context c) {
    ConnectivityManager cm = c.getSystemService(ConnectivityManager.class);
    for (Network n : cm.getAllNetworks()) {
      NetworkCapabilities nc = cm.getNetworkCapabilities(n);
      if (nc != null && nc.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)) return n;
    }
    return null;
  }

  /** The IPv4 default gateway of a network: how we tell the home Wi-Fi from others without location access. */
  static String gatewayOf(LinkProperties lp) {
    if (lp == null) return null;
    for (RouteInfo r : lp.getRoutes()) {
      InetAddress g = r.getGateway();
      if (r.isDefaultRoute() && g instanceof Inet4Address && !g.isAnyLocalAddress()) return g.getHostAddress();
    }
    return null;
  }

  /** GET (or POST with an empty body) http://host/path on the given network; returns the body. */
  static String request(Network net, String host, String path, boolean post) throws IOException {
    if (net == null) throw new IOException("not on Wi-Fi");
    URL u = new URL("http://" + host + path);
    HttpURLConnection c = (HttpURLConnection) net.openConnection(u);
    try {
      c.setConnectTimeout(5000);
      c.setReadTimeout(20000);  // "Run now" waits for the vacuum service to answer
      c.setUseCaches(false);
      if (post) {
        c.setRequestMethod("POST");
        c.setDoOutput(true);
        c.setFixedLengthStreamingMode(0);
        c.getOutputStream().close();
      }
      int code = c.getResponseCode();
      if (code != 200) throw new IOException("HTTP " + code);
      try (InputStream in = c.getInputStream()) {
        ByteArrayOutputStream b = new ByteArrayOutputStream();
        byte[] buf = new byte[4096];
        for (int n; (n = in.read(buf)) > 0; ) b.write(buf, 0, n);
        return new String(b.toByteArray(), StandardCharsets.UTF_8);
      }
    } finally {
      c.disconnect();
    }
  }

  /** Looks for the sensor's "_litter._tcp" mDNS service on the Wi-Fi; returns its IP or null. */
  static String discover(Context c, Network net, long timeoutMs) {
    NsdManager nsd = c.getSystemService(NsdManager.class);
    final String[] found = {null};
    final CountDownLatch done = new CountDownLatch(1);
    final boolean[] resolving = {false};
    NsdManager.DiscoveryListener dl = new NsdManager.DiscoveryListener() {
      @Override public void onServiceFound(NsdServiceInfo info) {
        synchronized (resolving) {
          if (resolving[0]) return;
          resolving[0] = true;
        }
        nsd.resolveService(info, new NsdManager.ResolveListener() {
          @Override public void onServiceResolved(NsdServiceInfo r) {
            InetAddress a = r.getHost();
            if (a != null) found[0] = a.getHostAddress();
            done.countDown();
          }
          @Override public void onResolveFailed(NsdServiceInfo r, int err) {
            synchronized (resolving) { resolving[0] = false; }
          }
        });
      }
      @Override public void onStartDiscoveryFailed(String t, int err) { done.countDown(); }
      @Override public void onStopDiscoveryFailed(String t, int err) {}
      @Override public void onDiscoveryStarted(String t) {}
      @Override public void onDiscoveryStopped(String t) {}
      @Override public void onServiceLost(NsdServiceInfo info) {}
    };
    try {
      if (Build.VERSION.SDK_INT >= 33 && net != null) {
        nsd.discoverServices("_litter._tcp", NsdManager.PROTOCOL_DNS_SD, net, Runnable::run, dl);
      } else {
        nsd.discoverServices("_litter._tcp", NsdManager.PROTOCOL_DNS_SD, dl);
      }
      done.await(timeoutMs, TimeUnit.MILLISECONDS);
    } catch (InterruptedException | RuntimeException ignored) {
    } finally {
      try { nsd.stopServiceDiscovery(dl); } catch (RuntimeException ignored) {}
    }
    return found[0];
  }
}
