package ua.nika.playstream;

import android.content.Context;
import android.content.SharedPreferences;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Map;

/**
 * Версія 36 / 12: пам'ять місця зупинки. Для кожного ролика, файлу, книжки чи музики запам'ятовується, де зупинились.
 * Продовжується тільки для елементів зі «Збережених» і «Завантаженого» (і своїх файлів): відкрив — грає з того місця.
 * Менше 10 секунд від початку або менше 10 секунд до кінця не запам'ятовується (тоді знову з початку).
 */
final class PosMem {
    static final String PREF = "posmem";
    private static final long EDGE = 10000;
    private static final int KEEP = 400;

    private PosMem() { }

    private static SharedPreferences sp(Context c) {
        return c.getApplicationContext().getSharedPreferences("playpos", Context.MODE_PRIVATE);
    }

    static boolean on(Context c) {
        return Cfg.p(c).getBoolean(PREF, true);
    }

    static String key(Item it) {
        if (it == null) return "";
        if (it.kind == Item.FILE && !it.extra.isEmpty()) return "f:" + it.extra;
        if (it.url == null || it.url.isEmpty()) return "";
        return "u:" + Item.videoId(it.url);
    }

    /** Чи треба продовжувати цей елемент з місця зупинки. */
    static boolean eligible(Context c, Item it) {
        if (!on(c) || key(it).isEmpty()) return false;
        if (it.kind == Item.FILE) return true;
        return Library.contains(c, Library.SAVED, it) || Library.contains(c, Library.DOWNLOADS, it);
    }

    static void save(Context c, Item it, long pos, long dur) {
        String k = key(it);
        if (k.isEmpty() || c == null || !on(c)) return;
        if (pos < EDGE || (dur > 0 && dur - pos < EDGE)) {
            if (sp(c).contains(k)) sp(c).edit().remove(k).apply();
            return;
        }
        sp(c).edit().putString(k, pos + "|" + dur + "|" + System.currentTimeMillis()).apply();
    }

    static long get(Context c, Item it) {
        String v = sp(c).getString(key(it), "");
        if (v.isEmpty()) return 0;
        try {
            return Long.parseLong(v.split("\\|")[0]);
        } catch (Exception e) {
            return 0;
        }
    }

    static boolean has(Context c, Item it) {
        return get(c, it) > 0;
    }

    static void clear(Context c, Item it) {
        String k = key(it);
        if (k.isEmpty() || c == null) return;
        if (sp(c).contains(k)) sp(c).edit().remove(k).apply();
    }

    /** Лишити 400 найновіших записів. */
    static void prune(Context c) {
        try {
            final Map<String, ?> all = sp(c).getAll();
            if (all.size() <= KEEP) return;
            List<String> keys = new ArrayList<>(all.keySet());
            Collections.sort(keys, new Comparator<String>() {
                @Override
                public int compare(String a, String b) {
                    return Long.compare(stamp(String.valueOf(all.get(b))), stamp(String.valueOf(all.get(a))));
                }
            });
            SharedPreferences.Editor e = sp(c).edit();
            for (int i = KEEP; i < keys.size(); i++) e.remove(keys.get(i));
            e.apply();
        } catch (Exception ignored) { }
    }

    private static long stamp(String v) {
        try {
            String[] p = v.split("\\|");
            return Long.parseLong(p[2]);
        } catch (Exception e) {
            return 0;
        }
    }
}
