package ua.nika.playstream;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * TikTok: бібліотека NewPipe його не вміє, тому — своє. Спочатку сторінка ролика (як браузер),
 * якщо не вийшло — запасний сервіс tikwm.com. Коли TikTok щось змінить, виправляти тут.
 */
final class Tik {
    static final String UA = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36";

    static final class Info {
        String title = "";
        String author = "";
        String authorUrl = "";
        String video = "";
        String audio = "";
        long dur = -1;
        String page = "";
        String ua = UA;
        final Map<String, String> cookies = new LinkedHashMap<>();
        String via = "";

        Map<String, String> headers() {
            Map<String, String> h = new HashMap<>();
            h.put("Referer", "https://www.tiktok.com/");
            if (!cookies.isEmpty()) {
                StringBuilder b = new StringBuilder();
                for (Map.Entry<String, String> e : cookies.entrySet()) {
                    if (b.length() > 0) b.append("; ");
                    b.append(e.getKey()).append('=').append(e.getValue());
                }
                h.put("Cookie", b.toString());
            }
            return h;
        }
    }

    private Tik() { }

    static boolean is(String url) {
        return url != null && url.toLowerCase(java.util.Locale.ROOT).contains("tiktok.com");
    }

    static Info get(String url) throws Exception {
        Exception first;
        try {
            Info i = fromPage(url);
            i.via = "сторінка";
            return i;
        } catch (Exception e) {
            first = e;
        }
        try {
            Info i = fromTikwm(url);
            i.via = "tikwm (сторінка: " + first.getMessage() + ")";
            return i;
        } catch (Exception e) {
            throw new IllegalStateException(L.t("Не вдалося відкрити TikTok. ") + first.getMessage() + " / " + e.getMessage());
        }
    }

    private static void keepCookies(HttpURLConnection c, Info i) {
        List<String> set = c.getHeaderFields().get("Set-Cookie");
        if (set == null) set = c.getHeaderFields().get("set-cookie");
        if (set == null) return;
        for (String s : set) {
            String kv = s.split(";", 2)[0];
            int eq = kv.indexOf('=');
            if (eq > 0) i.cookies.put(kv.substring(0, eq).trim(), kv.substring(eq + 1).trim());
        }
    }

    private static Info fromPage(String url) throws Exception {
        Info i = new Info();
        String u = url;
        String html = null;
        for (int hop = 0; hop < 8 && html == null; hop++) {
            HttpURLConnection c = (HttpURLConnection) new URL(u).openConnection();
            try {
                c.setInstanceFollowRedirects(false);
                c.setConnectTimeout(20000);
                c.setReadTimeout(30000);
                c.setRequestProperty("User-Agent", UA);
                c.setRequestProperty("Accept", "text/html,application/xhtml+xml");
                c.setRequestProperty("Accept-Language", "en-US,en;q=0.9");
                if (!i.cookies.isEmpty()) c.setRequestProperty("Cookie", i.headers().get("Cookie"));
                int code = c.getResponseCode();
                keepCookies(c, i);
                if (code >= 300 && code < 400 && c.getHeaderField("Location") != null) {
                    u = new URL(new URL(u), c.getHeaderField("Location")).toString();
                    continue;
                }
                if (code != 200) throw new IllegalStateException("HTTP " + code);
                try (InputStream in = c.getInputStream()) {
                    html = NpDownloader.read(in);
                }
            } finally {
                c.disconnect();
            }
        }
        if (html == null) throw new IllegalStateException("redirects");
        i.page = u;
        JSONObject item = null;
        String json = script(html, "__UNIVERSAL_DATA_FOR_REHYDRATION__");
        if (json != null) {
            JSONObject scope = new JSONObject(json).optJSONObject("__DEFAULT_SCOPE__");
            JSONObject detail = scope == null ? null : scope.optJSONObject("webapp.video-detail");
            JSONObject info = detail == null ? null : detail.optJSONObject("itemInfo");
            item = info == null ? null : info.optJSONObject("itemStruct");
        }
        if (item == null) {
            json = script(html, "SIGI_STATE");
            if (json != null) {
                JSONObject mod = new JSONObject(json).optJSONObject("ItemModule");
                if (mod != null && mod.keys().hasNext()) item = mod.optJSONObject(mod.keys().next());
            }
        }
        if (item == null) throw new IllegalStateException("no video data on page");
        i.title = item.optString("desc", "");
        JSONObject video = item.optJSONObject("video");
        if (video != null) {
            i.video = video.optString("playAddr", "");
            if (i.video.isEmpty()) i.video = video.optString("downloadAddr", "");
            if (i.video.isEmpty()) {
                JSONArray br = video.optJSONArray("bitrateInfo");
                JSONObject pa = br == null || br.length() == 0 ? null : br.getJSONObject(0).optJSONObject("PlayAddr");
                JSONArray ul = pa == null ? null : pa.optJSONArray("UrlList");
                if (ul != null && ul.length() > 0) i.video = ul.getString(0);
            }
            i.dur = video.optLong("duration", -1);
        }
        Object a = item.opt("author");
        if (a instanceof JSONObject) {
            JSONObject ao = (JSONObject) a;
            i.author = ao.optString("nickname", ao.optString("uniqueId", ""));
            String uid = ao.optString("uniqueId", "");
            if (!uid.isEmpty()) i.authorUrl = "https://www.tiktok.com/@" + uid;
        } else if (a instanceof String) {
            i.author = (String) a;
        }
        JSONObject music = item.optJSONObject("music");
        if (music != null) i.audio = music.optString("playUrl", "");
        if (i.video.isEmpty()) throw new IllegalStateException("no video address");
        return i;
    }

    private static String script(String html, String id) {
        Matcher m = Pattern.compile("<script[^>]*id=\"" + Pattern.quote(id) + "\"[^>]*>([\\s\\S]*?)</script>").matcher(html);
        return m.find() ? m.group(1) : null;
    }

    private static Info fromTikwm(String url) throws Exception {
        byte[] body = ("url=" + URLEncoder.encode(url, "UTF-8") + "&hd=1").getBytes(StandardCharsets.UTF_8);
        HttpURLConnection c = (HttpURLConnection) new URL("https://www.tikwm.com/api/").openConnection();
        String text;
        try {
            c.setRequestMethod("POST");
            c.setConnectTimeout(20000);
            c.setReadTimeout(30000);
            c.setDoOutput(true);
            c.setRequestProperty("User-Agent", UA);
            c.setRequestProperty("Content-Type", "application/x-www-form-urlencoded");
            try (OutputStream o = c.getOutputStream()) {
                o.write(body);
            }
            int code = c.getResponseCode();
            if (code != 200) throw new IllegalStateException("tikwm HTTP " + code);
            try (InputStream in = c.getInputStream()) {
                text = NpDownloader.read(in);
            }
        } finally {
            c.disconnect();
        }
        JSONObject r = new JSONObject(text);
        if (r.optInt("code", -1) != 0) throw new IllegalStateException("tikwm: " + r.optString("msg", "?"));
        JSONObject d = r.getJSONObject("data");
        Info i = new Info();
        i.page = url;
        i.title = d.optString("title", "");
        i.video = abs(d.optString("hdplay", ""));
        if (i.video.isEmpty()) i.video = abs(d.optString("play", ""));
        i.audio = abs(d.optString("music", ""));
        i.dur = d.optLong("duration", -1);
        JSONObject au = d.optJSONObject("author");
        if (au != null) {
            i.author = au.optString("nickname", "");
            String uid = au.optString("unique_id", "");
            if (!uid.isEmpty()) i.authorUrl = "https://www.tiktok.com/@" + uid;
        }
        if (i.video.isEmpty()) throw new IllegalStateException("tikwm: no video");
        return i;
    }

    private static String abs(String u) {
        if (u == null || u.isEmpty()) return "";
        return u.startsWith("http") ? u : "https://www.tikwm.com" + (u.startsWith("/") ? "" : "/") + u;
    }

    static Item item(Info t, String url) {
        String title = t.title.isEmpty() ? "TikTok" : t.title;
        if (title.length() > 150) title = title.substring(0, 150) + "…";
        return Item.video(url, title, t.author, "", t.dur);
    }
}
