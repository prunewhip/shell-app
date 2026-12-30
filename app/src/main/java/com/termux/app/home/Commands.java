package com.termux.app.home;

import android.content.Context;

import com.termux.shared.termux.TermuxConstants;
import com.termux.shared.termux.shell.command.environment.TermuxShellEnvironment;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.concurrent.TimeUnit;

/** Commands without a terminal, and where things are. Nothing here may run on the main thread. */
final class Commands {

    static final String BASH = TermuxConstants.TERMUX_BIN_PREFIX_DIR_PATH + "/bash";
    static final File HOME = TermuxConstants.TERMUX_HOME_DIR;
    /** The files of the Ubuntu inside this app. */
    static final File UBUNTU = new File(TermuxConstants.TERMUX_PREFIX_DIR_PATH, "var/lib/proot-distro/containers/ubuntu/rootfs");

    /** Ubuntu is in this app, and whole: see share/shell/move.py. */
    static boolean ubuntu() {
        return new File(UBUNTU, "etc").isDirectory() && !new File(UBUNTU.getParentFile(), ".moving").exists();
    }

    private Commands() {}

    /** {exit code, output}; the output ends at 1 MB, the command after that many seconds. */
    static String[] output(Context c, String command, long seconds) {
        Process p = null;
        try {
            ProcessBuilder b = new ProcessBuilder(BASH, "-lc", command).redirectErrorStream(true).directory(HOME);
            Map<String, String> env = b.environment();
            env.clear();
            env.putAll(new TermuxShellEnvironment().getEnvironment(c.getApplicationContext(), false));
            p = b.start();
            p.getOutputStream().close();
            final Process running = p;
            Thread limit = new Thread(() -> {
                try {
                    if (!running.waitFor(seconds, TimeUnit.SECONDS)) running.destroy();
                } catch (InterruptedException e) {
                    // it ended in time
                }
            });
            limit.start();
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] part = new byte[16384];
            InputStream in = p.getInputStream();
            for (int n; (n = in.read(part)) > 0; ) if (out.size() < 1 << 20) out.write(part, 0, n);
            int code = p.waitFor();
            limit.interrupt();
            return new String[]{String.valueOf(code), new String(out.toByteArray(), StandardCharsets.UTF_8)};
        } catch (IOException e) {
            return new String[]{"-1", String.valueOf(e.getMessage())};
        } catch (InterruptedException e) {
            p.destroy();
            Thread.currentThread().interrupt();
            return new String[]{"-1", "stopped"};
        }
    }

    /** Whether something on this phone listens on the port. */
    static boolean open(int port) {
        try (Socket s = new Socket()) {
            s.connect(new InetSocketAddress("127.0.0.1", port), 400);
            return true;
        } catch (IOException e) {
            return false;
        }
    }
}
