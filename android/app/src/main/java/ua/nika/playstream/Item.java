package ua.nika.playstream;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;

/** Один рядок у списку: ролик, канал, тека, «Показати ще» або завантажений файл. */
final class Item {
    static final int VIDEO = 0, CHANNEL = 1, FOLDER = 2, MORE = 3, FILE = 4, ACTION = 5;

    int kind = VIDEO;
    String url = "";
    String title = "";
    String channel = "";
    String channelUrl = "";
    /** Тривалість у секундах; 0 або менше — невідома. */
    long dur = -1;
    /** Для теки — ключ; для файлу — адреса content://; для дії — її код. */
    String extra = "";
    /** Час (мс) — для нових відео з підписок. */
    long time = 0;
    /** Оригінальна назва, якщо title — переклад. */
    String orig = "";
    /** Перегляди (-1 — невідомо), коли опубліковано (текстом від YouTube) і час публікації (мс, зі стрічки RSS). */
    long views = -1;
    String date = "";
    long pub = 0;
    /** Версія 13: канал прийшов з акаунта YouTube (оновлення підписок може його прибрати). */
    boolean acct = false;

    /** Версія 13: у списку підписок — підписані тільки в Плейстрімі (не зберігається). */
    boolean localMark = false;
    /** Версія 14: у списку підписок — скільки нових непереглянутих відео з цього каналу (не зберігається). */
    int fresh = 0;

    /** Що показувати в рядку (налаштування «Підписи до роликів»). */
    static volatile boolean showCh = true, showDur = true, showDate = true, showViews = true;
    /** Версія 45 / 21: відкрито канал — назву каналу в кожному ролику не повторюємо. */
    static volatile boolean inChannel = false;

    static void loadFlags(android.content.Context c) {
        android.content.SharedPreferences p = Cfg.p(c);
        showCh = p.getBoolean("show_ch", true);
        showDur = p.getBoolean("show_dur", true);
        showDate = p.getBoolean("show_date", true);
        showViews = p.getBoolean("show_views", true);
    }

    /** Версія 25: відео з підписок, яких ще не дивились; у списку перед назвою стоїть «Нове». */
    static volatile java.util.Set<String> unseen = java.util.Collections.emptySet();

    String dateText() {
        if (date != null && !date.isEmpty()) return L.translateAgo(date);
        return pub > 0 ? L.ago(pub) : "";
    }

    Item() { }

    static Item video(String url, String title, String channel, String channelUrl, long dur) {
        Item i = new Item();
        i.url = url == null ? "" : url;
        i.title = title == null ? "" : title;
        i.channel = channel == null ? "" : channel;
        i.channelUrl = channelUrl == null ? "" : channelUrl;
        i.dur = dur;
        return i;
    }

    static Item folder(String title, String key) {
        Item i = new Item();
        i.kind = FOLDER;
        i.title = title;
        i.extra = key;
        return i;
    }

    static Item action(String title, String code) {
        Item i = new Item();
        i.kind = ACTION;
        i.title = title;
        i.extra = code;
        return i;
    }

    static String time(long sec) {
        if (sec <= 0) return "";
        long h = sec / 3600, m = sec % 3600 / 60, s = sec % 60;
        return h > 0 ? String.format(java.util.Locale.US, "%d:%02d:%02d", h, m, s)
                : String.format(java.util.Locale.US, "%d:%02d", m, s);
    }

    /** Для озвучення: «1 година 5 хвилин 3 секунди». */
    static String spoken(long sec) {
        if (sec < 0) sec = 0;
        long h = sec / 3600, m = sec % 3600 / 60, s = sec % 60;
        StringBuilder b = new StringBuilder();
        if (h > 0) b.append(h).append(' ').append(L.t("год")).append(' ');
        if (m > 0 || h > 0) b.append(m).append(' ').append(L.t("хв")).append(' ');
        b.append(s).append(' ').append(L.t("с"));
        return b.toString();
    }

    /** Текст рядка: назва, канал, тривалість. */
    String line() {
        switch (kind) {
            case CHANNEL: return L.t("Канал: ") + title + (fresh > 0 ? L.t(", нових ") + fresh : "")
                    + (localMark ? L.t(", тільки в Плейстрімі") : "");
            case FOLDER:
            case ACTION:
            case MORE: return title;
            default:
                StringBuilder b = new StringBuilder(title);
                if (!unseen.isEmpty() && unseen.contains(videoId(url))) b.insert(0, L.t("Нове") + ". ");
                if (showCh && !inChannel && !channel.isEmpty()) b.append(". ").append(L.t("Канал: ")).append(channel);
                String t = time(dur);
                if (showDur && !t.isEmpty()) b.append(". ").append(t);
                String d = dateText();
                if (showDate && !d.isEmpty()) b.append(". ").append(d);
                if (showViews && views >= 0) b.append(". ").append(L.views(views));
                return b.toString();
        }
    }

    JSONObject json() {
        JSONObject o = new JSONObject();
        try {
            o.put("k", kind);
            o.put("u", url);
            o.put("t", title);
            o.put("c", channel);
            o.put("cu", channelUrl);
            o.put("d", dur);
            o.put("x", extra);
            o.put("tm", time);
            if (!orig.isEmpty()) o.put("o", orig);
            if (views >= 0) o.put("v", views);
            if (date != null && !date.isEmpty()) o.put("dt", date);
            if (pub > 0) o.put("pb", pub);
            if (acct) o.put("a", 1);
        } catch (Exception ignored) { }
        return o;
    }

    static Item of(JSONObject o) {
        Item i = new Item();
        i.kind = o.optInt("k", VIDEO);
        i.url = o.optString("u", "");
        i.title = o.optString("t", "");
        i.channel = o.optString("c", "");
        i.channelUrl = o.optString("cu", "");
        i.dur = o.optLong("d", -1);
        i.extra = o.optString("x", "");
        i.time = o.optLong("tm", 0);
        i.orig = o.optString("o", "");
        i.views = o.optLong("v", -1);
        i.date = o.optString("dt", "");
        i.pub = o.optLong("pb", 0);
        i.acct = o.optInt("a", 0) == 1;
        return i;
    }

    static JSONArray toArray(List<Item> list) {
        JSONArray a = new JSONArray();
        for (Item i : list) a.put(i.json());
        return a;
    }

    static List<Item> fromArray(JSONArray a) {
        List<Item> l = new ArrayList<>();
        if (a == null) return l;
        for (int k = 0; k < a.length(); k++) {
            JSONObject o = a.optJSONObject(k);
            if (o != null) l.add(of(o));
        }
        return l;
    }

    /** Ідентифікатор ролика YouTube з адреси (для порівняння). */
    static String videoId(String url) {
        if (url == null) return "";
        java.util.regex.Matcher m = java.util.regex.Pattern
                .compile("(?:v=|youtu\\.be/|shorts/|embed/|live/)([A-Za-z0-9_-]{11})").matcher(url);
        return m.find() ? m.group(1) : url;
    }

    /** Ідентифікатор каналу UC… з адреси, якщо він там є. */
    static String channelId(String url) {
        if (url == null) return "";
        java.util.regex.Matcher m = java.util.regex.Pattern.compile("channel/(UC[A-Za-z0-9_-]{22})").matcher(url);
        return m.find() ? m.group(1) : "";
    }
}
