package com.termux.app.home;

import android.content.ContentResolver;
import android.content.Intent;
import android.database.Cursor;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.ImageDecoder;
import android.graphics.pdf.PdfRenderer;
import android.media.ThumbnailUtils;
import android.net.Uri;
import android.os.Bundle;
import android.os.ParcelFileDescriptor;
import android.provider.MediaStore;
import android.util.Size;
import android.webkit.MimeTypeMap;

import androidx.core.content.FileProvider;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Locale;
import java.util.UUID;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

/** What the Files page needs from Android: lists, small pictures, PDF pages, text, and other apps to open a file with. */
final class Viewer {

    private static final Object PDF = new Object(); // Android's PDF reader does one thing at a time
    private static final long CACHE = 80L << 20;

    private final HomePanel panel;
    /** Small pictures are made by two threads, which end when there is nothing to do. */
    final ThreadPoolExecutor artists = new ThreadPoolExecutor(2, 2, 10, TimeUnit.SECONDS, new LinkedBlockingQueue<>());
    private boolean tidied;

    Viewer(HomePanel panel) {
        this.panel = panel;
        artists.allowCoreThreadTimeOut(true);
    }

    /** The file a path means, also when it is a path inside Ubuntu. */
    static File real(String path) {
        if (path.startsWith("file://")) path = Uri.parse(path).getPath();
        if (path.startsWith("~")) path = "/root" + path.substring(1);
        File f = new File(path), u = new File(Commands.UBUNTU, path);
        return !f.exists() && u.exists() ? u : f;
    }

    private static JSONObject about(File f, long ms) throws JSONException {
        return new JSONObject().put("path", f.getPath()).put("name", f.getName()).put("dir", f.isDirectory())
            .put("size", f.length()).put("when", f.lastModified()).put("ms", ms);
    }

    String list(String path) throws JSONException, IOException {
        File dir = real(path);
        File[] all = dir.listFiles();
        if (all == null) throw new IOException(dir.exists() ? "This folder cannot be opened." : "There is no such folder: " + path);
        Arrays.sort(all, (x, y) -> x.isDirectory() != y.isDirectory() ? (x.isDirectory() ? -1 : 1) : x.getName().compareToIgnoreCase(y.getName()));
        JSONArray out = new JSONArray();
        for (File f : all) if (out.length() < 3000) out.put(about(f, 0));
        return new JSONObject().put("path", dir.getPath()).put("up", dir.getParent()).put("files", out).put("more", all.length > 3000).toString();
    }

    String about(String path) throws JSONException, IOException {
        File f = real(path);
        if (!f.exists()) throw new IOException("Not on this phone, or not to be seen from here: " + path);
        return about(f, 0).toString();
    }

    /** The newest files of these kinds that Android knows of, without looking through folders. */
    String recent(JSONArray endings, String words, int limit) throws JSONException {
        StringBuilder where = new StringBuilder("_size>0 AND mime_type IS NOT NULL");
        String[] args = new String[endings.length() + (words.isEmpty() ? 0 : 1)];
        int n = 0;
        for (int i = 0; i < endings.length(); i++) {
            where.append(i == 0 ? " AND (" : " OR ").append("_data LIKE ?");
            args[n++] = "%." + endings.getString(i);
        }
        if (n > 0) where.append(')');
        if (!words.isEmpty()) {
            where.append(" AND _display_name LIKE ? ESCAPE '\\'");
            args[n] = "%" + words.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_").replace(' ', '%') + "%";
        }
        Bundle q = new Bundle();
        q.putString(ContentResolver.QUERY_ARG_SQL_SELECTION, where.toString());
        q.putStringArray(ContentResolver.QUERY_ARG_SQL_SELECTION_ARGS, args);
        q.putString(ContentResolver.QUERY_ARG_SQL_SORT_ORDER, "date_modified DESC");
        q.putInt(ContentResolver.QUERY_ARG_LIMIT, limit);
        JSONArray out = new JSONArray();
        try (Cursor c = panel.a.getContentResolver().query(MediaStore.Files.getContentUri("external"), new String[]{"_data", "duration"}, q, null)) {
            while (c != null && c.moveToNext()) {
                File f = new File(c.getString(0));
                if (f.isFile()) out.put(about(f, c.getLong(1)));
            }
        }
        return new JSONObject().put("files", out).toString();
    }

    private File kept(File f, String what) {
        File dir = new File(panel.a.getCacheDir(), "view");
        //noinspection ResultOfMethodCallIgnored
        dir.mkdirs();
        synchronized (this) {
            if (!tidied) {
                tidied = true;
                File[] old = dir.listFiles();
                long sum = 0;
                if (old != null) {
                    Arrays.sort(old, (x, y) -> Long.compare(y.lastModified(), x.lastModified()));
                    for (File o : old) if ((sum += o.length()) > CACHE) o.delete();
                }
            }
        }
        String id = f.getPath() + '\n' + f.lastModified() + '\n' + f.length() + '\n' + what;
        return new File(dir, UUID.nameUUIDFromBytes(id.getBytes(StandardCharsets.UTF_8)) + ".jpg");
    }

    private static void write(Bitmap b, File to, int quality) throws IOException {
        File part = new File(to.getPath() + "." + Thread.currentThread().getId());
        try (FileOutputStream out = new FileOutputStream(part)) {
            b.compress(Bitmap.CompressFormat.JPEG, quality, out);
        }
        b.recycle();
        if (!part.renameTo(to)) throw new IOException("no room");
    }

    /** A picture of the file, at most so large, as a file address: also for what a web page cannot show itself (HEIC). */
    String picture(String path, int size) throws IOException {
        File f = real(path), out = kept(f, "p" + size);
        if (!out.exists()) {
            String n = f.getName().toLowerCase(Locale.ROOT);
            if (n.endsWith(".pdf")) return page(f, 0, size, new int[3]);
            Bitmap b;
            if (n.matches(".*\\.(mp4|m4v|webm|mkv|mov|3gp|avi|ts)")) b = ThumbnailUtils.createVideoThumbnail(f, new Size(size, size), null);
            else if (n.matches(".*\\.(mp3|m4a|aac|ogg|opus|flac|wav)")) b = ThumbnailUtils.createAudioThumbnail(f, new Size(size, size), null);
            else b = ImageDecoder.decodeBitmap(ImageDecoder.createSource(f), (d, info, s) -> {
                    int most = Math.max(info.getSize().getWidth(), info.getSize().getHeight());
                    if (most > size) d.setTargetSize(Math.max(1, info.getSize().getWidth() * size / most), Math.max(1, info.getSize().getHeight() * size / most));
                    d.setAllocator(ImageDecoder.ALLOCATOR_SOFTWARE);
                });
            write(b, out, size > 1000 ? 90 : 80);
        }
        return "file://" + out.getPath();
    }

    /** One page of a PDF; about gets {pages, width, height}. */
    private String page(File f, int page, int width, int[] about) throws IOException {
        File out = kept(f, "pdf" + page + "/" + width);
        synchronized (PDF) {
            try (ParcelFileDescriptor fd = ParcelFileDescriptor.open(f, ParcelFileDescriptor.MODE_READ_ONLY); PdfRenderer r = new PdfRenderer(fd)) {
                about[0] = r.getPageCount();
                if (page < 0 || page >= about[0]) throw new IOException("no such page");
                try (PdfRenderer.Page p = r.openPage(page)) {
                    about[1] = p.getWidth();
                    about[2] = p.getHeight();
                    if (!out.exists()) {
                        Bitmap b = Bitmap.createBitmap(width, Math.min(8000, Math.max(1, width * p.getHeight() / Math.max(1, p.getWidth()))), Bitmap.Config.ARGB_8888);
                        b.eraseColor(Color.WHITE);
                        p.render(b, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY);
                        write(b, out, 88);
                    }
                }
            } catch (SecurityException e) {
                throw new IOException("This PDF has a password: open it with another app.");
            }
        }
        return "file://" + out.getPath();
    }

    String pdf(String path, int page, int width) throws IOException, JSONException {
        int[] about = new int[3];
        String url = page(real(path), page, Math.max(200, Math.min(2400, width)), about);
        return new JSONObject().put("url", url).put("pages", about[0]).put("w", about[1]).put("h", about[2]).toString();
    }

    /** The text of a file, 2 MB at most; nothing but "binary" when it is not text. */
    String text(String path) throws IOException, JSONException {
        File f = real(path);
        byte[] b = new byte[(int) Math.min(f.length(), 2 << 20)];
        int n = 0;
        try (FileInputStream in = new FileInputStream(f)) {
            for (int got; n < b.length && (got = in.read(b, n, b.length - n)) > 0; ) n += got;
        }
        for (int i = 0; i < Math.min(n, 8000); i++) if (b[i] == 0) return new JSONObject().put("binary", true).toString();
        return new JSONObject().put("text", new String(b, 0, n, StandardCharsets.UTF_8)).put("cut", f.length() > n).toString();
    }

    /** Writes a text file: all of it or nothing. */
    String save(String path, String text) throws IOException {
        File f = real(path), part = new File(f.getPath() + ".part");
        try (FileOutputStream out = new FileOutputStream(part)) {
            out.write(text.getBytes(StandardCharsets.UTF_8));
            out.getFD().sync();
        }
        if (f.canExecute() && !part.setExecutable(true)) panel.toast("It may need chmod +x again");
        if (!part.renameTo(f)) throw new IOException("It could not be saved.");
        return "{}";
    }

    /** Opens the file in another app, or sends it to one. */
    void other(String path, boolean send) {
        File f = real(path);
        String n = f.getName(), type = MimeTypeMap.getSingleton().getMimeTypeFromExtension(n.substring(n.lastIndexOf('.') + 1).toLowerCase(Locale.ROOT));
        if (type == null) type = "application/octet-stream";
        Uri u = FileProvider.getUriForFile(panel.a, panel.a.getPackageName() + ".view", f); // this file only, to read only
        Intent i = new Intent(send ? Intent.ACTION_SEND : Intent.ACTION_VIEW).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        if (send) i.setType(type).putExtra(Intent.EXTRA_STREAM, u); else i.setDataAndType(u, type);
        i.setClipData(android.content.ClipData.newRawUri("", u));
        panel.main(() -> {
            try {
                panel.a.startActivity(Intent.createChooser(i, null).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION));
            } catch (RuntimeException e) {
                panel.toast("No app here opens this");
            }
        });
    }
}
