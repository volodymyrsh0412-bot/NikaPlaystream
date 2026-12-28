package ua.nika.playstream;

import android.content.Context;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

/** Що показувати у стрічці: приховані канали й слова, Shorts, трансляції, переглянуте; групи підписок; добірка під час. */
final class Feed {
    static final String H_CH = "hide_channels", H_WORDS = "hide_words", H_SHORTS = "hide_shorts", H_LIVE = "hide_live",
            H_SEEN = "hide_seen", DEARROW = "dearrow", GROUPS = "sub_groups", CH_SPEED = "channel_speed", AUTODL = "autodl_channels";

    private Feed() { }

    // ---------- Списки «канал → значення» ----------

    static LinkedHashMap<String, String> map(Context c, String pref) {
        LinkedHashMap<String, String> m = new LinkedHashMap<>();
        try {
            JSONArray a = new JSONArray(Cfg.p(c).getString(pref, "[]"));
            for (int k = 0; k < a.length(); k++) m.put(a.getJSONArray(k).getString(0), a.getJSONArray(k).getString(1));
        } catch (Exception ignored) { }
        return m;
    }

    static void saveMap(Context c, String pref, Map<String, String> m) {
        JSONArray a = new JSONArray();
        for (Map.Entry<String, String> e : m.entrySet()) a.put(new JSONArray().put(e.getKey()).put(e.getValue()));
        Cfg.put(c, pref, a.toString());
        rules = null;
    }

    /** Ключ каналу: UC… або адреса, або назва. */
    static String channelKey(Item i) {
        if (i == null) return "";
        if (i.kind == Item.CHANNEL) {
            if (!i.extra.isEmpty()) return i.extra;
            String id = Item.channelId(i.url);
            return id.isEmpty() ? i.url : id;
        }
        String id = Item.channelId(i.channelUrl);
        return !id.isEmpty() ? id : !i.channelUrl.isEmpty() ? i.channelUrl : i.channel;
    }

    // ---------- Приховування ----------

    private static final class Rules {
        final Set<String> keys = new HashSet<>(), names = new HashSet<>();
        final List<String> words = new ArrayList<>();
        boolean shorts, live, seen;
        boolean any() { return !keys.isEmpty() || !words.isEmpty() || shorts || live || seen; }
    }

    private static volatile Rules rules;

    static void reset() {
        rules = null;
    }

    private static Rules rules(Context c) {
        Rules r = rules;
        if (r != null) return r;
        r = new Rules();
        for (Map.Entry<String, String> e : map(c, H_CH).entrySet()) {
            r.keys.add(e.getKey());
            if (!e.getValue().isEmpty()) r.names.add(e.getValue().toLowerCase(Locale.ROOT));
        }
        for (String w : words(c)) r.words.add(w.toLowerCase(Locale.ROOT));
        r.shorts = Cfg.p(c).getBoolean(H_SHORTS, false);
        r.live = Cfg.p(c).getBoolean(H_LIVE, false);
        r.seen = Cfg.p(c).getBoolean(H_SEEN, false);
        rules = r;
        return r;
    }

    static List<String> words(Context c) {
        List<String> l = new ArrayList<>();
        for (String w : Cfg.p(c).getString(H_WORDS, "").split("\n")) if (!w.trim().isEmpty()) l.add(w.trim());
        return l;
    }

    static boolean isShort(Item i) {
        return i.url.contains("/shorts/") || (i.dur > 0 && i.dur <= 60 && Yt.isYoutube(i.url))
                || i.title.toLowerCase(Locale.ROOT).contains("#shorts");
    }

    private static boolean hidden(Context c, Rules r, String key, Item i, Set<String> seen) {
        if (i.kind != Item.VIDEO && i.kind != Item.CHANNEL) return false;
        String k = channelKey(i);
        if (!k.isEmpty() && r.keys.contains(k)) return true;
        String name = (i.kind == Item.CHANNEL ? i.title : i.channel).toLowerCase(Locale.ROOT);
        // Адреси каналу в рекомендаціях часто немає — тоді за назвою.
        if (!name.isEmpty() && Item.channelId(i.kind == Item.CHANNEL ? i.url : i.channelUrl).isEmpty() && r.names.contains(name)) return true;
        if (i.kind == Item.CHANNEL) return false;
        if (!r.words.isEmpty()) {
            String t = (i.title + " " + i.orig).toLowerCase(Locale.ROOT);
            for (String w : r.words) if (t.contains(w)) return true;
        }
        if (r.shorts && !"shorts".equals(key) && isShort(i)) return true;
        if (r.live && !"search".equals(key) && !"shorts".equals(key) && L.t("наживо зараз").equals(i.date)) return true;
        return r.seen && seen != null && seen.contains(Item.videoId(i.url));
    }

    /** Де діє приховування. На сторінці каналу, в бібліотеці, плейлистах і списках акаунта — ні. */
    private static boolean filtered(String key) {
        return "home".equals(key) || "search".equals(key) || "shorts".equals(key) || "feed".equals(key) || "next".equals(key);
    }

    private static Set<String> seen(Context c, Rules r, String key) {
        if (!r.seen || !("home".equals(key) || "next".equals(key))) return null;
        Set<String> s = new HashSet<>();
        for (Item h : Library.list(c, Library.HISTORY)) s.add(Item.videoId(h.url));
        return s;
    }

    static List<Item> clean(Context c, String key, List<Item> in) {
        if (in == null || !filtered(key)) return in;
        Rules r = rules(c);
        if (!r.any()) return in;
        Set<String> seen = seen(c, r, key);
        List<Item> out = new ArrayList<>();
        for (Item i : in) if (!hidden(c, r, key, i, seen)) out.add(i);
        return out;
    }

    /** Те саме, але в самому списку. */
    static void cleanIn(Context c, String key, List<Item> l) {
        List<Item> out = clean(c, key, l);
        if (out != l && out.size() != l.size()) {
            l.clear();
            l.addAll(out);
        }
    }

    // ---------- DeArrow: справжні назви ----------

    private static final Map<String, String> titles = java.util.Collections.synchronizedMap(new HashMap<>());

    static void trueTitles(Context c, List<Item> items) {
        if (items == null || !Cfg.p(c).getBoolean(DEARROW, false)) return;
        List<Item> todo = new ArrayList<>();
        for (Item i : items) {
            if (i.kind != Item.VIDEO || !Yt.isYoutube(i.url) || !i.orig.isEmpty()) continue;
            if (!titles.containsKey(Item.videoId(i.url)) && todo.size() < 60) todo.add(i);
        }
        if (!todo.isEmpty()) {
            ExecutorService ex = Executors.newFixedThreadPool(8);
            for (Item i : todo) {
                final String id = Item.videoId(i.url);
                ex.execute(() -> {
                    try {
                        titles.put(id, Web.trueTitle(id));
                    } catch (Exception ignored) { }
                });
            }
            ex.shutdown();
            try {
                // Довше шести секунд список не тримаємо: решта лишиться зі звичайними назвами.
                if (!ex.awaitTermination(6, TimeUnit.SECONDS)) ex.shutdownNow();
            } catch (InterruptedException e) {
                ex.shutdownNow();
            }
        }
        int n = 0;
        for (Item i : items) {
            if (i.kind != Item.VIDEO || !i.orig.isEmpty()) continue;
            String t = titles.get(Item.videoId(i.url));
            if (t != null && !t.isEmpty()) {
                i.title = t;
                n++;
            }
        }
        if (n > 0) Journal.add(c, "DeArrow: замінено назв " + n);
    }

    // ---------- Групи підписок ----------

    static final class Group {
        String id = "", name = "";
        final Set<String> channels = new HashSet<>();
    }

    static List<Group> groups(Context c) {
        List<Group> l = new ArrayList<>();
        try {
            JSONArray a = new JSONArray(Cfg.p(c).getString(GROUPS, "[]"));
            for (int k = 0; k < a.length(); k++) {
                JSONObject o = a.getJSONObject(k);
                Group g = new Group();
                g.id = o.getString("id");
                g.name = o.getString("n");
                JSONArray ch = o.getJSONArray("c");
                for (int j = 0; j < ch.length(); j++) g.channels.add(ch.getString(j));
                l.add(g);
            }
        } catch (Exception ignored) { }
        return l;
    }

    static void saveGroups(Context c, List<Group> l) {
        JSONArray a = new JSONArray();
        try {
            for (Group g : l) a.put(new JSONObject().put("id", g.id).put("n", g.name).put("c", new JSONArray(g.channels)));
        } catch (Exception ignored) { }
        Cfg.put(c, GROUPS, a.toString());
    }

    static Group newGroup(String name) {
        Group g = new Group();
        g.id = Long.toString(System.currentTimeMillis(), 36);
        g.name = name;
        return g;
    }

    // ---------- Добірка під час ----------

    /** Скласти з кандидатів список, що триває якнайближче до budget секунд і не довше за budget + 5%. */
    static List<Item> fit(List<Item> from, long budget, java.util.Random rnd) {
        List<Item> pool = new ArrayList<>();
        Set<String> ids = new HashSet<>();
        for (Item i : from) {
            if (i.kind == Item.VIDEO && i.dur >= 61 && i.dur <= budget * 1.05 && ids.add(Item.videoId(i.url))) pool.add(i);
        }
        List<Item> best = new ArrayList<>();
        long bs = 0;
        for (int t = 0; t < 300 && !pool.isEmpty(); t++) {
            java.util.Collections.shuffle(pool, rnd);
            List<Item> cur = new ArrayList<>();
            long sum = 0;
            for (Item i : pool) {
                if (sum + i.dur > budget * 1.05) continue;
                cur.add(i);
                sum += i.dur;
                if (sum >= budget * 0.95) break;
            }
            if (sum > bs) {
                bs = sum;
                best = cur;
            }
            if (bs >= budget * 0.95) break;
        }
        return best;
    }

    // ---------- Дрібне ----------

    /** Час початку з посилання: t=90, t=1m30s, start=90; мс. */
    static long timeOf(String url) {
        if (url == null) return 0;
        java.util.regex.Matcher m = java.util.regex.Pattern.compile("[?&#](?:t|start|time_continue)=([0-9hms]+)").matcher(url);
        if (!m.find()) return 0;
        String v = m.group(1);
        if (v.matches("\\d+s?")) {
            try {
                return Long.parseLong(v.replace("s", "")) * 1000;
            } catch (NumberFormatException e) {
                return 0;
            }
        }
        java.util.regex.Matcher p = java.util.regex.Pattern.compile("(\\d+)([hms])").matcher(v);
        long s = 0;
        while (p.find()) {
            long n = p.group(1).length() > 7 ? 0 : Long.parseLong(p.group(1));
            s += "h".equals(p.group(2)) ? n * 3600 : "m".equals(p.group(2)) ? n * 60 : n;
        }
        return s * 1000;
    }

    private static final java.util.regex.Pattern CLOCK = java.util.regex.Pattern.compile("(?<![\\d:])(?:(\\d{1,2}):)?(\\d{1,3}):([0-5]\\d)(?![\\d:])");

    /** Перший час у тексті («1:02:03», «2:15»), мс; -1 — немає. */
    static long clockIn(String s) {
        java.util.regex.Matcher m = CLOCK.matcher(s == null ? "" : s);
        if (!m.find()) return -1;
        long h = m.group(1) == null ? 0 : Long.parseLong(m.group(1));
        return (h * 3600 + Long.parseLong(m.group(2)) * 60 + Long.parseLong(m.group(3))) * 1000;
    }

    /** Розділи з опису ролика: рядки, що починаються з часу. */
    static List<Cues.Cue> chaptersFrom(String description, long durMs) {
        List<Cues.Cue> out = new ArrayList<>();
        String d = description == null ? "" : description.replaceAll("<br\\s*/?>", "\n");
        for (String line : d.split("\n")) {
            String t = Cues.plain(line);
            java.util.regex.Matcher m = CLOCK.matcher(t);
            if (!m.find() || m.start() > 4) continue;
            long at = clockIn(t);
            String name = t.substring(m.end()).replaceAll("^[\\s\\-–—:.)\\]]+", "").trim();
            if (name.isEmpty() || (durMs > 0 && at >= durMs)) continue;
            if (!out.isEmpty() && out.get(out.size() - 1).a >= at) continue;
            out.add(new Cues.Cue(at, at, name));
        }
        if (out.size() < 2) out.clear();
        ends(out, durMs);
        return out;
    }

    static void ends(List<Cues.Cue> l, long durMs) {
        for (int k = 0; k < l.size(); k++) l.get(k).b = k + 1 < l.size() ? l.get(k + 1).a : Math.max(durMs, l.get(k).a);
    }

    /** Чи містить рядок усі слова запиту. */
    static boolean matches(Item i, String q) {
        String t = (i.title + " " + i.orig + " " + i.channel).toLowerCase(Locale.ROOT);
        for (String w : q.toLowerCase(Locale.ROOT).trim().split("\\s+")) if (!t.contains(w)) return false;
        return true;
    }
}
