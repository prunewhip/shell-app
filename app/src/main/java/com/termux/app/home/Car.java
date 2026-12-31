package com.termux.app.home;

import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.media.AudioAttributes;
import android.media.AudioFocusRequest;
import android.media.AudioFormat;
import android.media.AudioManager;
import android.media.AudioTrack;
import android.media.MediaMetadata;
import android.media.session.MediaController;
import android.media.session.MediaSession;
import android.media.session.MediaSessionManager;
import android.media.session.PlaybackState;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.util.Log;
import android.view.KeyEvent;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Car mode: the steering wheel's buttons talk with Claude. Next and Back go to the Claude page (onCar), which listens, sends
 * and speaks; here is what it needs of Android. The buttons go to the app that plays, so while car mode is on this one plays
 * silence (that keeps the car's speakers awake too), and other sound waits. Turned off, what played before goes on.
 */
final class Car {

    /** Vox's notification listener: allowed to see which app plays, when the person has turned it on. Without it the buttons do. */
    private static final String LISTENER = "scouterkit.ssh.VoxNotifications";

    private final HomePanel panel;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final AudioManager audio;
    private OwnPage page;
    private MediaSession session;
    private AudioTrack silence;
    private AudioFocusRequest focus;
    private boolean played;
    private final List<MediaController> players = new ArrayList<>();

    Car(HomePanel panel) {
        this.panel = panel;
        audio = (AudioManager) panel.a.getSystemService(Context.AUDIO_SERVICE);
    }

    boolean on() {
        return session != null;
    }

    private void tell(String what) {
        if (page != null) page.call("onCar", what);
    }

    void start(OwnPage from) {
        page = from;
        if (on()) return;
        main.removeCallbacksAndMessages(null);
        played = audio.isMusicActive();
        players.clear();
        try {
            MediaSessionManager m = (MediaSessionManager) panel.a.getSystemService(Context.MEDIA_SESSION_SERVICE);
            for (MediaController c : m.getActiveSessions(new ComponentName(panel.a, LISTENER)))
                if (c.getPlaybackState() != null && c.getPlaybackState().getState() == PlaybackState.STATE_PLAYING) players.add(c);
        } catch (RuntimeException e) {
            // not allowed to look: the play button does it (stop)
        }
        AudioAttributes how = new AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build();
        focus = new AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT).setAudioAttributes(how).setOnAudioFocusChangeListener(this::focused, main).build();
        audio.requestAudioFocus(focus);
        session = new MediaSession(panel.a, "Claude in the car");
        session.setCallback(new MediaSession.Callback() {
            @Override
            public boolean onMediaButtonEvent(Intent i) {
                KeyEvent e = i.getParcelableExtra(Intent.EXTRA_KEY_EVENT);
                if (e == null) return false;
                if (e.getAction() == KeyEvent.ACTION_DOWN && e.getRepeatCount() == 0) key(e.getKeyCode());
                return true;
            }

            // Some cars ask for these instead of sending the button.
            @Override public void onSkipToNext() { key(KeyEvent.KEYCODE_MEDIA_NEXT); }
            @Override public void onSkipToPrevious() { key(KeyEvent.KEYCODE_MEDIA_PREVIOUS); }
        }, main);
        says("Press Next to talk");
        session.setActive(true);
        for (String k : new String[]{"next", "back", "other"}) clicks.put(k, sound(k)); // ready to be heard without a wait
        quietly();
        Log.i("Shell", "car: on, " + (played ? "something played" : "nothing played") + ", " + players.size() + " players known");
    }

    private void key(int code) {
        boolean next = code == KeyEvent.KEYCODE_MEDIA_NEXT || code == KeyEvent.KEYCODE_MEDIA_FAST_FORWARD;
        boolean back = code == KeyEvent.KEYCODE_MEDIA_PREVIOUS || code == KeyEvent.KEYCODE_MEDIA_REWIND;
        click(next ? "next" : back ? "back" : "other"); // heard at once, whatever it leads to, and also when it leads to nothing
        Log.i("Shell", "car: button " + KeyEvent.keyCodeToString(code));
        if (next) tell("next"); else if (back) tell("back");
    }

    /** What the car's screen shows. */
    void says(String what) {
        if (!on()) return;
        session.setMetadata(new MediaMetadata.Builder().putString(MediaMetadata.METADATA_KEY_TITLE, what)
            .putString(MediaMetadata.METADATA_KEY_ARTIST, "Claude").build());
        session.setPlaybackState(new PlaybackState.Builder().setState(PlaybackState.STATE_PLAYING, PlaybackState.PLAYBACK_POSITION_UNKNOWN, 1)
            .setActions(PlaybackState.ACTION_SKIP_TO_NEXT | PlaybackState.ACTION_SKIP_TO_PREVIOUS | PlaybackState.ACTION_PLAY | PlaybackState.ACTION_PAUSE | PlaybackState.ACTION_PLAY_PAUSE).build());
    }

    private void focused(int change) {
        Log.i("Shell", "car: sound " + change);
        if (change == AudioManager.AUDIOFOCUS_GAIN) quietly();
        else if (panel.voice.listening()) return; // Android's own ears take the sound while they listen
        else if (change == AudioManager.AUDIOFOCUS_LOSS) { played = false; players.clear(); tell("off"); } // another app was started: it has the sound now
        else if (change == AudioManager.AUDIOFOCUS_LOSS_TRANSIENT) tell("lost"); // a call
    }

    private void quietly() {
        if (silence != null) return;
        int n = 22050;
        try {
            AudioTrack t = new AudioTrack.Builder().setTransferMode(AudioTrack.MODE_STATIC).setBufferSizeInBytes(n * 2)
                .setAudioAttributes(new AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_MUSIC).build())
                .setAudioFormat(new AudioFormat.Builder().setEncoding(AudioFormat.ENCODING_PCM_16BIT).setSampleRate(44100).setChannelMask(AudioFormat.CHANNEL_OUT_MONO).build()).build();
            t.write(new short[n], 0, n);
            t.setLoopPoints(0, n, -1);
            t.play();
            silence = t;
        } catch (RuntimeException e) {
            Log.w("Shell", "car: " + e);
        }
    }

    /** Off: the sound is given back, and what played when car mode came on plays again. */
    void stop() {
        if (!on()) return;
        session.setActive(false);
        session.release();
        session = null;
        if (silence != null) silence.release();
        silence = null;
        for (AudioTrack t : clicks.values()) if (t != null) t.release();
        clicks.clear();
        audio.abandonAudioFocusRequest(focus);
        focus = null;
        Log.i("Shell", "car: off");
        if (!played) return;
        // Most players go on by themselves when they get the sound back; the others are asked.
        main.postDelayed(() -> {
            if (on() || audio.isMusicActive()) return;
            for (MediaController c : players) c.getTransportControls().play();
            if (players.isEmpty()) for (int act : new int[]{KeyEvent.ACTION_DOWN, KeyEvent.ACTION_UP})
                audio.dispatchMediaKeyEvent(new KeyEvent(SystemClock.uptimeMillis(), SystemClock.uptimeMillis(), act, KeyEvent.KEYCODE_MEDIA_PLAY, 0));
            Log.i("Shell", "car: asked what played to go on");
        }, 1200);
    }

    // ---- short sounds, so that nobody has to look

    private final Map<String, AudioTrack> clicks = new HashMap<>();

    /** What a press sounds like: Next goes up, Back goes down, any other button is one low knock. */
    void click(String which) {
        AudioTrack t = clicks.get(which);
        if (t == null) { chime(which); return; }
        try {
            t.stop();
            t.reloadStaticData();
            t.play();
        } catch (IllegalStateException e) {
            chime(which);
        }
    }

    /** {Hz, when it begins, how fast it fades}… */
    private static float[][] notes(String what) {
        switch (what) {
            case "next": return new float[][]{{1175, 0, 60}, {1568, .035f, 55}};
            case "back": return new float[][]{{880, 0, 60}, {587, .035f, 55}};
            case "other": return new float[][]{{440, 0, 60}};
            case "listen": return new float[][]{{660, 0, 13}, {990, .09f, 13}};
            case "send": return new float[][]{{990, 0, 13}, {660, .09f, 13}, {1320, .18f, 13}};
            case "stop": return new float[][]{{523, 0, 16}, {392, .1f, 16}};
            case "ready": return new float[][]{{784, 0, 13}};
            default: return new float[][]{{330, 0, 13}, {262, .13f, 13}};
        }
    }

    private AudioTrack sound(String what) {
        float[][] notes = notes(what);
        int hz = 44100, n = (int) (hz * (notes[0][2] > 50 ? .14f : .55f));
        float[] s = new float[n];
        for (float[] note : notes) for (int i = 0, at = (int) (note[1] * hz); at + i < n; i++) {
            float t = i / (float) hz;
            s[at + i] += (float) (Math.sin(2 * Math.PI * note[0] * t) * Math.min(1, t / .003f) * Math.exp(-t * note[2]) * .45f);
        }
        for (int i = 0; i < 1000; i++) s[n - 1 - i] *= i / 1000f;
        try {
            AudioTrack t = new AudioTrack.Builder().setTransferMode(AudioTrack.MODE_STATIC).setBufferSizeInBytes(n * 4)
                .setAudioAttributes(new AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION).build())
                .setAudioFormat(new AudioFormat.Builder().setEncoding(AudioFormat.ENCODING_PCM_FLOAT).setSampleRate(hz).setChannelMask(AudioFormat.CHANNEL_OUT_MONO).build()).build();
            t.write(s, 0, n, AudioTrack.WRITE_BLOCKING);
            return t;
        } catch (RuntimeException e) {
            Log.w("Shell", "car: " + e);
            return null;
        }
    }

    void chime(String what) {
        AudioTrack t = sound(what);
        if (t == null) return;
        t.play();
        main.postDelayed(t::release, 900);
    }
}
