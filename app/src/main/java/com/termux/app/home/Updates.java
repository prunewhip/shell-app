package com.termux.app.home;

import android.content.Context;
import android.content.pm.PackageManager;
import android.content.res.AssetManager;
import android.system.ErrnoException;
import android.system.Os;

import com.termux.shared.logger.Logger;
import com.termux.shared.termux.TermuxConstants;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;

/** The first start unpacks all programs; after that an update of the app brings only its own commands (shell/overlay) anew. */
public final class Updates {

    private static final File PREFIX = TermuxConstants.TERMUX_PREFIX_DIR;

    private Updates() {}

    /** Before the first terminal opens. They are few and small: it takes a moment, and only after an update. */
    public static void bring(Context c) {
        File mark = new File(PREFIX, "var/lib/shell-commands");
        try {
            String now = String.valueOf(c.getPackageManager().getPackageInfo(c.getPackageName(), 0).lastUpdateTime);
            if (now.equals(Screens.read(mark))) return;
            copy(c.getAssets(), "");
            write(mark, now.getBytes(StandardCharsets.UTF_8), 0600);
        } catch (IOException | ErrnoException | PackageManager.NameNotFoundException e) {
            Logger.logError("Updates", "The app's commands stay as they were: " + e); // the next start tries again
        }
    }

    private static void copy(AssetManager from, String path) throws IOException, ErrnoException {
        String[] in = from.list("overlay" + path);
        if (in != null && in.length > 0) {
            for (String name : in) copy(from, path + "/" + name);
            return;
        }
        File to = new File(PREFIX, path);
        boolean program = path.startsWith("/bin/") || path.startsWith("/libexec/");
        // other settings may be the person's own by now
        if (!program && !path.startsWith("/share/shell/") && !path.startsWith("/etc/profile.d/shell-") && to.exists()) return;
        ByteArrayOutputStream b = new ByteArrayOutputStream();
        try (InputStream i = from.open("overlay" + path)) {
            byte[] part = new byte[16384];
            for (int n; (n = i.read(part)) > 0; ) b.write(part, 0, n);
        }
        //noinspection ResultOfMethodCallIgnored
        to.getParentFile().mkdirs();
        write(to, b.toByteArray(), program ? 0700 : 0600);
    }

    /** In one step: a program that is running keeps the file it began with. */
    private static void write(File to, byte[] b, int mode) throws IOException, ErrnoException {
        File part = new File(to.getPath() + ".new");
        try (FileOutputStream out = new FileOutputStream(part)) { out.write(b); }
        Os.chmod(part.getPath(), mode);
        Os.rename(part.getPath(), to.getPath());
    }
}
