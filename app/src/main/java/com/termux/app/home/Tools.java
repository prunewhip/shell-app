package com.termux.app.home;

import android.app.ActivityManager;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.hardware.camera2.CameraAccessException;
import android.hardware.camera2.CameraCharacteristics;
import android.hardware.camera2.CameraManager;
import android.media.AudioManager;
import android.net.ConnectivityManager;
import android.net.NetworkCapabilities;
import android.net.Uri;
import android.os.BatteryManager;
import android.provider.AlarmClock;
import android.provider.CalendarContract;
import android.provider.Settings;
import android.text.format.DateUtils;
import android.util.Base64;
import android.util.Xml;
import android.view.KeyEvent;

import com.termux.app.TermuxActivity;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;
import org.xmlpull.v1.XmlPullParser;
import org.xmlpull.v1.XmlPullParserException;

import java.io.BufferedReader;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.StringReader;
import java.net.HttpURLConnection;
import java.nio.charset.StandardCharsets;
import java.text.ParseException;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * What Claude can do in the app by itself. chat.py offers these to it as tools (TOOLS there says what each one takes and
 * which of them need the person's yes), sends an order here when Claude uses one, and gets back what came of it.
 */
final class Tools {

    /** Why something was not done, for Claude to read. */
    private static final class No extends Exception {
        No(String why) { super(why); }
    }

    private static final int PICTURE = 720; // px wide: enough to read, and few tokens

    private final HomePanel panel;
    private Thread line;
    private HttpURLConnection open;
    private volatile double scale = 1; // a place in the last picture times this is the place on the screen

    Tools(HomePanel panel) {
        this.panel = panel;
    }

    // ---- the orders

    /** From now on the app is there for orders, for as long as Claude's side runs. */
    synchronized void listen() {
        if (line != null && line.isAlive()) return;
        line = new Thread(this::hear, "orders");
        line.start();
    }

    synchronized void destroy() {
        HttpURLConnection c = open;
        open = null;
        line = null;
        if (c != null) new Thread(c::disconnect).start(); // not on the main thread
    }

    private void hear() {
        long began;
        do {
            began = System.currentTimeMillis();
            try {
                HttpURLConnection c = panel.chat.orders();
                synchronized (this) {
                    if (Thread.currentThread() != line) return;
                    open = c;
                }
                BufferedReader r = new BufferedReader(new InputStreamReader(c.getInputStream(), StandardCharsets.UTF_8));
                for (String l; (l = r.readLine()) != null; ) {
                    if (l.isEmpty()) continue;
                    JSONObject o = new JSONObject(l);
                    panel.pool.execute(() -> carryOut(o));
                }
                panel.chat.ended();
                Thread.sleep(1000);
            } catch (IOException | JSONException | RuntimeException e) {
                panel.chat.ended();
            } catch (InterruptedException e) {
                return;
            }
            synchronized (this) { if (Thread.currentThread() != line) return; }
        } while (System.currentTimeMillis() - began > 5000 && panel.chat.stands());
    }

    private void carryOut(JSONObject order) {
        JSONObject back = new JSONObject();
        try {
            boolean ok = false;
            String text;
            try {
                text = run(order.getString("name"), order.getJSONObject("args"), back);
                ok = true;
            } catch (No | IOException | RuntimeException e) {
                text = String.valueOf(e.getMessage());
            }
            panel.chat.json("POST", "/did", back.put("id", order.getString("id")).put("ok", ok).put("text", text));
        } catch (IOException | JSONException e) {
            android.util.Log.w("Shell", "order: " + e);
        }
    }

    private String run(String name, JSONObject a, JSONObject back) throws No, IOException, JSONException {
        switch (name) {
            case "make_podcast":
            case "make_lesson": return make(a);
            case "podcasts": return podcasts();
            case "player": return player(a);
            case "open": return open(a.getString("name"));
            case "show": return show(a.getString("path"));
            case "phone": return phone(a);
            case "open_web": return openWeb(a.getString("url"));
            case "terminal": return terminal(a.getString("name"), a.getString("command"));
            case "phone_look": return look(back);
            case "phone_touch": return touch(a);
            default: throw new No("This version of the app cannot do that: " + name);
        }
    }

    // ---- podcasts and lessons (Vox's NowService makes and plays them)

    private String make(JSONObject a) throws No, IOException, JSONException {
        if (!a.has("script")) {
            panel.going.order("voices");
            return "The voices are being downloaded (360 MB, once). What waits is made after that by itself; the person sees both at the bottom of the screen.";
        }
        File job = File.createTempFile("make-", ".json", panel.a.getCacheDir());
        Screens.write(job, a.toString());
        panel.going.order("make", "job", job.getPath(), "voices", a.optBoolean("get_voices"));
        JSONObject now = panel.going.heard(job.getName(), 15_000);
        if (now == null) throw new No("Podcasts did not answer. Look with the tool podcasts before you try again.");
        String title = "“" + a.getString("title") + "”", wrong = now.optString("wrong");
        if (wrong.equals("voices")) return title + " is written and kept, but this phone does not have the natural voices yet: 360 MB, downloaded once. Ask the person whether "
            + "to get them now. If yes: make_podcast with only the title and get_voices; it is then made by itself. They can also tap “Get them” at the bottom of the screen.";
        if (!wrong.isEmpty()) throw new No(wrong);
        JSONObject m = now.optJSONObject("make");
        if (m != null && !m.optString("title").equals(a.getString("title"))) return title + " is written and waits for “" + m.optString("title") + "”, which is being made; then it is made by itself.";
        return title + " is being made now, about " + a.optInt("minutes", 10) + " minutes long. The person sees it at the bottom of the screen, with pause and stop, and can listen in "
            + "a few seconds while the rest is made. It stays in " + (a.has("quiz") ? "Learn, with its quiz." : "Podcasts.");
    }

    private File[] scripts() {
        File[] all = new File(panel.a.getExternalFilesDir(null), "podcasts").listFiles((dir, name) -> name.matches(".*\\.(txt|md)"));
        if (all == null) return new File[0];
        Arrays.sort(all, (x, y) -> Long.compare(y.lastModified(), x.lastModified()));
        return all;
    }

    private static String stem(File f) {
        return f.getName().replaceFirst("\\.[^.]+$", "");
    }

    private static File sound(File script) {
        return new File(script.getParentFile(), stem(script) + ".m4a");
    }

    private static String title(File script) {
        String text = Screens.read(script);
        Matcher m = Pattern.compile("(?m)\\A---\\s*\\n(?:.*\\n)*?title:\\s*(.+)$").matcher(text == null ? "" : text.substring(0, Math.min(600, text.length())));
        return m.find() ? m.group(1).trim() : stem(script).replace('-', ' ');
    }

    private String podcasts() throws JSONException {
        StringBuilder out = new StringBuilder();
        JSONObject now = panel.going.vox(), p = now.optJSONObject("play"), m = now.optJSONObject("make");
        if (p != null) out.append(p.optBoolean("on") ? "Playing: " : "Paused: ").append(p.optString("title")).append(", at ").append(DateUtils.formatElapsedTime(p.optLong("pos") / 1000))
            .append(" of ").append(DateUtils.formatElapsedTime(p.optLong("dur") / 1000)).append('\n');
        if (m != null) out.append("Being made: ").append(m.optString("title")).append(", ").append(Math.round(m.optDouble("done") * 100)).append(m.optBoolean("on") ? "%" : "%, paused").append(". Waiting: ")
            .append(m.optJSONArray("waiting")).append('\n');
        if (now.optJSONObject("fetch") != null) out.append("The voices are being downloaded.\n");
        File[] all = scripts();
        for (int i = 0; i < all.length && i < 60; i++) {
            String quiz = Screens.read(new File(all[i].getParentFile(), stem(all[i]) + ".quiz.json"));
            out.append(title(all[i])).append(" | ").append(sound(all[i]).isFile() ? sound(all[i]).getPath() : "only written, not made");
            if (quiz != null) out.append(" | lesson of ").append(new JSONObject(quiz).optString("subject"));
            out.append('\n');
        }
        return out.length() == 0 ? "There are no episodes yet." : out.toString();
    }

    private String player(JSONObject a) throws No {
        String how = a.optString("do"), what = a.optString("what").trim();
        switch (how) {
            case "play":
                if (what.isEmpty()) { panel.going.order("play"); return "Playing."; }
                File f = Viewer.real(what);
                String title = stem(f);
                if (!what.contains("/") || !f.isFile()) {
                    File best = null;
                    for (File s : scripts()) if (best == null && has(title(s) + " " + stem(s), what)) best = s;
                    if (best == null) throw new No("No episode has these words in its title, and there is no such file. The tool podcasts lists what there is.");
                    f = sound(best);
                    title = title(best);
                    JSONObject m = panel.going.vox().optJSONObject("make");
                    if (!f.isFile() && (m == null || !m.optString("path").equals(f.getPath()))) throw new No("“" + title + "” is written but was never made into sound.");
                }
                panel.going.order("play", "path", f.getPath(), "title", title);
                return "Playing “" + title + "”.";
            case "pause":
            case "stop": panel.going.order(how); break;
            case "skip": panel.going.order("by", "ms", (int) (a.optDouble("seconds", 30) * 1000)); break;
            case "make_pause": panel.going.order("make-pause"); break;
            case "make_go": panel.going.order("make-on"); break;
            case "make_stop": panel.going.order("make-stop"); break;
            default: throw new No("do is one of play, pause, stop, skip, make_pause, make_go, make_stop.");
        }
        return "Done.";
    }

    private static boolean has(String text, String words) {
        for (String w : words.toLowerCase(Locale.ROOT).split("[^\\p{L}\\p{N}]+")) if (!text.toLowerCase(Locale.ROOT).contains(w)) return false;
        return true;
    }

    // ---- the app's own screens

    /** Something is about to be shown: Android lets an app in the background open nothing, unless it was allowed to. */
    private void mayShow() throws No {
        if (!panel.isFront() && !Settings.canDrawOverlays(panel.a))
            throw new No("Shell is in the background, and Android lets it open nothing from there. The person can allow it: Home, Settings, Open screens. Or they open Shell and you try again.");
    }

    private void toFront() throws No {
        mayShow();
        if (!panel.isFront()) panel.a.startActivity(new Intent(panel.a, TermuxActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_REORDER_TO_FRONT));
    }

    private String open(String name) throws No, JSONException {
        String low = name.trim().toLowerCase(Locale.ROOT);
        JSONArray all = panel.screens.tiles();
        for (String[] s : new String[][]{{"Home", HomePanel.HOME}, {"Files", HomePanel.FILES}, {"Claude", HomePanel.CLAUDE}}) all.put(new JSONObject().put("name", s[0]).put("kind", "page").put("what", s[1]));
        all.put(new JSONObject().put("name", "Vox").put("kind", "screen").put("what", "scouterkit.ssh.MainActivity"));
        JSONObject found = null;
        StringBuilder names = new StringBuilder();
        for (int i = 0; i < all.length(); i++) {
            JSONObject t = all.getJSONObject(i);
            String n = t.optString("name"), l = n.toLowerCase(Locale.ROOT);
            names.append(i == 0 ? "" : ", ").append(n);
            if (l.equals(low) || found == null && !low.isEmpty() && l.contains(low)) found = t;
        }
        if (found == null) throw new No("There is no " + name + ". There is: " + names);
        toFront();
        String why = panel.parts.open(found);
        if (!why.isEmpty()) throw new No(why);
        return found.optString("name") + " is open.";
    }

    private String show(String path) throws No {
        File f = Viewer.real(path);
        if (!f.exists()) throw new No("The app cannot reach " + path + ". Copy it to /sdcard/Download and show that.");
        toFront();
        panel.main(() -> panel.send(HomePanel.FILES, f.getPath()));
        return "It is on the screen.";
    }

    private String openWeb(String url) throws No {
        Uri u = Uri.parse(url);
        if (!WebPanel.isWeb(u)) throw new No("Not a web address: " + url);
        toFront();
        panel.main(() -> { panel.parts.left(); panel.web.show(String.valueOf(u.getHost()), url); });
        return "It is on the screen.";
    }

    private String terminal(String name, String command) throws No {
        toFront();
        panel.main(() -> panel.run(name, ChatLink.here() ? "u " + quoted(command) : command));
        return "It runs in the terminal tab “" + name + "”, which the person sees now.";
    }

    static String quoted(String s) {
        return "'" + s.replace("'", "'\\''") + "'";
    }

    // ---- the phone

    private void start(Intent i, String none) throws No {
        mayShow();
        try {
            panel.a.startActivity(i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        } catch (RuntimeException e) {
            throw new No(none);
        }
    }

    private String phone(JSONObject a) throws No {
        String value = a.optString("value").trim(), label = a.optString("label").trim();
        double minutes = a.optDouble("minutes", 0);
        AudioManager sound = (AudioManager) panel.a.getSystemService(Context.AUDIO_SERVICE);
        switch (a.optString("do")) {
            case "app":
                app(value);
                return "It is open.";
            case "maps":
                start(new Intent(Intent.ACTION_VIEW, Uri.parse("https://www.google.com/maps/dir/?api=1&destination=" + Uri.encode(value))), "There is no map app.");
                return "The directions are open.";
            case "timer":
                if (minutes <= 0) throw new No("minutes is missing.");
                start(new Intent(AlarmClock.ACTION_SET_TIMER).putExtra(AlarmClock.EXTRA_LENGTH, (int) Math.round(minutes * 60)).putExtra(AlarmClock.EXTRA_MESSAGE, label)
                    .putExtra(AlarmClock.EXTRA_SKIP_UI, true), "The clock app does not take timers.");
                return "The timer runs.";
            case "alarm":
                Matcher t = Pattern.compile("(\\d{1,2}):(\\d{2})").matcher(value);
                if (!t.matches()) throw new No("value is the time as HH:MM, 24 hours.");
                start(new Intent(AlarmClock.ACTION_SET_ALARM).putExtra(AlarmClock.EXTRA_HOUR, Integer.parseInt(t.group(1))).putExtra(AlarmClock.EXTRA_MINUTES, Integer.parseInt(t.group(2)))
                    .putExtra(AlarmClock.EXTRA_MESSAGE, label).putExtra(AlarmClock.EXTRA_SKIP_UI, true), "The clock app does not take alarms.");
                return "The alarm is set for the next " + value + ".";
            case "event":
                Date at;
                try {
                    at = new SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.ROOT).parse(value);
                } catch (ParseException e) {
                    at = null;
                }
                if (at == null) throw new No("value is the start as YYYY-MM-DD HH:MM.");
                start(new Intent(Intent.ACTION_INSERT, CalendarContract.Events.CONTENT_URI).putExtra(CalendarContract.Events.TITLE, label)
                    .putExtra(CalendarContract.EXTRA_EVENT_BEGIN_TIME, at.getTime()).putExtra(CalendarContract.EXTRA_EVENT_END_TIME, at.getTime() + (long) ((minutes > 0 ? minutes : 60) * 60_000)), "There is no calendar app.");
                return "The calendar is open with it filled in; the person saves it.";
            case "call":
                start(new Intent(Intent.ACTION_DIAL, Uri.fromParts("tel", value, null)), "This device cannot call.");
                return "The dialler is open; the person taps call.";
            case "text":
                start(new Intent(Intent.ACTION_SENDTO, Uri.fromParts("smsto", label, null)).putExtra("sms_body", value), "There is no message app.");
                return "The message is filled in; the person sends it.";
            case "media":
                int key = value.equals("next") ? KeyEvent.KEYCODE_MEDIA_NEXT : value.equals("previous") ? KeyEvent.KEYCODE_MEDIA_PREVIOUS : value.equals("pause") ? KeyEvent.KEYCODE_MEDIA_PAUSE : KeyEvent.KEYCODE_MEDIA_PLAY;
                sound.dispatchMediaKeyEvent(new KeyEvent(KeyEvent.ACTION_DOWN, key));
                sound.dispatchMediaKeyEvent(new KeyEvent(KeyEvent.ACTION_UP, key));
                return "Done.";
            case "volume":
                int most = sound.getStreamMaxVolume(AudioManager.STREAM_MUSIC);
                sound.setStreamVolume(AudioManager.STREAM_MUSIC, (int) Math.round(number(value, 0, 100) * most / 100.0), 0);
                return "The volume is " + value + "%.";
            case "light":
                light(value.equals("on"));
                return "Done.";
            case "say":
                panel.main(() -> panel.voice.speak(null, "tool", value));
                return "It is being said.";
            case "status": return status(sound);
            default: throw new No("do is one of app, maps, timer, alarm, event, call, text, media, volume, light, say, status.");
        }
    }

    private static double number(String s, double low, double high) throws No {
        try {
            return Math.max(low, Math.min(high, Double.parseDouble(s)));
        } catch (NumberFormatException e) {
            throw new No("Not a number: " + s);
        }
    }

    private void app(String name) throws No {
        PackageManager all = panel.a.getPackageManager();
        ResolveInfo best = null;
        for (ResolveInfo r : all.queryIntentActivities(new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER), 0)) {
            String label = String.valueOf(r.loadLabel(all));
            if (label.equalsIgnoreCase(name) || r.activityInfo.packageName.equals(name)) { best = r; break; }
            if (best == null && !name.isEmpty() && label.toLowerCase(Locale.ROOT).contains(name.toLowerCase(Locale.ROOT))) best = r;
        }
        Intent i = best == null ? null : all.getLaunchIntentForPackage(best.activityInfo.packageName);
        if (i == null) throw new No("No app here is called " + name + ".");
        start(i, "It did not open.");
    }

    private void light(boolean on) throws No {
        CameraManager m = (CameraManager) panel.a.getSystemService(Context.CAMERA_SERVICE);
        try {
            for (String id : m.getCameraIdList()) {
                if (!Boolean.TRUE.equals(m.getCameraCharacteristics(id).get(CameraCharacteristics.FLASH_INFO_AVAILABLE))) continue;
                m.setTorchMode(id, on);
                return;
            }
        } catch (CameraAccessException e) {
            throw new No("The camera is in use.");
        }
        throw new No("This phone has no light.");
    }

    private String status(AudioManager sound) {
        Intent b = panel.a.registerReceiver(null, new IntentFilter(Intent.ACTION_BATTERY_CHANGED));
        ConnectivityManager net = (ConnectivityManager) panel.a.getSystemService(Context.CONNECTIVITY_SERVICE);
        NetworkCapabilities n = net.getNetworkCapabilities(net.getActiveNetwork());
        ActivityManager.MemoryInfo m = new ActivityManager.MemoryInfo();
        ((ActivityManager) panel.a.getSystemService(Context.ACTIVITY_SERVICE)).getMemoryInfo(m);
        String battery = b == null ? "?" : b.getIntExtra(BatteryManager.EXTRA_LEVEL, 0) * 100 / Math.max(1, b.getIntExtra(BatteryManager.EXTRA_SCALE, 100)) + "%" + (b.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) != 0 ? ", charging" : "");
        return "Battery " + battery + ". Network: " + (n == null ? "none" : n.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) ? "Wi-Fi" : n.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) ? "mobile" : "other")
            + ". Time: " + new SimpleDateFormat("EEEE yyyy-MM-dd HH:mm z", Locale.ENGLISH).format(new Date()) + ". Free: " + (Commands.HOME.getUsableSpace() >> 20) + " MB of storage, " + (m.availMem >> 20)
            + " MB of memory. Volume " + sound.getStreamVolume(AudioManager.STREAM_MUSIC) * 100 / Math.max(1, sound.getStreamMaxVolume(AudioManager.STREAM_MUSIC)) + "%.";
    }

    // ---- the phone's screen, through adb (PhoneLink)

    private void linked() throws No {
        String wrong = panel.phone.connect();
        if (!wrong.isEmpty()) throw new No(wrong + " The person links it once: Home, Settings, Phone control.");
    }

    private String look(JSONObject back) throws No, IOException, JSONException {
        linked();
        File f = File.createTempFile("look-", ".png", panel.a.getCacheDir());
        try {
            String[] r = Commands.output(panel.a, "adb exec-out screencap -p > " + quoted(f.getPath()), 20);
            BitmapFactory.Options o = new BitmapFactory.Options();
            o.inJustDecodeBounds = true;
            BitmapFactory.decodeFile(f.getPath(), o);
            if (o.outWidth <= 0) throw new No("The screen gave no picture. " + r[1].trim());
            scale = o.outWidth / (double) PICTURE;
            o.inSampleSize = Integer.highestOneBit(Math.max(1, (int) scale));
            o.inJustDecodeBounds = false;
            Bitmap whole = BitmapFactory.decodeFile(f.getPath(), o);
            Bitmap small = Bitmap.createScaledBitmap(whole, PICTURE, (int) Math.round(whole.getHeight() * (double) PICTURE / whole.getWidth()), true);
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            small.compress(Bitmap.CompressFormat.JPEG, 78, out);
            back.put("picture", Base64.encodeToString(out.toByteArray(), Base64.NO_WRAP));
        } finally {
            //noinspection ResultOfMethodCallIgnored
            f.delete();
        }
        String xml = Commands.output(panel.a, "adb shell " + quoted("f=/data/local/tmp/shell-look.xml; uiautomator dump $f >/dev/null 2>&1 && cat $f; rm -f $f"), 20)[1];
        String texts = xml.contains("<hierarchy") ? texts(xml.substring(xml.indexOf("<hierarchy"))) : "";
        return "Places are in pixels of this picture (x,y from its top left); phone_touch takes them as they are.\n" + (texts.isEmpty() ? "The texts could not be read just now, only the picture." : texts);
    }

    /** What is written on the screen and can be tapped, with its middle, in pixels of the picture. */
    private String texts(String xml) {
        List<String> all = new ArrayList<>();
        Pattern place = Pattern.compile("\\[(-?\\d+),(-?\\d+)]\\[(-?\\d+),(-?\\d+)]");
        try {
            XmlPullParser p = Xml.newPullParser();
            p.setInput(new StringReader(xml));
            for (int e = p.getEventType(); e != XmlPullParser.END_DOCUMENT && all.size() < 140; e = p.next()) {
                if (e != XmlPullParser.START_TAG || !"node".equals(p.getName())) continue;
                String text = p.getAttributeValue(null, "text"), says = p.getAttributeValue(null, "content-desc"), kind = String.valueOf(p.getAttributeValue(null, "class"));
                if (text == null || text.isEmpty()) text = says;
                boolean tap = "true".equals(p.getAttributeValue(null, "clickable")), field = kind.endsWith("EditText");
                if ((text == null || text.isEmpty()) && !field) continue;
                Matcher m = place.matcher(String.valueOf(p.getAttributeValue(null, "bounds")));
                if (!m.matches()) continue;
                long x = Math.round((Integer.parseInt(m.group(1)) + Integer.parseInt(m.group(3))) / 2 / scale), y = Math.round((Integer.parseInt(m.group(2)) + Integer.parseInt(m.group(4))) / 2 / scale);
                all.add(x + "," + y + (field ? " field " : tap ? " button " : " ") + "\"" + (text == null ? "" : text.length() > 160 ? text.substring(0, 160) + "…" : text).replace('\n', ' ') + "\"");
            }
        } catch (XmlPullParserException | IOException e) {
            // what was read until here
        }
        return String.join("\n", all);
    }

    private String touch(JSONObject a) throws No {
        String text = a.optString("text"), how;
        long x = Math.round(a.optInt("x") * scale), y = Math.round(a.optInt("y") * scale), x2 = Math.round(a.optInt("x2") * scale), y2 = Math.round(a.optInt("y2") * scale);
        switch (a.optString("do")) {
            case "tap": how = "input tap " + x + " " + y; break;
            case "hold": how = "input swipe " + x + " " + y + " " + x + " " + y + " 700"; break;
            case "swipe": how = "input swipe " + x + " " + y + " " + x2 + " " + y2 + " 300"; break;
            case "type": how = "input text " + quoted(text.replace(" ", "%s")); break;
            case "key":
                int key = Arrays.asList("back", "home", "enter", "recents").indexOf(text);
                if (key < 0) throw new No("text is one of back, home, enter, recents.");
                how = "input keyevent " + new int[]{KeyEvent.KEYCODE_BACK, KeyEvent.KEYCODE_HOME, KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_APP_SWITCH}[key];
                break;
            default: throw new No("do is one of tap, hold, swipe, type, key.");
        }
        linked();
        String[] r = Commands.output(panel.a, "adb shell " + quoted(how), 20);
        if (!"0".equals(r[0]) || !r[1].trim().isEmpty()) throw new No("The phone did not do it: " + r[1].trim());
        return "Done. Look again to see what came of it.";
    }
}
