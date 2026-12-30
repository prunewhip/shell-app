package home.litterbox;

import android.app.AlarmManager;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.os.SystemClock;
import android.widget.Toast;

/** The watchdog alarm and the "Litter changed" notification button. */
public class Events extends BroadcastReceiver {
  static final String WATCHDOG = "home.litterbox.WATCHDOG";
  static final String CHANGED = "home.litterbox.CHANGED";

  @Override public void onReceive(Context c, Intent i) {
    String a = i.getAction();
    if (WATCHDOG.equals(a)) {
      scheduleWatchdog(c);
      LitterService s = LitterService.instance;
      if (s != null) s.watchdog(); else LitterService.start(c);
    } else if (CHANGED.equals(a)) {
      PendingResult r = goAsync();
      LitterService.act(c, "/changed", err -> {
        if (err == null) c.getSystemService(NotificationManager.class).cancel(LitterService.ID_DUE);
        Toast.makeText(c, err == null ? "Count reset: litter changed" : err, Toast.LENGTH_SHORT).show();
        r.finish();
      });
    }
  }

  /** Every ~15 minutes, also in Doze: checks the live connection and the sensor. */
  static void scheduleWatchdog(Context c) {
    AlarmManager am = c.getSystemService(AlarmManager.class);
    PendingIntent pi = PendingIntent.getBroadcast(c, 1, new Intent(c, Events.class).setAction(WATCHDOG),
        PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
    am.setAndAllowWhileIdle(AlarmManager.ELAPSED_REALTIME_WAKEUP, SystemClock.elapsedRealtime() + 15 * 60_000L, pi);
  }
}
