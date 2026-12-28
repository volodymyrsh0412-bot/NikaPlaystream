package ua.nika.playstream;

import android.content.Context;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Підписки з файлів інших програм: NewPipe (JSON і ZIP), FreeTube, OPML. Повертають «UC… → назва». */
final class Imports {
    private static final Pattern UC = Pattern.compile("UC[A-Za-z0-9_-]{22}");

    private Imports() { }

    /** null — це не NewPipe, не FreeTube і не OPML (тоді, мабуть, CSV з Google Takeout). */
    static Map<String, String> parse(String s) {
        String t = s == null ? "" : s.trim();
        if (t.startsWith("\uFEFF")) t = t.substring(1).trim();
        LinkedHashMap<String, String> out = new LinkedHashMap<>();
        if (t.startsWith("<")) {
            Matcher m = Pattern.compile("<outline\\b[^>]*>").matcher(t);
            while (m.find()) {
                Matcher id = UC.matcher(m.group());
                if (!id.find()) continue;
                Matcher n = Pattern.compile("\\b(?:title|text)=\"([^\"]*)\"").matcher(m.group());
                out.put(id.group(), n.find() ? Subs.unescape(n.group(1)) : id.group());
            }
            return out;
        }
        if (!t.startsWith("{") && !t.startsWith("[")) return null;
        // Спершу файл цілком, а коли не вийшло — рядок за рядком (FreeTube пише по одному запису в рядку).
        try {
            Object v = new org.json.JSONTokener(t).nextValue();
            collect(v, out);
        } catch (Exception ignored) { }
        for (String line : t.split("\r?\n")) {
            if (!line.trim().startsWith("{")) continue;
            try {
                collect(new JSONObject(line), out);
            } catch (Exception ignored) { }
        }
        return out;
    }

    private static void collect(Object v, Map<String, String> out) {
        if (v instanceof JSONArray) {
            JSONArray a = (JSONArray) v;
            for (int k = 0; k < a.length(); k++) collect(a.opt(k), out);
            return;
        }
        if (!(v instanceof JSONObject)) return;
        JSONObject o = (JSONObject) v;
        if (o.optJSONArray("subscriptions") != null) {
            collect(o.optJSONArray("subscriptions"), out);
            return;
        }
        Matcher m = UC.matcher(o.optString("url", "") + " " + o.optString("id", "") + " " + o.optString("channelId", ""));
        if (m.find()) {
            String n = o.optString("name", o.optString("title", ""));
            out.put(m.group(), n.isEmpty() ? m.group() : n);
        }
    }

    /** Копія NewPipe (ZIP з newpipe.db): підписки в out, плейлисти — одразу в «Збережені». Повертає, скільки плейлистів. */
    static int newPipeDb(Context c, InputStream db, Map<String, String> out) throws Exception {
        File f = new File(c.getCacheDir(), "np-import-" + System.nanoTime() + ".db");
        try {
            try (FileOutputStream o = new FileOutputStream(f)) {
                byte[] b = new byte[65536];
                int n;
                while ((n = db.read(b)) > 0) o.write(b, 0, n);
            }
            int lists = 0;
            SQLiteDatabase d = SQLiteDatabase.openDatabase(f.getPath(), null, SQLiteDatabase.OPEN_READWRITE);
            try {
                try (Cursor q = d.rawQuery("SELECT url, name FROM subscriptions WHERE service_id = 0", null)) {
                    while (q.moveToNext()) {
                        Matcher m = UC.matcher(String.valueOf(q.getString(0)));
                        if (m.find()) out.put(m.group(), q.getString(1) == null ? m.group() : q.getString(1));
                    }
                }
                try (Cursor p = d.rawQuery("SELECT uid, name FROM playlists", null)) {
                    while (p.moveToNext()) {
                        java.util.List<Item> l = new java.util.ArrayList<>();
                        try (Cursor q = d.rawQuery("SELECT s.url, s.title, s.uploader, s.duration FROM playlist_stream_join j JOIN streams s"
                                + " ON s.uid = j.stream_id WHERE j.playlist_id = ? ORDER BY j.join_index", new String[]{p.getString(0)})) {
                            while (q.moveToNext()) l.add(Item.video(q.getString(0), q.getString(1), q.getString(2), "", q.getLong(3)));
                        }
                        if (l.isEmpty()) continue;
                        Item have = null;
                        for (Item x : Library.playlists(c)) if (x.title.equals(p.getString(1))) have = x;
                        String id = have != null ? have.extra.substring(3) : Library.createPlaylist(c, p.getString(1), "");
                        Library.addTracks(c, id, l, false);
                        lists++;
                    }
                } catch (Exception e) {
                    Journal.add(c, "імпорт NewPipe, плейлисти: " + e);
                }
            } finally {
                d.close();
            }
            return lists;
        } finally {
            new File(f.getPath() + "-journal").delete();
            f.delete();
        }
    }
}
