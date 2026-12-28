package ua.nika.playstream;

import android.content.Context;

import org.json.JSONArray;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;

/** Бібліотека на телефоні: історія, збережені, завантажене, підписки, кеш головної. Усе в JSON. */
final class Library {
    static final String HISTORY = "history";
    static final String SAVED = "saved";
    static final String DOWNLOADS = "downloads";
    static final String SUBS = "subs";
    static final String FEED = "feed";
    static final String HOME = "home";

    /** Версія 13: прибрані зі «Сповіщень» ролики, щоб перевірка не повертала їх. */
    static final String HIDDEN = "feed_hidden";
    static final String FEED_CLEARED = "feed_cleared_at";

    private static final int MAX_HISTORY = 300;
    private static final int MAX_FEED = 300;

    private Library() { }

    private static File file(Context c, String name) {
        return new File(c.getApplicationContext().getFilesDir(), name + ".json");
    }

    static synchronized List<Item> list(Context c, String name) {
        File f = file(c, name);
        if (!f.exists()) return new ArrayList<>();
        try (FileInputStream in = new FileInputStream(f)) {
            return Item.fromArray(new JSONArray(NpDownloader.read(in)));
        } catch (Exception e) {
            Journal.add(c, "бібліотека: не прочитано " + name + " " + e);
            return new ArrayList<>();
        }
    }

    static synchronized void save(Context c, String name, List<Item> items) {
        File f = file(c, name);
        File tmp = new File(f.getPath() + ".tmp");
        try (FileOutputStream o = new FileOutputStream(tmp)) {
            o.write(Item.toArray(items).toString().getBytes(StandardCharsets.UTF_8));
        } catch (Exception e) {
            Journal.add(c, "бібліотека: не збережено " + name + " " + e);
            return;
        }
        if (!tmp.renameTo(f)) {
            f.delete();
            tmp.renameTo(f);
        }
    }

    private static boolean same(Item a, Item b) {
        if (a.kind == Item.CHANNEL || b.kind == Item.CHANNEL) {
            if (!a.extra.isEmpty() && a.extra.equals(b.extra)) return true;
            return a.url.equals(b.url);
        }
        if (a.kind == Item.FILE || b.kind == Item.FILE) return a.extra.equals(b.extra);
        return Item.videoId(a.url).equals(Item.videoId(b.url));
    }

    static synchronized boolean contains(Context c, String name, Item item) {
        for (Item i : list(c, name)) if (same(i, item)) return true;
        return false;
    }

    /** Додати на початок (без повторів). */
    static synchronized void addFirst(Context c, String name, Item item, int max) {
        List<Item> l = list(c, name);
        for (Iterator<Item> it = l.iterator(); it.hasNext(); ) if (same(it.next(), item)) it.remove();
        l.add(0, item);
        while (max > 0 && l.size() > max) l.remove(l.size() - 1);
        save(c, name, l);
    }

    static synchronized void remove(Context c, String name, Item item) {
        List<Item> l = list(c, name);
        for (Iterator<Item> it = l.iterator(); it.hasNext(); ) if (same(it.next(), item)) it.remove();
        save(c, name, l);
    }

    // ---------- Версія 41 / 17: плейлисти в програмі (власні й збережені з YouTube) ----------
    // Реєстр: список папок (назва, extra «up:<номер>», url — звідки збережено, якщо з YouTube).
    // Треки кожного плейлиста — окремий файл up_<номер>.json.

    static final String PLREG = "plreg";

    static String plFile(String id) {
        return "up_" + id;
    }

    static synchronized List<Item> playlists(Context c) {
        return list(c, PLREG);
    }

    static synchronized String createPlaylist(Context c, String name, String srcUrl) {
        List<Item> l = list(c, PLREG);
        String id = "p" + Long.toString(System.currentTimeMillis(), 36) + l.size();
        Item f = Item.folder(name, "up:" + id);
        f.url = srcUrl == null ? "" : srcUrl;
        l.add(0, f);
        save(c, PLREG, l);
        return id;
    }

    static synchronized Item playlistBySource(Context c, String url) {
        if (url == null || url.isEmpty()) return null;
        for (Item p : list(c, PLREG)) if (url.equals(p.url)) return p;
        return null;
    }

    static synchronized String playlistName(Context c, String id) {
        for (Item p : list(c, PLREG)) if (("up:" + id).equals(p.extra)) return p.title;
        return "";
    }

    static synchronized void renamePlaylist(Context c, String id, String name) {
        List<Item> l = list(c, PLREG);
        for (Item p : l) if (("up:" + id).equals(p.extra)) p.title = name;
        save(c, PLREG, l);
    }

    static synchronized void deletePlaylist(Context c, String id) {
        List<Item> l = list(c, PLREG);
        for (Iterator<Item> it = l.iterator(); it.hasNext(); ) if (("up:" + id).equals(it.next().extra)) it.remove();
        save(c, PLREG, l);
        file(c, plFile(id)).delete();
    }

    /** Додати треки в плейлист без повторів; replace — замінити весь вміст (оновлення). Повертає, скільки додано. */
    static synchronized int addTracks(Context c, String id, List<Item> tracks, boolean replace) {
        String f = plFile(id);
        List<Item> cur = replace ? new ArrayList<Item>() : list(c, f);
        int added = 0;
        for (Item t : tracks) {
            boolean dup = false;
            for (Item x : cur) if (same(x, t)) { dup = true; break; }
            if (dup) continue;
            cur.add(Item.of(t.json()));
            added++;
        }
        save(c, f, cur);
        return added;
    }

    static void addHistory(Context c, Item item) {
        if (item.kind != Item.VIDEO || Plus.noHistory(c)) return;
        Item copy = Item.of(item.json());
        copy.time = System.currentTimeMillis();
        addFirst(c, HISTORY, copy, MAX_HISTORY);
    }

    /** Версія 13: прибрати ролик зі «Сповіщень» назавжди. */
    static synchronized void hideFromFeed(Context c, Item item) {
        remove(c, FEED, item);
        Item h = Item.video(item.url, "", "", "", -1);
        addFirst(c, HIDDEN, h, 500);
    }

    /** Версія 13: очистити «Сповіщення»; ролики, опубліковані раніше, більше не з'являться. */
    static synchronized void clearFeed(Context c) {
        long newest = System.currentTimeMillis();
        Cfg.put(c, FEED_CLEARED, newest);
        save(c, FEED, new ArrayList<>());
        save(c, HIDDEN, new ArrayList<>());
    }

    /** Нові ролики з підписок: додати, яких ще немає; найновіші зверху. */
    static synchronized void addFeed(Context c, List<Item> fresh) {
        List<Item> l = list(c, FEED);
        long clearedAt = Cfg.p(c).getLong(FEED_CLEARED, 0);
        java.util.Set<String> hidden = new java.util.HashSet<>();
        for (Item h : list(c, HIDDEN)) hidden.add(Item.videoId(h.url));
        for (Item n : fresh) {
            if (n.time > 0 && n.time <= clearedAt) continue;
            if (hidden.contains(Item.videoId(n.url))) continue;
            boolean have = false;
            for (Item i : l) if (same(i, n)) { have = true; break; }
            if (!have) l.add(n);
        }
        l.sort((a, b) -> Long.compare(b.time, a.time));
        while (l.size() > MAX_FEED) l.remove(l.size() - 1);
        save(c, FEED, l);
    }
}
