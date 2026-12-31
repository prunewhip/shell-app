package com.termux.app.home;

import android.content.Context;
import android.media.AudioAttributes;
import android.media.AudioFormat;
import android.media.AudioTrack;
import android.os.SystemClock;
import android.util.Log;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.security.MessageDigest;
import java.util.ArrayDeque;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

/**
 * The natural voice: Supertonic 3 (OpenRAIL-M, Supertone Inc.), a small model that speaks on the phone itself, with no
 * internet and no cost. It makes speech about three times as fast as it is said, so a sentence begins about a second after
 * it was written, and the next one is made while that one is heard. 145 MB, fetched once when the person asks for it. The
 * speech engine came with Vox (ShellVoice.kt); in a build without Vox there is no natural voice.
 */
final class Mouth {

    static final String NAME = "natural-";
    static final int VOICES = 10, MB = 145;

    interface Says { void tell(String what, Object data); }

    private static final String FROM = "https://huggingface.co/csukuangfj2/sherpa-onnx-supertonic-3-tts-int8-2026-05-11/resolve/cca5a0e6c96e1d2c720986bf7e75fcc81dee3ae4/";
    private static final String[][] PARTS = {
        {"tts.json", "8253", "42078d3aef1cd43ab43021f3c54f47d2d75ceb4e75f627f118890128b06a0d09"},
        {"unicode_indexer.bin", "262144", "8402ca48e5189a8950138580b0fff64db6f072f24ac07cd54ba8b2fbb9883b30"},
        {"voice.bin", "517168", "67d5209b0ee8ce6c74105ffbe12fe6a7628aea3b4ba2fcb308a4a67938a93ce8"},
        {"duration_predictor.int8.onnx", "3700147", "c3eb91414d5ff8a7a239b7fe9e34e7e2bf8a8140d8375ffb14718b1c639325db"},
        {"vocoder.int8.onnx", "25991073", "e923d60f53f95eb1ce235f1dc33ec56d9c057823c96fa6f8acf98f32b0da6152"},
        {"text_encoder.int8.onnx", "36416150", "c7befd5ea8c3119769e8a6c1486c4edc6a3bc8365c67621c881bbb774b9902ff"},
        {"vector_estimator.int8.onnx", "78400833", "20cd86fa5c6effedfda0e7cffe5b0569ca401c440a0c3a1d72bf39286c0db3fd"},
    };

    private final File dir;
    private final Says says;
    private final AudioAttributes how;
    private final LinkedBlockingQueue<String[]> wanted = new LinkedBlockingQueue<>(); // id, text
    private volatile int turn; // what was asked for before a hush() is not said any more
    private volatile Thread making, playing;
    private volatile LinkedBlockingQueue<Piece> made = new LinkedBlockingQueue<>(3);
    private volatile AudioTrack track;
    private volatile int voice, steps = 4;
    private volatile float speed = 1.05f;
    private volatile boolean fetching;

    private static final class Piece {
        final String id;
        final float[] sound;
        final int turn;
        Piece(String id, float[] sound, int turn) { this.id = id; this.sound = sound; this.turn = turn; }
    }

    Mouth(Context c, AudioAttributes how, Says says) {
        dir = new File(c.getNoBackupFilesDir(), "natural-voice");
        this.how = how;
        this.says = says;
    }

    // ---- its files

    static boolean possible() {
        try {
            Class.forName("scouterkit.ssh.ShellVoice");
            return true;
        } catch (ClassNotFoundException e) {
            return false;
        }
    }

    boolean ready() {
        for (String[] p : PARTS) if (new File(dir, p[0]).length() != Long.parseLong(p[1])) return false;
        return possible();
    }

    boolean fetching() {
        return fetching;
    }

    /** Fetches what is missing, each file checked; tells "fetch" (percent), then "fetched", or "unfetched" and why. Not on the main thread. */
    void fetch() {
        synchronized (this) {
            if (fetching) return;
            fetching = true;
        }
        try {
            long all = 0, done = 0;
            for (String[] p : PARTS) all += Long.parseLong(p[1]);
            if (!dir.isDirectory() && !dir.mkdirs()) throw new IOException("There is no place for it.");
            if (dir.getUsableSpace() < all + 200_000_000) throw new IOException("It needs " + (all + 200_000_000) / 1_000_000 + " MB of free space.");
            for (String[] p : PARTS) {
                long size = Long.parseLong(p[1]);
                File to = new File(dir, p[0]);
                if (to.length() != size) part(FROM + p[0], to, size, p[2], done, all);
                done += size;
            }
            says.tell("fetched", "");
        } catch (Exception e) {
            says.tell("unfetched", e instanceof java.net.UnknownHostException ? "There is no internet." : String.valueOf(e.getMessage()));
        } finally {
            fetching = false;
        }
    }

    private void part(String from, File to, long size, String sha, long before, long all) throws Exception {
        File part = new File(to.getPath() + ".part");
        HttpURLConnection c = (HttpURLConnection) new URL(from).openConnection();
        c.setConnectTimeout(20_000);
        c.setReadTimeout(30_000);
        MessageDigest d = MessageDigest.getInstance("SHA-256");
        long n = 0;
        int told = -1;
        try (InputStream in = c.getInputStream(); FileOutputStream out = new FileOutputStream(part)) {
            byte[] b = new byte[1 << 16];
            for (int k; (k = in.read(b)) > 0; ) {
                n += k;
                if (n > size) break;
                out.write(b, 0, k);
                d.update(b, 0, k);
                int now = (int) ((before + n) * 100 / all);
                if (now != told) says.tell("fetch", told = now);
            }
        } finally {
            c.disconnect();
        }
        StringBuilder hex = new StringBuilder();
        for (byte x : d.digest()) hex.append(String.format("%02x", x));
        if (n != size || !hex.toString().equals(sha) || !part.renameTo(to)) {
            //noinspection ResultOfMethodCallIgnored
            part.delete();
            throw new IOException(n < size ? "The download was cut off. Try again: what is there already stays." : "What came is not the voice that was checked, so it was thrown away.");
        }
    }

    // ---- speaking

    void use(String name, float rate) {
        int v = 0;
        try {
            v = Integer.parseInt(name.substring(NAME.length()));
        } catch (RuntimeException e) {
            // the first one
        }
        voice = Math.max(0, Math.min(VOICES - 1, v));
        speed = 1.05f * Math.max(0.7f, Math.min(1.8f, rate));
    }

    /** Loads it, so that the first sentence begins at once. */
    void warm() {
        speak("", "");
    }

    synchronized void speak(String id, String text) {
        wanted.add(new String[]{id, text, String.valueOf(turn)});
        if (making == null) (making = new Thread(this::make, "voice-make")).start();
        if (playing == null) (playing = new Thread(this::play, "voice-play")).start();
    }

    synchronized void hush() {
        turn++;
        wanted.clear();
        made.clear();
        AudioTrack t = track;
        if (t != null) try { t.pause(); t.flush(); } catch (IllegalStateException e) { /* it is going anyway */ }
    }

    synchronized void drop() {
        hush();
        if (making != null) making.interrupt();
        if (playing != null) playing.interrupt();
        making = playing = null;
        made = new LinkedBlockingQueue<>(3);
    }

    private void make() {
        android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_AUDIO);
        LinkedBlockingQueue<Piece> to = made;
        try {
            Class<?> v = Class.forName("scouterkit.ssh.ShellVoice");
            java.lang.reflect.Method say = v.getMethod("say", String.class, int.class, float.class, int.class);
            rate = (int) v.getMethod("load", String.class, int.class).invoke(null, dir.getPath(), 2);
            try {
                while (making == Thread.currentThread()) {
                    String[] w = wanted.take();
                    int of = Integer.parseInt(w[2]);
                    if (w[1].isEmpty() || of != turn) continue;
                    long t0 = SystemClock.elapsedRealtime();
                    float[] s = (float[]) say.invoke(null, w[1], voice, speed, steps);
                    long took = SystemClock.elapsedRealtime() - t0, lasts = Math.max(1, s.length * 1000L / rate);
                    Log.i("Shell", "voice: " + lasts + " ms of speech in " + took + " ms, " + steps + " steps");
                    if (lasts > 1200) steps = took > lasts * 0.8 ? 3 : took < lasts * 0.5 ? 4 : steps; // a busy phone: a little plainer, but no gaps
                    to.put(new Piece(w[0], s, of));
                }
            } finally {
                v.getMethod("free").invoke(null);
            }
        } catch (InterruptedException e) {
            // dropped
        } catch (Exception | LinkageError e) {
            Throwable why = e.getCause() == null ? e : e.getCause();
            Log.w("Shell", "voice: " + why);
            if (making == Thread.currentThread()) says.tell("mute", String.valueOf(why.getMessage()));
        }
    }

    private volatile int rate = 44100;

    /** Plays the pieces one into the next, and tells "speaking" and "spoken" when each is really heard. */
    private void play() {
        android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_URGENT_AUDIO);
        LinkedBlockingQueue<Piece> from = made;
        ArrayDeque<Object[]> ends = new ArrayDeque<>(); // the frame a piece ends at, and its id
        AudioTrack t = null;
        long written = 0;
        int of = -1, hz = 0;
        try {
            while (playing == Thread.currentThread()) {
                Piece p = from.poll(ends.isEmpty() ? 5000 : 30, TimeUnit.MILLISECONDS);
                if (t != null && (of != turn || p == null && ends.isEmpty() || hz != rate)) { // hushed, or nothing for a while
                    ends.clear();
                    track = null;
                    t.release();
                    t = null;
                }
                if (p != null && p.turn == turn) {
                    if (t == null) {
                        of = p.turn;
                        hz = rate;
                        track = t = track(hz);
                        float[] lead = new float[hz / 8]; // a car's speakers wake up on the first of it
                        t.play();
                        written = t.write(lead, 0, lead.length, AudioTrack.WRITE_BLOCKING);
                    }
                    says.tell("speaking", p.id);
                    for (int at = 0; at < p.sound.length && of == turn; ) {
                        int n = t.write(p.sound, at, Math.min(4410, p.sound.length - at), AudioTrack.WRITE_BLOCKING);
                        if (n < 0) throw new IOException("The sound stopped (" + n + ").");
                        at += n;
                        written += n;
                        heard(t, ends);
                    }
                    ends.add(new Object[]{written, p.id});
                }
                if (t != null && of == turn) heard(t, ends);
            }
        } catch (InterruptedException e) {
            // dropped
        } catch (IOException | RuntimeException e) {
            Log.w("Shell", "voice: " + e);
            if (playing == Thread.currentThread()) says.tell("mute", String.valueOf(e.getMessage()));
        } finally {
            track = null;
            if (t != null) t.release();
        }
    }

    private void heard(AudioTrack t, ArrayDeque<Object[]> ends) {
        long now = t.getPlaybackHeadPosition() & 0xffffffffL;
        while (!ends.isEmpty() && now >= (long) ends.peek()[0] - 1200) says.tell("spoken", ends.poll()[1]);
    }

    private AudioTrack track(int hz) {
        int least = AudioTrack.getMinBufferSize(hz, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_FLOAT);
        return new AudioTrack.Builder().setAudioAttributes(how).setTransferMode(AudioTrack.MODE_STREAM)
            .setAudioFormat(new AudioFormat.Builder().setEncoding(AudioFormat.ENCODING_PCM_FLOAT).setSampleRate(hz).setChannelMask(AudioFormat.CHANNEL_OUT_MONO).build())
            .setBufferSizeInBytes(Math.max(least, hz)).build(); // a quarter of a second
    }
}
