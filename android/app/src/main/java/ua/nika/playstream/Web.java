package ua.nika.playstream;

import android.content.Context;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.InetSocketAddress;
import java.net.Proxy;
import java.net.ProxySelector;
import java.net.SocketAddress;
import java.net.URI;
import java.net.URL;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * Мережа для додаткових відкритих сервісів: SponsorBlock і DeArrow (дані CC BY-NC-SA 4.0, sponsor.ajay.app),
 * Return YouTube Dislike (returnyoutubedislike.com), LRCLIB (lrclib.net). Плюс проксі й перевірка доступу.
 */
final class Web {
    static final String P_TYPE = "proxy_type", P_ADDR = "proxy_addr";
    private static final String UA = "NikaPlaystream (https://github.com/volodymyrsh0412-bot)";

    private Web() { }

    static String get(String url, int timeoutMs) throws IOException {
        HttpURLConnection h = (HttpURLConnection) new URL(url).openConnection();
        try {
            h.setConnectTimeout(timeoutMs);
            h.setReadTimeout(timeoutMs);
            h.setRequestProperty("User-Agent", UA);
            int code = h.getResponseCode();
            if (code == 404) return "";
            if (code != 200) throw new IOException("HTTP " + code);
            try (InputStream in = h.getInputStream()) {
                return NpDownloader.read(in);
            }
        } finally {
            h.disconnect();
        }
    }

    static String enc(String s) {
        try {
            return URLEncoder.encode(s, "UTF-8");
        } catch (Exception e) {
            return "";
        }
    }

    /** Перші чотири знаки SHA-256: сервіс не дізнається, який саме ролик дивиться людина. */
    static String prefix(String id) throws Exception {
        byte[] d = MessageDigest.getInstance("SHA-256").digest(id.getBytes(StandardCharsets.UTF_8));
        return String.format(java.util.Locale.US, "%02x%02x", d[0] & 255, d[1] & 255);
    }

    // ---------- SponsorBlock ----------

    /** Шматок ролика: від a до b, мс; kind — вид за SponsorBlock. */
    static final class Seg {
        long a, b;
        String kind = "";
        boolean off = false;
    }

    static final String[] KINDS = {"sponsor", "selfpromo", "interaction", "intro", "outro", "preview", "filler", "music_offtopic"};
    static final String[] KIND_NAMES = {"Реклама спонсора", "Самореклама", "Прохання підписатися", "Заставка", "Кінцівка й титри",
            "Короткий зміст наперед", "Відступи від теми", "Не музика в кліпі"};

    static String kindName(String k) {
        for (int i = 0; i < KINDS.length; i++) if (KINDS[i].equals(k)) return L.t(KIND_NAMES[i]);
        return k;
    }

    /** Шматки для пропуску і «найцікавіший момент» (kind = poi_highlight). Порожньо — нічого не позначено. */
    static List<Seg> segments(String id, List<String> kinds, long durMs) throws Exception {
        JSONArray cats = new JSONArray(kinds);
        cats.put("poi_highlight");
        String s = get("https://sponsor.ajay.app/api/skipSegments/" + prefix(id) + "?categories=" + enc(cats.toString())
                + "&actionTypes=" + enc("[\"skip\",\"poi\"]"), 12000);
        return parseSegments(s, id, durMs);
    }

    static List<Seg> parseSegments(String s, String id, long durMs) throws Exception {
        List<Seg> out = new ArrayList<>();
        if (s == null || !s.trim().startsWith("[")) return out;
        JSONArray all = new JSONArray(s);
        for (int i = 0; i < all.length(); i++) {
            JSONObject v = all.getJSONObject(i);
            if (!id.equals(v.optString("videoID"))) continue;
            JSONArray l = v.optJSONArray("segments");
            for (int k = 0; l != null && k < l.length(); k++) {
                JSONObject o = l.getJSONObject(k);
                JSONArray t = o.optJSONArray("segment");
                if (t == null || t.length() < 2) continue;
                double vd = o.optDouble("videoDuration", 0);
                // Позначено для іншої версії ролика (автор його перезалив) — не чіпаємо.
                if (vd > 0 && durMs > 0 && Math.abs(vd * 1000 - durMs) > 5000) continue;
                Seg g = new Seg();
                g.a = Math.max(0, (long) (t.getDouble(0) * 1000));
                g.b = (long) (t.getDouble(1) * 1000);
                g.kind = o.optString("category", "sponsor");
                if (!"poi_highlight".equals(g.kind) && g.b - g.a < 1000) continue;
                out.add(g);
            }
        }
        Collections.sort(out, (x, y) -> Long.compare(x.a, y.a));
        // Шматки, що перекриваються, — один довгий.
        List<Seg> m = new ArrayList<>();
        Seg last = null;
        for (Seg g : out) {
            if ("poi_highlight".equals(g.kind)) {
                m.add(g);
                continue;
            }
            if (last != null && g.a <= last.b + 300) {
                last.b = Math.max(last.b, g.b);
                continue;
            }
            m.add(g);
            last = g;
        }
        return m;
    }

    // ---------- DeArrow ----------

    static String parseTitle(String s, String id) throws Exception {
        if (s == null || !s.trim().startsWith("{")) return "";
        JSONObject v = new JSONObject(s).optJSONObject(id);
        JSONArray l = v == null ? null : v.optJSONArray("titles");
        if (l == null || l.length() == 0) return "";
        JSONObject t = l.getJSONObject(0);
        if (t.optBoolean("original", false) || !(t.optBoolean("locked", false) || t.optInt("votes", -1) >= 0)) return "";
        return t.optString("title", "").replaceAll("(^|\\s)>(?=\\S)", "$1").trim();
    }

    static String trueTitle(String id) throws Exception {
        return parseTitle(get("https://sponsor.ajay.app/api/branding/" + prefix(id), 5000), id);
    }

    // ---------- Дизлайки ----------

    /** Приблизна кількість дизлайків; -1 — невідомо. */
    static long dislikes(String id) {
        try {
            String s = get("https://returnyoutubedislikeapi.com/votes?videoId=" + enc(id), 8000);
            return s.isEmpty() ? -1 : new JSONObject(s).optLong("dislikes", -1);
        } catch (Exception e) {
            return -1;
        }
    }

    // ---------- Проксі ----------

    private static boolean selectorSet = false;

    /** Проксі діє на всю мережу програми, крім сторінки входу Google і завантаження мов перекладача. */
    static synchronized void applyProxy(Context c) {
        final int type = Cfg.p(c).getInt(P_TYPE, 0);
        final String addr = Cfg.p(c).getString(P_ADDR, "");
        if (type == 0 || parseAddr(addr) == null) {
            if (selectorSet) {
                ProxySelector.setDefault(system);
                selectorSet = false;
            }
            return;
        }
        if (!selectorSet) system = ProxySelector.getDefault();
        final Object[] hp = parseAddr(addr);
        final Proxy px = new Proxy(type == 2 ? Proxy.Type.SOCKS : Proxy.Type.HTTP,
                InetSocketAddress.createUnresolved((String) hp[0], (Integer) hp[1]));
        final Proxy pr = type == 2 ? null : px;
        ProxySelector.setDefault(new ProxySelector() {
            @Override
            public List<Proxy> select(URI uri) {
                String h = uri == null ? null : uri.getHost();
                if (h == null || h.equals("localhost") || h.startsWith("127.")) return Collections.singletonList(Proxy.NO_PROXY);
                return Collections.singletonList(pr != null ? pr
                        : new Proxy(Proxy.Type.SOCKS, new InetSocketAddress((String) hp[0], (Integer) hp[1])));
            }

            @Override
            public void connectFailed(URI uri, SocketAddress sa, IOException e) { }
        });
        selectorSet = true;
    }

    private static ProxySelector system;

    /** «адреса:порт» → {String, Integer} або null. */
    static Object[] parseAddr(String s) {
        if (s == null) return null;
        String t = s.trim().replaceFirst("^[a-zA-Z0-9]+://", "").replaceAll("/+$", "");
        int k = t.lastIndexOf(':');
        if (k <= 0 || t.contains("@") || t.contains(" ")) return null;
        try {
            int port = Integer.parseInt(t.substring(k + 1));
            return port > 0 && port < 65536 ? new Object[]{t.substring(0, k), port} : null;
        } catch (NumberFormatException e) {
            return null;
        }
    }

    // ---------- Перевірка доступу ----------

    static String check(Context c) {
        String[][] t = {{"YouTube", "https://www.youtube.com/generate_204"},
                {L.t("Відео YouTube"), "https://redirector.googlevideo.com/generate_204"},
                {"SoundCloud", "https://soundcloud.com/robots.txt"},
                {L.t("Пропуск реклами (SponsorBlock)"), "https://sponsor.ajay.app/api/skipSegments/0000"},
                {L.t("Тексти пісень (LRCLIB)"), "https://lrclib.net/api/search?q=test"},
                {L.t("Оновлення програми"), "https://api.github.com/"}};
        StringBuilder b = new StringBuilder();
        int ok = 0;
        for (String[] x : t) {
            String r;
            long at = android.os.SystemClock.elapsedRealtime();
            HttpURLConnection h = null;
            try {
                h = (HttpURLConnection) new URL(x[1]).openConnection();
                h.setConnectTimeout(8000);
                h.setReadTimeout(8000);
                h.setRequestProperty("User-Agent", UA);
                int code = h.getResponseCode();
                boolean good = code < 400 || code == 404;
                if (good) ok++;
                r = good ? L.t("працює") + ", " + (android.os.SystemClock.elapsedRealtime() - at) + " " + L.t("мс")
                        : L.t("відмовляє, код ") + code;
            } catch (java.net.UnknownHostException e) {
                r = L.t("адресу не знайдено: сайт заблоковано або немає інтернету");
            } catch (Exception e) {
                r = L.t("не відповідає: можливо, заблоковано");
            } finally {
                if (h != null) h.disconnect();
            }
            b.append(x[0]).append(": ").append(r).append(".\n");
        }
        if (ok == 0) b.append("\n").append(L.t("Нічого не відповіло: немає інтернету або проксі не працює."));
        Journal.add(c, "перевірка доступу: працює " + ok + " з " + t.length);
        return b.toString().trim();
    }
}
