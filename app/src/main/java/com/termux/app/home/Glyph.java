package com.termux.app.home;

import android.graphics.Canvas;
import android.graphics.ColorFilter;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.graphics.drawable.Drawable;

import androidx.core.graphics.PathParser;

/** A sign drawn with the same line as those of the pages (G in shell.js), 24 units wide. */
final class Glyph extends Drawable {

    static final String BACK = "m15 5-7 7 7 7", AGAIN = "M19 5v5h-5M19 10a7.500 7.500 0 1 0 .8 5", OUT = "M10 6H5v13h13v-5M13 5h6v6M19 5l-9 9", CLOSE = "m6 6 12 12M18 6 6 18",
        HOME = "m4 11 8-7 8 7v9h-5.500v-5.500h-5V20H4Z", SPARK = "M12 3v6M12 15v6M3 12h6M15 12h6M5.600 5.600l4.300 4.300M14.100 14.100l4.300 4.300M18.400 5.600l-4.300 4.300M9.900 14.100l-4.300 4.300",
        PLUS = "M12 5v14M5 12h14", SEARCH = "M11 4a7 7 0 1 0 0 14 7 7 0 0 0 0-14ZM20 20l-4-4";

    private final Path unit, path = new Path();
    private final Paint line = new Paint(Paint.ANTI_ALIAS_FLAG);

    Glyph(String d, int color) {
        unit = PathParser.createPathFromPathData(d);
        line.setStyle(Paint.Style.STROKE);
        line.setStrokeCap(Paint.Cap.ROUND);
        line.setStrokeJoin(Paint.Join.ROUND);
        line.setColor(color);
    }

    @Override
    protected void onBoundsChange(Rect b) {
        float size = Math.min(b.width(), b.height()), s = size / 24;
        Matrix m = new Matrix();
        m.setScale(s, s);
        m.postTranslate(b.left + (b.width() - size) / 2, b.top + (b.height() - size) / 2);
        unit.transform(m, path);
        line.setStrokeWidth(1.75f * s);
    }

    @Override
    public void draw(Canvas c) {
        c.drawPath(path, line);
    }

    @Override
    public void setAlpha(int alpha) {
        line.setAlpha(alpha);
        invalidateSelf();
    }

    @Override
    public void setColorFilter(ColorFilter f) {
        line.setColorFilter(f);
        invalidateSelf();
    }

    @Override
    public int getOpacity() {
        return PixelFormat.TRANSLUCENT;
    }
}
