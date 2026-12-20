package ua.nika.playstream;

import android.content.Context;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

/**
 * Переклад назв роликів мовою програми (перекладач Google через інтернет, без ключа).
 * Увесь список — одним запитом; переклади зберігаються на телефоні. Якщо не вдалося — лишається оригінал.
 */
final class Translate {
    static final String PREF = "translate";
    private static final int MAX_CHARS = 2500;
    private static final int MAX_CACHE = 6000;

    private static JSONObject cache;
    private static boolean dirty = false;

    private Translate() { }

    static boolean on(Context c) {
        return Cfg.p(c).getBoolean(PREF, true);
    }

    private static File file(Context c) {
        return new File(c.getApplicationContext().getFilesDir(), "translate-cache.json");
    }

    private static synchronized JSONObject cache(Context c) {
        if (cache == null) {
            File f = file(c);
            try (InputStream in = new FileInputStream(f)) {
                cache = new JSONObject(NpDownloader.read(in));
            } catch (Exception e) {
                cache = new JSONObject();
            }
        }
        return cache;
    }

    private static synchronized void save(Context c) {
        if (!dirty || cache == null) return;
        if (cache.length() > MAX_CACHE) cache = new JSONObject();
        try (OutputStream o = new FileOutputStream(file(c))) {
            o.write(cache.toString().getBytes(StandardCharsets.UTF_8));
            dirty = false;
        } catch (Exception ignored) { }
    }

    /** Перекласти назви (викликати не з головного потоку). Повертає той самий список. */
    static List<Item> apply(Context c, List<Item> items) {
        if (items == null || items.isEmpty() || !on(c)) return items;
        String tl = L.titleLang();
        JSONObject cc = cache(c);
        List<Item> todo = new ArrayList<>();
        for (Item it : items) {
            if (it.kind != Item.VIDEO || !it.orig.isEmpty() || it.title.isEmpty()) continue;
            String key = "v2|" + tl + "|" + it.title;
            String have;
            synchronized (Translate.class) {
                have = cc.optString(key, null);
            }
            if (have != null) set(it, have);
            else todo.add(it);
        }
        if (todo.isEmpty()) return items;
        // Версія 50 / 26: перекладач визначає мову один раз на весь шматок тексту. Тому назви, вже українські, не
        // надсилаємо, а решту ділимо: латиниця окремо, кирилиця окремо, шматками по 12. Що повернулось без змін —
        // ще раз окремо, по одній (до 20 за раз).
        List<Item> lat = new ArrayList<>(), cyr = new ArrayList<>();
        int ukr = 0;
        for (Item it : todo) {
            if ("uk".equals(tl) && UK.matcher(it.title).find()) {
                ukr++;
                remember(cc, tl, it.title, it.title);
                continue;
            }
            if (latin(it.title)) lat.add(it);
            else cyr.add(it);
        }
        int retried = 0;
        for (List<Item> grp : java.util.Arrays.asList(lat, cyr)) {
            for (int from = 0; from < grp.size(); from += 12) {
                List<Item> part = grp.subList(from, Math.min(grp.size(), from + 12));
                List<String> src = new ArrayList<>();
                for (Item it : part) src.add(it.title.replace('\n', ' ').replace('\r', ' '));
                List<String> res = null;
                try {
                    res = batch(src, tl);
                } catch (Exception e) {
                    Journal.add(c, "переклад назв: " + e);
                }
                for (int k = 0; k < part.size(); k++) {
                    String tr = res == null ? null : res.get(k);
                    if ((tr == null || tr.trim().equalsIgnoreCase(src.get(k).trim())) && retried < 20) {
                        tr = one(src.get(k), tl);
                        retried++;
                    }
                    if (tr == null) continue;
                    Item it = part.get(k);
                    remember(cc, tl, it.title, tr);
                    set(it, tr);
                }
            }
        }
        int done = 0;
        for (Item it : todo) if (!it.orig.isEmpty()) done++;
        Journal.add(c, "переклад назв: мова " + tl + ", латиницею " + lat.size() + ", кирилицею " + cyr.size()
                + ", вже українською " + ukr + ", перекладено " + done + (retried > 0 ? ", окремо " + retried : ""));
        save(c);
        return items;
    }

    private static final java.util.regex.Pattern UK = java.util.regex.Pattern.compile("[іїєґІЇЄҐ]");

    /** Більше латинських літер, ніж кириличних. */
    private static boolean latin(String t) {
        int la = 0, cy = 0;
        for (int i = 0; i < t.length(); i++) {
            char ch = t.charAt(i);
            if ((ch >= 'a' && ch <= 'z') || (ch >= 'A' && ch <= 'Z')) la++;
            else if (Character.UnicodeBlock.of(ch) == Character.UnicodeBlock.CYRILLIC) cy++;
        }
        return la > cy;
    }

    private static void remember(JSONObject cc, String tl, String title, String tr) {
        synchronized (Translate.class) {
            try {
                cc.put("v2|" + tl + "|" + title, tr);
                dirty = true;
            } catch (Exception ignored) { }
        }
    }

    private static void set(Item it, String tr) {
        if (tr == null) return;
        tr = tr.trim();
        if (tr.isEmpty() || tr.equalsIgnoreCase(it.title.trim())) return;
        it.orig = it.title;
        it.title = keepEmoji(it.orig, tr);
    }

    /** Версія 45 / 21: смайлики з оригіналу, які перекладач загубив, дописуємо в кінець. */
    static String keepEmoji(String orig, String tr) {
        StringBuilder miss = new StringBuilder();
        int i = 0;
        while (i < orig.length()) {
            int cp = orig.codePointAt(i);
            i += Character.charCount(cp);
            if (!isEmoji(cp)) continue;
            String e = new String(Character.toChars(cp));
            if (tr.indexOf(e) < 0 && miss.indexOf(e) < 0) miss.append(e);
        }
        return miss.length() == 0 ? tr : tr + " " + miss;
    }

    private static boolean isEmoji(int cp) {
        return (cp >= 0x1F000 && cp <= 0x1FAFF) || (cp >= 0x2600 && cp <= 0x27BF)
                || cp == 0x2B50 || cp == 0x2B55 || cp == 0x2764 || cp == 0x2705;
    }

    /** Кілька рядків одним запитом; null — якщо кількість рядків не збіглася. */
    private static List<String> batch(List<String> lines, String tl) throws Exception {
        StringBuilder b = new StringBuilder();
        for (String s : lines) {
            if (b.length() > 0) b.append('\n');
            b.append(s);
        }
        String out = request(b.toString(), tl);
        String[] parts = out.split("\n", -1);
        if (parts.length != lines.size()) return null;
        List<String> r = new ArrayList<>();
        for (String p : parts) r.add(p);
        return r;
    }

    private static String one(String s, String tl) {
        try {
            return request(s, tl).replace('\n', ' ');
        } catch (Exception e) {
            return s;
        }
    }

    private static String request(String text, String tl) throws Exception {
        byte[] body = ("q=" + URLEncoder.encode(text, "UTF-8")).getBytes(StandardCharsets.UTF_8);
        HttpURLConnection c = (HttpURLConnection) new URL(
                "https://translate.googleapis.com/translate_a/single?client=gtx&sl=auto&tl=" + tl + "&dt=t").openConnection();
        String resp;
        try {
            c.setRequestMethod("POST");
            c.setConnectTimeout(10000);
            c.setReadTimeout(15000);
            c.setDoOutput(true);
            c.setRequestProperty("User-Agent", NpDownloader.USER_AGENT);
            c.setRequestProperty("Content-Type", "application/x-www-form-urlencoded;charset=UTF-8");
            try (OutputStream o = c.getOutputStream()) {
                o.write(body);
            }
            int code = c.getResponseCode();
            if (code != 200) throw new IllegalStateException("translate HTTP " + code);
            try (InputStream in = c.getInputStream()) {
                resp = NpDownloader.read(in);
            }
        } finally {
            c.disconnect();
        }
        JSONArray root = new JSONArray(resp);
        JSONArray segs = root.getJSONArray(0);
        StringBuilder b = new StringBuilder();
        for (int k = 0; k < segs.length(); k++) {
            JSONArray seg = segs.optJSONArray(k);
            if (seg != null && !seg.isNull(0)) b.append(seg.optString(0, ""));
        }
        return b.toString();
    }

    /** Мову змінено — старі переклади іншою мовою не заважають (ключ містить мову). */
    static void clear(Context c) {
        synchronized (Translate.class) {
            cache = new JSONObject();
            dirty = true;
        }
        save(c);
    }
}
