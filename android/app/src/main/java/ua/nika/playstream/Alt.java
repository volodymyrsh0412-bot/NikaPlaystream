package ua.nika.playstream;

import android.content.Context;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;

/**
 * Версія 16: запасні джерела, коли YouTube не віддає ролик (помилка 403 тощо).
 * Пробуємо відкриті дзеркала Piped та Invidious: вони самі беруть ролик з YouTube і віддають через свій сервер.
 */
final class Alt {
    private static final String[] PIPED = {
            "https://pipedapi.kavin.rocks", "https://pipedapi.adminforge.de", "https://api.piped.private.coffee",
            "https://pipedapi.leptons.xyz", "https://pipedapi.nosebs.ru"};
    private static final String[] INVIDIOUS = {
            "https://inv.nadeko.net", "https://invidious.nerdvpn.de", "https://yewtu.be", "https://invidious.f5.si"};

    /** Що знайшли: адреса потоку і звідки. */
    static final class Found {
        String url = "";
        String via = "";
    }

    private Alt() { }

    private static String get(String url) throws Exception {
        java.net.HttpURLConnection h = (java.net.HttpURLConnection) new java.net.URL(url).openConnection();
        try {
            h.setConnectTimeout(8000);
            h.setReadTimeout(12000);
            h.setRequestProperty("User-Agent", NpDownloader.USER_AGENT);
            if (h.getResponseCode() != 200) throw new java.io.IOException("HTTP " + h.getResponseCode());
            try (java.io.InputStream in = h.getInputStream()) {
                return NpDownloader.read(in);
            }
        } finally {
            h.disconnect();
        }
    }

    /** Список робочих Invidious з api.invidious.io (з кешем на добу), плюс вбудовані. */
    private static List<String> invidious(Context c) {
        List<String> out = new ArrayList<>();
        String cached = Cfg.p(c).getString("alt_inv", "");
        long t = Cfg.p(c).getLong("alt_inv_t", 0);
        if (cached.isEmpty() || System.currentTimeMillis() - t > 24L * 3600 * 1000) {
            try {
                JSONArray a = new JSONArray(get("https://api.invidious.io/instances.json?sort_by=health"));
                StringBuilder b = new StringBuilder();
                for (int k = 0; k < a.length() && k < 12; k++) {
                    JSONArray e = a.getJSONArray(k);
                    JSONObject o = e.getJSONObject(1);
                    if (!o.optBoolean("api", false) || !"https".equals(o.optString("type"))) continue;
                    String uri = o.optString("uri", "");
                    if (!uri.isEmpty()) b.append(uri).append('\n');
                }
                cached = b.toString();
                Cfg.p(c).edit().putString("alt_inv", cached).putLong("alt_inv_t", System.currentTimeMillis()).apply();
            } catch (Exception e) {
                Journal.add(c, "запасні джерела: список Invidious " + e);
            }
        }
        for (String s : cached.split("\n")) if (!s.trim().isEmpty() && !out.contains(s.trim())) out.add(s.trim());
        for (String s : INVIDIOUS) if (!out.contains(s)) out.add(s);
        return out;
    }

    /** Знайти потік: audioOnly — тільки звук, інакше відео зі звуком (до maxH). */
    static Found find(Context c, String videoId, boolean audioOnly, int maxH) throws Exception {
        long deadline = System.currentTimeMillis() + 45000;
        for (String api : PIPED) {
            if (System.currentTimeMillis() > deadline) break;
            try {
                Found f = piped(api, videoId, audioOnly, maxH);
                if (f != null) return f;
            } catch (Exception e) {
                Journal.add(c, "запасні джерела: " + api + " " + e);
            }
        }
        for (String inst : invidious(c)) {
            if (System.currentTimeMillis() > deadline) break;
            try {
                Found f = invidious(inst, videoId, audioOnly, maxH);
                if (f != null) return f;
            } catch (Exception e) {
                Journal.add(c, "запасні джерела: " + inst + " " + e);
            }
        }
        throw new java.io.IOException(L.t("Запасні джерела теж не відповіли"));
    }

    private static Found piped(String api, String id, boolean audioOnly, int maxH) throws Exception {
        JSONObject o = new JSONObject(get(api + "/streams/" + id));
        Found f = new Found();
        f.via = api.replace("https://", "");
        if (audioOnly) {
            JSONArray a = o.optJSONArray("audioStreams");
            int best = -1;
            for (int k = 0; a != null && k < a.length(); k++) {
                JSONObject s = a.getJSONObject(k);
                int br = s.optInt("bitrate", 0);
                if (s.optString("url").isEmpty() || br <= best) continue;
                if (s.optString("mimeType").contains("mp4") || f.url.isEmpty()) {
                    best = br;
                    f.url = s.optString("url");
                }
            }
        } else {
            JSONArray v = o.optJSONArray("videoStreams");
            int bestH = -1;
            for (int k = 0; v != null && k < v.length(); k++) {
                JSONObject s = v.getJSONObject(k);
                if (s.optBoolean("videoOnly", true) || s.optString("url").isEmpty()) continue;
                int h = s.optInt("height", 0);
                if (h <= maxH && h > bestH) {
                    bestH = h;
                    f.url = s.optString("url");
                }
            }
        }
        return f.url.isEmpty() ? null : f;
    }

    private static Found invidious(String inst, String id, boolean audioOnly, int maxH) throws Exception {
        JSONObject o = new JSONObject(get(inst + "/api/v1/videos/" + id + "?local=true"));
        Found f = new Found();
        f.via = inst.replace("https://", "");
        if (audioOnly) {
            JSONArray a = o.optJSONArray("adaptiveFormats");
            long best = -1;
            for (int k = 0; a != null && k < a.length(); k++) {
                JSONObject s = a.getJSONObject(k);
                if (!s.optString("type").startsWith("audio/mp4")) continue;
                long br = s.optLong("bitrate", 0);
                if (br > best) {
                    best = br;
                    f.url = s.optString("url");
                }
            }
        }
        if (f.url.isEmpty()) {
            JSONArray v = o.optJSONArray("formatStreams");
            int bestH = -1;
            for (int k = 0; v != null && k < v.length(); k++) {
                JSONObject s = v.getJSONObject(k);
                int h = 0;
                try {
                    h = Integer.parseInt(s.optString("resolution", "0p").replaceAll("[^0-9]", ""));
                } catch (NumberFormatException ignored) { }
                if ((h <= maxH || bestH < 0) && h > bestH) {
                    bestH = h;
                    f.url = s.optString("url");
                }
            }
        }
        if (f.url.startsWith("/")) f.url = inst + f.url;
        return f.url.isEmpty() ? null : f;
    }
}
