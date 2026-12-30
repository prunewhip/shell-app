package home.litterbox;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RectF;
import android.view.View;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

/** Visits per day for the last 14 days, today on the right. */
final class Bars extends View {
  private int[] days = new int[0];
  private final Paint bar = new Paint(Paint.ANTI_ALIAS_FLAG), now = new Paint(Paint.ANTI_ALIAS_FLAG);
  private final Paint text = new Paint(Paint.ANTI_ALIAS_FLAG);
  private final SimpleDateFormat day = new SimpleDateFormat("EEEEE", Locale.getDefault());
  private final RectF r = new RectF();
  private final float dp;

  Bars(Context c) {
    super(c);
    dp = c.getResources().getDisplayMetrics().density;
    bar.setColor(0xFF3A6EA5);
    now.setColor(0xFF5B9BE0);
    text.setColor(0xFF9AA0A8);
    text.setTextSize(11 * dp);
    text.setTextAlign(Paint.Align.CENTER);
  }

  void set(int[] d) {
    days = d == null ? new int[0] : d;
    invalidate();
  }

  @Override protected void onDraw(Canvas c) {
    int n = days.length;
    if (n == 0) return;
    float w = getWidth() / (float) n, top = 16 * dp, bottom = getHeight() - 18 * dp;
    int max = 1;
    for (int v : days) max = Math.max(max, v);
    long today = System.currentTimeMillis();
    for (int i = 0; i < n; i++) {
      int idx = n - 1 - i, v = days[idx];
      float cx = i * w + w / 2, h = Math.max(2 * dp, (bottom - top) * v / max);
      r.set(i * w + w * 0.18f, bottom - h, (i + 1) * w - w * 0.18f, bottom);
      c.drawRoundRect(r, 3 * dp, 3 * dp, idx == 0 ? now : bar);
      if (v > 0) c.drawText(String.valueOf(v), cx, bottom - h - 4 * dp, text);
      c.drawText(day.format(new Date(today - idx * 86_400_000L)), cx, getHeight() - 4 * dp, text);
    }
  }
}
