package com.termux.app.home;

import android.content.Context;
import android.content.pm.PackageManager;

import com.termux.shared.termux.TermuxConstants;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;

/**
 * The files of the app's own pages: what came with the app (assets/ui) with the person's own versions (~/ui) over them,
 * put together in files/pages, where the views load them from.
 *
 * ~/ui/NAME                a version of the person's own; settings of the pages are there too
 * ~/ui/.past/N/what.json   change N, with the texts from before it: every change can be taken back
 * ~/ui/.past/base/NAME     what came with the app when the person's version was begun: an update shows when it differs
 */
final class Screens {

    static final File MINE = new File(Commands.HOME, "ui");
    private static final File PAST = new File(MINE, ".past"), BASE = new File(PAST, "base");
    private static final File PAGES = new File(TermuxConstants.TERMUX_FILES_DIR_PATH, "pages");
    private static final String BUILT_IN = "file:///android_asset/ui/", CODE = "[\\w-]{1,60}\\.(html|css|js|svg)";
    /** Made to be changed by the person: an update of the app has nothing to add to these. */
    private static final List<String> THEIRS = Arrays.asList("mine.css", "mine.js", "tiles.json", "look.json");
    private static final int KEEP = 20;

    private final Context c;
    private final Set<String> builtIn = new TreeSet<>();
    private List<String> old = new ArrayList<>();
    private String stamp = "";

    Screens(Context context) {
        c = context;
        try {
            String[] all = c.getAssets().list("ui");
            if (all != null) Collections.addAll(builtIn, all);
        } catch (IOException e) {
            // no pages in this build
        }
    }

    // ---- files

    /** null when there is no such file. */
    static String read(File f) {
        try {
            return f.isFile() ? new String(Files.readAllBytes(f.toPath()), StandardCharsets.UTF_8) : null;
        } catch (IOException e) {
            return null;
        }
    }

    /** All of it or nothing: what was there stays until the new one is complete. */
    static void write(File f, String text) throws IOException {
        File part = new File(f.getPath() + ".part");
        //noinspection ResultOfMethodCallIgnored
        f.getParentFile().mkdirs();
        try (FileOutputStream out = new FileOutputStream(part)) {
            out.write(text.getBytes(StandardCharsets.UTF_8));
        }
        if (!part.renameTo(f)) throw new IOException("Could not write " + f.getName());
    }

    @SuppressWarnings("ResultOfMethodCallIgnored")
    private static void drop(File dir) {
        File[] all = dir.listFiles();
        for (File f : all == null ? new File[0] : all) f.delete();
        dir.delete();
    }

    /** What the pages load by address (they read their settings in another way). */
    private static List<File> loaded() {
        File[] all = MINE.listFiles((dir, name) -> name.matches("[\\w-]{1,60}\\.(html|css|js|svg|png|jpe?g|webp|gif|woff2)"));
        List<File> list = new ArrayList<>(Arrays.asList(all == null ? new File[0] : all));
        Collections.sort(list);
        return list;
    }

    /** What came with the app under this name, or null. */
    String original(String name) {
        if (!builtIn.contains(name)) return null;
        try (InputStream in = c.getAssets().open("ui/" + name)) {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] part = new byte[16384];
            for (int n; (n = in.read(part)) > 0; ) out.write(part, 0, n);
            return new String(out.toByteArray(), StandardCharsets.UTF_8);
        } catch (IOException e) {
            return null;
        }
    }

    /** What is in use: the person's own version, else what came with the app, else null. */
    private String text(String name) {
        String mine = read(new File(MINE, name));
        return mine != null ? mine : original(name);
    }

    /** Puts the pages together again when the app was updated or one of the person's files is another now. */
    private void gather() {
        StringBuilder is = new StringBuilder();
        try {
            is.append(c.getPackageManager().getPackageInfo(c.getPackageName(), 0).lastUpdateTime);
        } catch (PackageManager.NameNotFoundException e) {
            is.append('?');
        }
        List<File> mine = loaded();
        for (File f : mine) is.append('\n').append(f.getName()).append(' ').append(f.length()).append(' ').append(f.lastModified());
        if (is.toString().equals(stamp)) return;
        try {
            if (!is.toString().equals(read(new File(PAGES, "stamp")))) {
                drop(PAGES);
                //noinspection ResultOfMethodCallIgnored
                PAGES.mkdirs();
                for (String name : builtIn) try (InputStream in = c.getAssets().open("ui/" + name)) {
                    Files.copy(in, new File(PAGES, name).toPath());
                }
                for (File f : mine) Files.copy(f.toPath(), new File(PAGES, f.getName()).toPath(), java.nio.file.StandardCopyOption.REPLACE_EXISTING);
                write(new File(PAGES, "stamp"), is.toString());
            }
            List<String> behind = new ArrayList<>();
            for (File f : mine) {
                String name = f.getName(), came = name.matches(CODE) && !THEIRS.contains(name) ? original(name) : null;
                if (came == null) continue;
                String base = read(new File(BASE, name));
                if (base == null) write(new File(BASE, name), came); else if (!base.equals(came)) behind.add(name);
            }
            old = behind;
            stamp = is.toString();
        } catch (IOException e) {
            stamp = "";
            android.util.Log.w("Shell", "pages: " + e);
        }
    }

    synchronized String address(String name) {
        gather();
        File f = new File(PAGES, name);
        return stamp.isEmpty() || !f.isFile() ? BUILT_IN + name : "file://" + f.getPath();
    }

    static boolean isOurs(String url) {
        return !url.contains("..") && (url.startsWith(BUILT_IN) || url.startsWith("file://" + PAGES.getPath() + "/"));
    }

    /** The icons on Home: the person's own list, else the one that came with the app. */
    synchronized JSONArray tiles() throws JSONException {
        try {
            return new JSONArray(now("tiles.json"));
        } catch (JSONException e) {
            return new JSONArray(String.valueOf(original("tiles.json")));
        }
    }

    // ---- what Claude gets, and gives back

    /** Every text that can be changed, by name. */
    synchronized JSONObject all() throws JSONException {
        Set<String> names = new TreeSet<>(builtIn);
        for (File f : loaded()) names.add(f.getName());
        names.addAll(THEIRS);
        JSONObject o = new JSONObject();
        for (String n : names) if (n.matches(CODE) || THEIRS.contains(n)) o.put(n, now(n));
        return o;
    }

    private String now(String name) {
        String t = text(name);
        return t != null ? t : name.equals("look.json") ? "{\"theme\":\"dark\"}" : "";
    }

    /** The same with NAME-was and NAME-new beside each page that a newer version came for: to bring the person's changes over. */
    synchronized JSONObject withNew() throws JSONException {
        JSONObject o = all();
        for (String n : old()) {
            int dot = n.lastIndexOf('.');
            o.put(n.substring(0, dot) + "-new" + n.substring(dot), original(n));
            o.put(n.substring(0, dot) + "-was" + n.substring(dot), read(new File(BASE, n)));
        }
        return o;
    }

    /** Of what came back, the files that are other than what is in use. */
    synchronized Map<String, String> news(JSONObject files) throws JSONException {
        Map<String, String> out = new TreeMap<>();
        for (Iterator<String> i = files.keys(); i.hasNext(); ) {
            String n = i.next(), t = files.getString(n);
            if ((n.matches(CODE) && !n.matches(".*-(new|was)\\.\\w+") || THEIRS.contains(n)) && !t.equals(now(n))) out.put(n, t);
        }
        return out;
    }

    // ---- changes

    private static List<Integer> numbers() {
        List<Integer> all = new ArrayList<>();
        String[] names = PAST.list();
        for (String n : names == null ? new String[0] : names) if (n.matches("\\d{1,9}") && new File(PAST, n + "/what.json").isFile()) all.add(Integer.parseInt(n));
        Collections.sort(all);
        return all;
    }

    @SuppressWarnings("ResultOfMethodCallIgnored")
    private void put(String name, String text, boolean onNew) throws IOException {
        File f = new File(MINE, name), base = new File(BASE, name);
        if (text == null) {
            f.delete();
            base.delete();
            return;
        }
        String came = !f.isFile() || onNew ? original(name) : null;
        if (came != null && !THEIRS.contains(name)) write(base, came);
        write(f, text);
    }

    /** Takes these texts over (null: the person's version goes) as one change; its number is what undo() wants. */
    synchronized int apply(Map<String, String> files, String wish, boolean onNew) throws IOException, JSONException {
        List<Integer> past = numbers();
        int n = past.isEmpty() ? 1 : past.get(past.size() - 1) + 1;
        JSONObject before = new JSONObject();
        for (String name : files.keySet()) {
            String t = read(new File(MINE, name));
            before.put(name, t == null ? JSONObject.NULL : t);
        }
        write(new File(PAST, n + "/what.json"), new JSONObject().put("when", System.currentTimeMillis()).put("wish", wish).put("files", before).toString());
        for (Map.Entry<String, String> e : files.entrySet()) put(e.getKey(), e.getValue(), onNew);
        while (past.size() >= KEEP) drop(new File(PAST, String.valueOf(past.remove(0))));
        return n;
    }

    /** Takes back change n and what was changed after it. */
    synchronized void undo(int n) throws IOException, JSONException {
        List<Integer> past = numbers();
        for (int i = past.size() - 1; i >= 0 && past.get(i) >= n; i--) {
            File dir = new File(PAST, String.valueOf(past.get(i)));
            JSONObject files = new JSONObject(String.valueOf(read(new File(dir, "what.json")))).getJSONObject("files");
            for (Iterator<String> k = files.keys(); k.hasNext(); ) {
                String name = k.next();
                put(name, files.isNull(name) ? null : files.getString(name), false);
            }
            drop(dir);
        }
    }

    /** [{n, wish, when, later}], the newest first; later: something else was changed after it. */
    synchronized JSONArray changes() throws JSONException {
        JSONArray all = new JSONArray();
        List<Integer> past = numbers();
        for (int i = past.size() - 1; i >= 0; i--) {
            JSONObject o = new JSONObject(String.valueOf(read(new File(PAST, past.get(i) + "/what.json"))));
            all.put(new JSONObject().put("n", past.get(i)).put("wish", o.optString("wish")).put("when", o.optLong("when")).put("later", i < past.size() - 1));
        }
        return all;
    }

    /** All pages as they came with the app, or only those that a newer version came for. New pages of the person's own stay. */
    synchronized void asItCame(boolean onlyOld) throws IOException, JSONException {
        Map<String, String> files = new TreeMap<>();
        for (String n : onlyOld ? old() : own()) files.put(n, null);
        if (!files.isEmpty()) apply(files, onlyOld ? "The new version of " + String.join(", ", files.keySet()) : "Everything as it came", false);
    }

    /** What the person has an own version of. */
    synchronized List<String> own() {
        List<String> all = new ArrayList<>();
        Set<String> names = new TreeSet<>(THEIRS);
        for (String n : builtIn) if (n.matches(CODE)) names.add(n);
        for (String n : names) if (new File(MINE, n).isFile()) all.add(n);
        return all;
    }

    /** Pages of the person's own that a newer version came for since. */
    synchronized List<String> old() {
        gather();
        return new ArrayList<>(old);
    }

    synchronized void keepMine() throws IOException {
        for (String n : old()) write(new File(BASE, n), original(n));
        stamp = "";
    }
}
