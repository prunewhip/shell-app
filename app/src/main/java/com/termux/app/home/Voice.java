package com.termux.app.home;

import android.Manifest;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.media.AudioAttributes;
import android.media.AudioFocusRequest;
import android.media.AudioManager;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.speech.RecognitionListener;
import android.speech.RecognizerIntent;
import android.speech.SpeechRecognizer;
import android.speech.tts.TextToSpeech;
import android.speech.tts.UtteranceProgressListener;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Listening and speaking, with what Android already has: no model of our own is kept or loaded.
 *
 * Both sides are made at the first use and let go after a minute without one. Words are recognised on the phone itself
 * where Android can; its language pack is fetched only when the person asks for it. The page hears about everything in
 * onVoice(what, data): ready, level, partial, final, quiet, pack, failed, speaking, spoken.
 */
final class Voice implements RecognitionListener {

    private static final long REST = 60_000;

    private final HomePanel panel;
    private final Handler main = new Handler(Looper.getMainLooper());
    private OwnPage page;
    private SpeechRecognizer ears;
    private boolean local, online, listening;
    private TextToSpeech mouth;
    private boolean mouthReady;
    private final List<String[]> waiting = new ArrayList<>();
    private AudioFocusRequest focus;
    private float rate = 1;
    private String voice = "";
    private long lastLevel;
    private final Runnable restEars = this::dropEars, restMouth = this::dropMouth, release = this::release;
    private Mouth natural; // the voice that was fetched; until then, and without it, the phone's own speaks

    Voice(HomePanel panel) {
        this.panel = panel;
    }

    private void tell(String what, Object data) {
        if (page != null) page.call("onVoice", what, data);
    }

    // ---- the natural voice

    private Mouth natural() {
        if (natural == null) natural = new Mouth(panel.a, attributes(), (what, data) -> main.post(() -> {
            if (what.equals("spoken")) ended(String.valueOf(data));
            else if (what.equals("mute")) { dropNatural(); tell("failed", "The natural voice did not work: " + data); }
            else tell(what, data);
        }));
        return natural;
    }

    /** It speaks unless one of the phone's own voices was chosen. */
    private boolean speaksNaturally() {
        return (voice.isEmpty() || voice.startsWith(Mouth.NAME)) && natural().ready();
    }

    private void dropNatural() {
        if (natural != null) natural.drop();
    }

    /** {possible, ready, fetching, mb} */
    String naturally() {
        return "{\"possible\":" + Mouth.possible() + ",\"ready\":" + natural().ready() + ",\"fetching\":" + natural().fetching() + ",\"mb\":" + Mouth.MB + "}";
    }

    void fetchNatural(OwnPage from) {
        page = from;
        Mouth m = natural();
        panel.pool.execute(m::fetch);
    }

    /** Ready to speak at once: car mode was turned on. */
    void warm() {
        main.removeCallbacks(restMouth);
        if (speaksNaturally()) natural().warm();
    }

    boolean listening() {
        return listening;
    }

    // ---- listening

    private Intent wish() {
        Intent i = plainWish();
        if (panel.car.on()) // there the button says when it is enough, not a pause
            i.putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS, 8000L)
                .putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_POSSIBLY_COMPLETE_SILENCE_LENGTH_MILLIS, 8000L)
                .putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_MINIMUM_LENGTH_MILLIS, 20000L);
        return i;
    }

    private Intent plainWish() {
        return new Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
            .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            .putExtra(RecognizerIntent.EXTRA_LANGUAGE, Locale.getDefault().toLanguageTag())
            .putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
            .putExtra(RecognizerIntent.EXTRA_CALLING_PACKAGE, panel.a.getPackageName());
    }

    /** @param mayGoOnline whether Android's online recogniser may be used where the phone cannot do it alone. */
    void listen(OwnPage from, boolean mayGoOnline) {
        page = from;
        if (panel.a.checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            online = mayGoOnline;
            panel.a.requestPermissions(new String[]{Manifest.permission.RECORD_AUDIO}, HomePanel.MICROPHONE);
            return;
        }
        if (listening) return;
        if (ears != null && online != mayGoOnline) dropEars();
        online = mayGoOnline;
        if (ears == null) {
            local = SpeechRecognizer.isOnDeviceRecognitionAvailable(panel.a) && !online;
            if (!local && !online) { tell("pack", "none"); return; }
            if (!local && !SpeechRecognizer.isRecognitionAvailable(panel.a)) { tell("failed", "This phone has no speech recognition."); return; }
            ears = local ? SpeechRecognizer.createOnDeviceSpeechRecognizer(panel.a) : SpeechRecognizer.createSpeechRecognizer(panel.a);
            ears.setRecognitionListener(this);
        }
        main.removeCallbacks(restEars);
        listening = true;
        focus(true);
        ears.startListening(wish());
    }

    void allowed(boolean yes) {
        if (yes && page != null) listen(page, online); else tell("failed", "Shell may not use the microphone. Home > Settings > Microphone turns it on.");
    }

    /** Ends what is being said; what was heard still comes as "final". */
    void enough() {
        if (ears != null && listening) ears.stopListening();
    }

    void deaf() {
        if (ears != null && listening) ears.cancel();
        rested();
    }

    /** Fetches Android's own offline speech pack (its size and progress are shown by Android). */
    void fetchPack() {
        if (Build.VERSION.SDK_INT < 33 || !SpeechRecognizer.isOnDeviceRecognitionAvailable(panel.a)) {
            tell("failed", "This phone has no offline speech recognition.");
            return;
        }
        dropEars();
        ears = SpeechRecognizer.createOnDeviceSpeechRecognizer(panel.a);
        local = true;
        ears.setRecognitionListener(this);
        ears.triggerModelDownload(wish());
        main.postDelayed(restEars, REST);
    }

    private void rested() {
        listening = false;
        main.removeCallbacks(restEars);
        main.postDelayed(restEars, REST);
    }

    private void dropEars() {
        listening = false;
        main.removeCallbacks(restEars);
        if (ears != null) ears.destroy();
        ears = null;
        if (mouth == null) focus(false);
    }

    private static String best(Bundle b) {
        ArrayList<String> all = b == null ? null : b.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION);
        return all == null || all.isEmpty() || all.get(0) == null ? "" : all.get(0);
    }

    @Override public void onReadyForSpeech(Bundle b) { tell("ready", local ? "phone" : "online"); }
    @Override public void onBeginningOfSpeech() {}
    @Override public void onBufferReceived(byte[] b) {}
    @Override public void onEndOfSpeech() {}
    @Override public void onEvent(int type, Bundle b) {}

    @Override
    public void onRmsChanged(float db) {
        long now = System.currentTimeMillis();
        if (now - lastLevel < 80) return; // enough for the picture, and easy on the processor
        lastLevel = now;
        tell("level", Math.round(Math.max(0, Math.min(1, (db + 2) / 12)) * 100) / 100.0);
    }

    @Override
    public void onPartialResults(Bundle b) {
        String t = best(b);
        if (!t.isEmpty()) tell("partial", t);
    }

    @Override
    public void onResults(Bundle b) {
        rested();
        String t = best(b);
        tell(t.isEmpty() ? "quiet" : "final", t);
    }

    @Override
    public void onError(int e) {
        rested();
        if (e == SpeechRecognizer.ERROR_NO_MATCH || e == SpeechRecognizer.ERROR_SPEECH_TIMEOUT) tell("quiet", "");
        else if (e == 12 || e == 13) { dropEars(); tell("pack", e == 13 ? "missing" : "none"); } // language not supported / not downloaded
        else if (e == SpeechRecognizer.ERROR_NETWORK || e == SpeechRecognizer.ERROR_NETWORK_TIMEOUT) tell("failed", "No internet for speech recognition.");
        else if (e == SpeechRecognizer.ERROR_RECOGNIZER_BUSY || e == SpeechRecognizer.ERROR_CLIENT || e == 11) { dropEars(); tell("quiet", ""); }
        else tell("failed", "The microphone did not work (" + e + ").");
    }

    // ---- speaking

    /** @param from the page that wants to hear how it goes, or null */
    void speak(OwnPage from, String id, String text) {
        if (from != null) page = from;
        main.removeCallbacks(restMouth);
        if (speaksNaturally()) {
            focus(true);
            natural().speak(id, text);
            return;
        }
        if (mouth == null) {
            mouthReady = false;
            mouth = new TextToSpeech(panel.a.getApplicationContext(), status -> main.post(() -> {
                if (mouth == null) return;
                if (status != TextToSpeech.SUCCESS) { dropMouth(); tell("failed", "This phone's speech engine did not start."); return; }
                mouthReady = true;
                mouth.setAudioAttributes(attributes());
                mouth.setOnUtteranceProgressListener(new UtteranceProgressListener() {
                    @Override public void onStart(String id) { tell("speaking", id); }
                    @Override public void onDone(String id) { ended(id); }
                    @Override public void onError(String id) { ended(id); }
                    @Override public void onStop(String id, boolean interrupted) { }
                });
                sound();
                for (String[] w : waiting) say(w[0], w[1]);
                waiting.clear();
            }));
        }
        if (mouthReady) say(id, text); else waiting.add(new String[]{id, text});
    }

    private void ended(String id) {
        tell("spoken", id);
        main.post(() -> {
            if (!id.matches("s\\d+")) focus(false); // no sentence of a longer text: nothing comes after it, and the music goes on
            main.removeCallbacks(restMouth);
            main.postDelayed(restMouth, REST);
        });
    }

    private void say(String id, String text) {
        focus(true);
        mouth.speak(text.length() > 3900 ? text.substring(0, 3900) : text, TextToSpeech.QUEUE_ADD, null, id);
    }

    void hush() {
        waiting.clear();
        if (natural != null) natural.hush();
        if (mouth != null && mouthReady) mouth.stop();
        focus(false);
        main.removeCallbacks(restMouth);
        main.postDelayed(restMouth, REST);
    }

    void use(String voiceName, float speed) {
        voice = voiceName == null ? "" : voiceName;
        rate = Math.max(0.5f, Math.min(2.5f, speed));
        if (natural != null || voice.startsWith(Mouth.NAME)) natural().use(voice, rate);
        if (mouth != null && mouthReady) sound();
    }

    private void sound() {
        mouth.setSpeechRate(rate);
        try {
            for (android.speech.tts.Voice v : mouth.getVoices()) if (v.getName().equals(voice)) mouth.setVoice(v);
        } catch (RuntimeException e) {
            // an engine without a list of voices: its own default
        }
    }

    /** The voices for the phone's language, best first, that need no internet and no download. */
    void voices(OwnPage from, String id) {
        page = from;
        if (mouth == null || !mouthReady) {
            speak(from, "warm", " ");
            main.postDelayed(() -> { if (mouth != null) voices(from, id); }, 400);
            return;
        }
        JSONArray all = new JSONArray();
        try {
            if (natural().ready()) for (int n = 0; n < Mouth.VOICES; n++)
                all.put(new JSONObject().put("name", Mouth.NAME + n).put("place", "Natural").put("good", true));
            List<android.speech.tts.Voice> list = new ArrayList<>(mouth.getVoices());
            list.sort((x, y) -> y.getQuality() - x.getQuality());
            for (android.speech.tts.Voice v : list) {
                if (v.isNetworkConnectionRequired() || !v.getLocale().getLanguage().equals(Locale.getDefault().getLanguage())) continue;
                if (v.getFeatures() != null && v.getFeatures().contains(TextToSpeech.Engine.KEY_FEATURE_NOT_INSTALLED)) continue;
                all.put(new JSONObject().put("name", v.getName()).put("place", v.getLocale().getDisplayCountry()).put("good", v.getQuality() >= 400));
            }
        } catch (JSONException | RuntimeException e) {
            // an empty list
        }
        from.call("reply", id, 200, all.toString());
    }

    private void dropMouth() {
        main.removeCallbacks(restMouth);
        if (panel.car.on()) { main.postDelayed(restMouth, REST); return; } // it answers at any moment
        waiting.clear();
        dropNatural();
        if (mouth != null) mouth.shutdown();
        mouth = null;
        mouthReady = false;
        if (!listening) focus(false);
    }

    private static AudioAttributes attributes() {
        return new AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ASSISTANT).setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build();
    }

    /** Music and podcasts wait while we talk, and go on after: a moment later, as listening and speaking follow each other. */
    private void focus(boolean on) {
        main.removeCallbacks(release);
        if (panel.car.on()) return; // the sound is ours until it is turned off
        if (!on) { main.postDelayed(release, 700); return; }
        if (focus != null) return;
        focus = new AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT).setAudioAttributes(attributes())
            .setOnAudioFocusChangeListener(change -> main.post(() -> {
                if (change == AudioManager.AUDIOFOCUS_LOSS) focus = null;
                if (change < 0 && !listening) tell("lost", ""); // while we listen, it is Android's recogniser that takes it
            })).build();
        ((AudioManager) panel.a.getSystemService(Context.AUDIO_SERVICE)).requestAudioFocus(focus);
    }

    private void release() {
        if (focus != null) ((AudioManager) panel.a.getSystemService(Context.AUDIO_SERVICE)).abandonAudioFocusRequest(focus);
        focus = null;
    }

    /** In use, or used in the last minute. */
    boolean active() {
        return ears != null || mouth != null || panel.car.on();
    }

    void destroy() {
        panel.car.stop();
        dropEars();
        dropMouth();
        main.removeCallbacks(release);
        release();
        page = null;
    }
}
