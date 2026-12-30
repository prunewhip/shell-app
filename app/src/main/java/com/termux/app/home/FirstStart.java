package com.termux.app.home;

import android.app.Activity;
import android.app.Dialog;
import android.content.res.ColorStateList;
import android.graphics.Typeface;
import android.view.Gravity;
import android.view.View;
import android.view.Window;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.TextView;

import com.termux.R;

/** What the first start shows for the seconds in which the app's programs are unpacked. It looks as Android's own start screen before it. */
public final class FirstStart {

    public static Dialog show(Activity a) {
        LinearLayout all = new LinearLayout(a);
        all.setOrientation(LinearLayout.VERTICAL);
        all.setGravity(Gravity.CENTER);
        ImageView icon = new ImageView(a);
        icon.setImageResource(R.mipmap.ic_launcher);
        add(all, icon, 96, 96, 0);
        add(all, text(a, R.string.bootstrap_installer_title, 28, R.color.shell_ink), 0, 0, 28);
        add(all, text(a, R.string.bootstrap_installer_body, 16, R.color.shell_dim), 0, 0, 10);
        ProgressBar bar = new ProgressBar(a, null, android.R.attr.progressBarStyleHorizontal);
        bar.setIndeterminate(true);
        bar.setIndeterminateTintList(ColorStateList.valueOf(a.getColor(R.color.shell_clay)));
        add(all, bar, 180, 0, 30);
        Dialog d = new Dialog(a, android.R.style.Theme_Material_NoActionBar); // as large as the screen
        d.setCancelable(false);
        d.setContentView(all);
        Window w = d.getWindow();
        w.setBackgroundDrawableResource(R.color.shell_paper);
        w.setStatusBarColor(a.getColor(R.color.shell_paper));
        w.setNavigationBarColor(a.getColor(R.color.shell_paper));
        w.setWindowAnimations(android.R.style.Animation_Toast); // fades
        d.show();
        return d;
    }

    private static TextView text(Activity a, int says, int size, int color) {
        TextView t = new TextView(a);
        t.setText(says);
        t.setTextSize(size);
        t.setTextColor(a.getColor(color));
        t.setGravity(Gravity.CENTER);
        t.setLineSpacing(0, 1.15f);
        if (size > 20) t.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        return t;
    }

    /** Sizes in dp; 0: as large as it needs to be. */
    private static void add(LinearLayout all, View v, int wide, int high, int above) {
        float dp = v.getResources().getDisplayMetrics().density;
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(wide == 0 ? -2 : (int) (wide * dp), high == 0 ? -2 : (int) (high * dp));
        p.topMargin = (int) (above * dp);
        all.addView(v, p);
    }
}
