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
            case CHANNEL: return L.t("Канал: ") + title;
            case FOLDER:
            case ACTION:
            case MORE: return title;
            default:
                StringBuilder b = new StringBuilder(title);
                if (!channel.isEmpty()) b.append(", ").append(channel);
                String t = time(dur);
                if (!t.isEmpty()) b.append(", ").append(t);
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
