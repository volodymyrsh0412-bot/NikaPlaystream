package ua.nika.playstream;

import android.content.Context;
import android.net.Uri;
import android.webkit.CookieManager;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.Iterator;
import java.util.List;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

/**
 * Версія 13: акаунт YouTube. Вхід — на сторінці Google у вбудованому вікні (LoginActivity),
 * пароль Плейстрім не бачить. Запам'ятовується тільки вхід (cookie, як у браузері).
 * Акаунт потрібен, щоб прочитати підписки і рекомендації; ролики грають без акаунта, крім тих, які YouTube
 * дає лише після входу (18+): вони відкриваються на сторінці YouTube (PageActivity, версія 54).
 */
final class Acct {
    static final String PREF_ON = "acct_on";
    static final String PREF_SYNC = "acct_sync";
    static final String START = "https://accounts.google.com/ServiceLogin?service=youtube&uilel=3&passive=true"
            + "&continue=https%3A%2F%2Fm.youtube.com%2F";
    private static final String ORIGIN = "https://www.youtube.com";
    private static final String CLIENT_VER = "2.20251201.01.00";
    private static final String UA = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36";

    /** Вхід закінчився або його немає — треба ввійти ще раз. */
    static final class NeedLogin extends Exception {
        NeedLogin() {
            super("need login");
        }
    }

    private Acct() { }

    static boolean on(Context c) {
        return Cfg.p(c).getBoolean(PREF_ON, false);
    }

    static String cookies() {
        try {
            String s = CookieManager.getInstance().getCookie(ORIGIN);
            return s == null ? "" : s;
        } catch (Throwable t) {
            return "";
        }
    }

    static String cookie(String all, String name) {
        for (String part : all.split(";")) {
            String p = part.trim();
            int eq = p.indexOf('=');
            if (eq > 0 && p.substring(0, eq).equals(name)) return p.substring(eq + 1);
        }
        return "";
    }

    static boolean hasLogin(String all) {
        return !cookie(all, "SAPISID").isEmpty() || !cookie(all, "__Secure-3PAPISID").isEmpty();
    }

    /** Вийти: забути вхід. Підписки лишаються в Плейстрімі. Викликати з головного потоку. */
    static void logout(Context c) {
        try {
            CookieManager cm = CookieManager.getInstance();
            cm.removeAllCookies(null);
            cm.flush();
            android.webkit.WebStorage.getInstance().deleteAllData();
        } catch (Throwable t) {
            Journal.add(c, "акаунт: вихід " + t);
        }
        Cfg.put(c, PREF_ON, false);
        Journal.add(c, "акаунт: вийшли");
    }

    // ---------- Запити до YouTube від імені акаунта ----------

    private static String sha1(String s) throws Exception {
        byte[] d = MessageDigest.getInstance("SHA-1").digest(s.getBytes(StandardCharsets.UTF_8));
        StringBuilder b = new StringBuilder();
        for (byte x : d) b.append(String.format(java.util.Locale.US, "%02x", x));
        return b.toString();
    }

    private static String auth(String ck) throws Exception {
        return auth(ck, ORIGIN);
    }

    private static String auth(String ck, String origin) throws Exception {
        long ts = System.currentTimeMillis() / 1000;
        StringBuilder a = new StringBuilder();
        String[][] parts = {{"SAPISIDHASH", "SAPISID"}, {"SAPISID1PHASH", "__Secure-1PAPISID"}, {"SAPISID3PHASH", "__Secure-3PAPISID"}};
        for (String[] p : parts) {
            String v = cookie(ck, p[1]);
            if (v.isEmpty() && p[1].equals("SAPISID")) v = cookie(ck, "__Secure-3PAPISID");
            if (v.isEmpty()) continue;
            if (a.length() > 0) a.append(' ');
            a.append(p[0]).append(' ').append(ts).append('_').append(sha1(ts + " " + v + " " + origin));
        }
        return a.toString();
    }

    private static JSONObject browse(String ck, String browseId, String cont) throws Exception {
        JSONObject extra = new JSONObject();
        if (cont != null) extra.put("continuation", cont);
        else extra.put("browseId", browseId);
        return post(ck, "browse", extra);
    }

    /** Запит до YouTube від імені акаунта (path — browse, account/account_menu тощо). */
    private static JSONObject post(String ck, String path, JSONObject extra) throws Exception {
        return post(ck, path, extra, true);
    }

    /**
     * Версія 46 / 22: пошук YouTube з фільтром за датою чи сортуванням (sp — параметр YouTube). Без акаунта теж працює;
     * якщо ввійшли — від імені акаунта.
     */
    static Yt.Result searchFiltered(String q, String sp, String cont) throws Exception {
        String ck = "";
        try {
            ck = cookies();
            if (ck == null || !hasLogin(ck)) ck = "";
        } catch (Throwable ignored) {
            ck = "";
        }
        JSONObject extra = new JSONObject();
        if (cont != null) {
            extra.put("continuation", cont);
        } else {
            extra.put("query", q);
            if (sp != null && !sp.isEmpty()) extra.put("params", sp);
        }
        JSONObject r = post(ck, "search", extra, false);
        Found f = new Found();
        walk(r, f, true);
        Yt.Result res = new Yt.Result();
        res.items.addAll(f.items);
        final String next = f.cont;
        if (next != null && !next.isEmpty() && !next.equals(cont) && !f.items.isEmpty()) {
            res.more = () -> searchFiltered(q, sp, next);
        }
        return res;
    }

    private static JSONObject post(String ck, String path, JSONObject extra, boolean strict) throws Exception {
        String[] l = L.yt();
        JSONObject client = new JSONObject()
                .put("clientName", "WEB")
                .put("clientVersion", CLIENT_VER)
                .put("hl", l[0])
                .put("gl", l[1]);
        JSONObject body = new JSONObject().put("context", new JSONObject().put("client", client));
        for (Iterator<String> it = extra.keys(); it.hasNext(); ) {
            String k = it.next();
            body.put(k, extra.get(k));
        }
        HttpURLConnection c = (HttpURLConnection) new URL(ORIGIN + "/youtubei/v1/" + path + "?prettyPrint=false").openConnection();
        try {
            c.setConnectTimeout(20000);
            c.setReadTimeout(30000);
            c.setRequestMethod("POST");
            c.setDoOutput(true);
            c.setRequestProperty("Content-Type", "application/json");
            c.setRequestProperty("User-Agent", UA);
            if (!ck.isEmpty()) {
                c.setRequestProperty("Cookie", ck);
                c.setRequestProperty("Authorization", auth(ck));
            }
            c.setRequestProperty("X-Origin", ORIGIN);
            c.setRequestProperty("Origin", ORIGIN);
            c.setRequestProperty("Referer", ORIGIN + "/");
            c.setRequestProperty("X-Goog-AuthUser", "0");
            c.setRequestProperty("X-Youtube-Client-Name", "1");
            c.setRequestProperty("X-Youtube-Client-Version", CLIENT_VER);
            c.setRequestProperty("Accept-Language", l[0]);
            try (OutputStream o = c.getOutputStream()) {
                o.write(body.toString().getBytes(StandardCharsets.UTF_8));
            }
            int code = c.getResponseCode();
            if (strict && (code == 401 || code == 403)) throw new NeedLogin();
            if (code != 200) throw new IOException("YouTube HTTP " + code);
            JSONObject r;
            try (InputStream in = c.getInputStream()) {
                r = new JSONObject(NpDownloader.read(in));
            }
            JSONObject ctx = r.optJSONObject("responseContext");
            JSONObject main = ctx == null ? null : ctx.optJSONObject("mainAppWebResponseContext");
            if (strict && main != null && main.optBoolean("loggedOut", false)) throw new NeedLogin();
            return r;
        } finally {
            c.disconnect();
        }
    }

    private static String ck() throws NeedLogin {
        String ck = cookies();
        if (!hasLogin(ck)) throw new NeedLogin();
        return ck;
    }

    // ---------- Розбір відповіді (шукаємо потрібне будь-де, бо YouTube часто міняє будову) ----------

    private static final Set<String> CH_KEYS = new HashSet<>(java.util.Arrays.asList(
            "channelRenderer", "gridChannelRenderer", "compactChannelRenderer"));
    private static final Set<String> VIDEO_KEYS = new HashSet<>(java.util.Arrays.asList(
            "videoRenderer", "compactVideoRenderer", "gridVideoRenderer", "videoWithContextRenderer", "playlistVideoRenderer"));
    private static final Set<String> PL_KEYS = new HashSet<>(java.util.Arrays.asList(
            "gridPlaylistRenderer", "playlistRenderer", "compactPlaylistRenderer"));

    private static final class Found {
        final List<Item> items = new ArrayList<>();
        final Set<String> seen = new HashSet<>();
        String cont;
    }

    static String text(JSONObject o, String key) {
        if (o == null) return "";
        Object v = o.opt(key);
        if (v instanceof String) return (String) v;
        if (!(v instanceof JSONObject)) return "";
        JSONObject t = (JSONObject) v;
        if (t.has("simpleText")) return t.optString("simpleText", "");
        if (t.has("content")) return t.optString("content", "");
        JSONArray runs = t.optJSONArray("runs");
        if (runs == null) return "";
        StringBuilder b = new StringBuilder();
        for (int k = 0; k < runs.length(); k++) {
            JSONObject r = runs.optJSONObject(k);
            if (r != null) b.append(r.optString("text", ""));
        }
        return b.toString();
    }

    private static long seconds(String s) {
        if (s == null || !s.matches("\\d{1,3}(:\\d{2}){1,2}")) return -1;
        long t = 0;
        for (String p : s.split(":")) t = t * 60 + Long.parseLong(p);
        return t;
    }

    private static String browseIdOf(JSONObject textObj) {
        if (textObj == null) return "";
        JSONArray runs = textObj.optJSONArray("runs");
        if (runs == null || runs.length() == 0) return "";
        JSONObject r = runs.optJSONObject(0);
        JSONObject nav = r == null ? null : r.optJSONObject("navigationEndpoint");
        JSONObject be = nav == null ? null : nav.optJSONObject("browseEndpoint");
        return be == null ? "" : be.optString("browseId", "");
    }

    private static void channel(JSONObject r, Found f) {
        String id = r.optString("channelId", "");
        if (!id.startsWith("UC") || !f.seen.add(id)) return;
        String title = text(r, "title");
        if (title.isEmpty()) title = text(r, "displayName");
        if (title.isEmpty()) title = id;
        Item c = new Item();
        c.kind = Item.CHANNEL;
        c.url = "https://www.youtube.com/channel/" + id;
        c.title = title;
        c.extra = id;
        f.items.add(c);
    }

    private static void video(JSONObject r, Found f) {
        String id = r.optString("videoId", "");
        if (id.isEmpty() || !f.seen.add(id)) return;
        String title = text(r, "title");
        if (title.isEmpty()) title = text(r, "headline");
        if (title.isEmpty()) return;
        String ownerKey = r.has("ownerText") ? "ownerText" : r.has("shortBylineText") ? "shortBylineText" : "longBylineText";
        JSONObject owner = r.optJSONObject(ownerKey);
        String chName = text(r, ownerKey);
        String chId = browseIdOf(owner);
        Item v = Item.video("https://www.youtube.com/watch?v=" + id, title, chName,
                chId.startsWith("UC") ? "https://www.youtube.com/channel/" + chId : "", seconds(text(r, "lengthText")));
        String d = text(r, "publishedTimeText");
        if (!d.isEmpty()) v.date = d;
        f.items.add(v);
    }

    /** Версія 15: плейлист акаунта — відкривається теж від імені акаунта (бо може бути приватним). */
    private static void playlist(String id, String title, Found f) {
        if (id.isEmpty() || title.isEmpty() || !f.seen.add("pl" + id)) return;
        Item p = Item.folder(L.t("Плейлист: ") + title, "ab:VL" + id);
        p.url = "https://www.youtube.com/playlist?list=" + id;
        f.items.add(p);
    }

    private static void lockup(JSONObject r, Found f) {
        String type = r.optString("contentType", "");
        if (type.startsWith("LOCKUP_CONTENT_TYPE_PLAYLIST") || type.startsWith("LOCKUP_CONTENT_TYPE_PODCAST")) {
            JSONObject meta = r.optJSONObject("metadata");
            playlist(r.optString("contentId", ""), text(meta == null ? null : meta.optJSONObject("lockupMetadataViewModel"), "title"), f);
            return;
        }
        if (!"LOCKUP_CONTENT_TYPE_VIDEO".equals(type)) return;
        String id = r.optString("contentId", "");
        if (id.isEmpty() || !f.seen.add(id)) return;
        JSONObject meta = r.optJSONObject("metadata");
        JSONObject lm = meta == null ? null : meta.optJSONObject("lockupMetadataViewModel");
        String title = text(lm, "title");
        if (title.isEmpty()) return;
        String chName = "";
        try {
            JSONObject cm = lm.getJSONObject("metadata").getJSONObject("contentMetadataViewModel");
            JSONArray rows = cm.getJSONArray("metadataRows");
            JSONArray parts = rows.getJSONObject(0).getJSONArray("metadataParts");
            chName = text(parts.getJSONObject(0), "text");
        } catch (Exception ignored) { }
        long dur = -1;
        List<String> texts = new ArrayList<>();
        strings(r.optJSONObject("contentImage"), texts);
        for (String t : texts) {
            long s = seconds(t);
            if (s > 0) {
                dur = s;
                break;
            }
        }
        f.items.add(Item.video("https://www.youtube.com/watch?v=" + id, title, chName, "", dur));
    }

    private static void strings(Object o, List<String> out) {
        if (o instanceof JSONObject) {
            JSONObject j = (JSONObject) o;
            for (Iterator<String> it = j.keys(); it.hasNext(); ) {
                String k = it.next();
                Object v = j.opt(k);
                if (v instanceof String) out.add((String) v);
                else strings(v, out);
            }
        } else if (o instanceof JSONArray) {
            JSONArray a = (JSONArray) o;
            for (int k = 0; k < a.length(); k++) strings(a.opt(k), out);
        }
    }

    private static void walk(Object o, Found f, boolean videos) {
        if (o instanceof JSONObject) {
            JSONObject j = (JSONObject) o;
            for (Iterator<String> it = j.keys(); it.hasNext(); ) {
                String k = it.next();
                Object v = j.opt(k);
                if (v instanceof JSONObject) {
                    JSONObject jo = (JSONObject) v;
                    if (!videos && CH_KEYS.contains(k)) {
                        channel(jo, f);
                        continue;
                    }
                    if (videos && VIDEO_KEYS.contains(k)) {
                        video(jo, f);
                        continue;
                    }
                    if (videos && PL_KEYS.contains(k)) {
                        playlist(jo.optString("playlistId", ""), text(jo, "title"), f);
                        continue;
                    }
                    if (videos && "lockupViewModel".equals(k)) {
                        lockup(jo, f);
                        continue;
                    }
                    if ("reelItemRenderer".equals(k) || "shortsLockupViewModel".equals(k)) continue;
                    if ("continuationCommand".equals(k)) {
                        String t = jo.optString("token", "");
                        if (!t.isEmpty()) f.cont = t;
                    }
                }
                walk(v, f, videos);
            }
        } else if (o instanceof JSONArray) {
            JSONArray a = (JSONArray) o;
            for (int k = 0; k < a.length(); k++) walk(a.opt(k), f, videos);
        }
    }

    // ---------- Версія Плей Мьюзік: музична бібліотека (YouTube Music) ----------

    private static final String ORIGIN_M = "https://music.youtube.com";

    private static JSONObject postMusic(String ck, String browseId, String cont) throws Exception {
        String[] l = L.yt();
        JSONObject client = new JSONObject()
                .put("clientName", "WEB_REMIX")
                .put("clientVersion", "1.20251124.03.00")
                .put("hl", l[0])
                .put("gl", l[1]);
        JSONObject body = new JSONObject().put("context", new JSONObject().put("client", client));
        String url = ORIGIN_M + "/youtubei/v1/browse?prettyPrint=false";
        if (cont != null) url += "&ctoken=" + java.net.URLEncoder.encode(cont, "UTF-8") + "&continuation=" + java.net.URLEncoder.encode(cont, "UTF-8") + "&type=next";
        else body.put("browseId", browseId);
        HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
        try {
            c.setConnectTimeout(20000);
            c.setReadTimeout(30000);
            c.setRequestMethod("POST");
            c.setDoOutput(true);
            c.setRequestProperty("Content-Type", "application/json");
            c.setRequestProperty("User-Agent", UA);
            c.setRequestProperty("Cookie", ck);
            c.setRequestProperty("Authorization", auth(ck, ORIGIN_M));
            c.setRequestProperty("X-Origin", ORIGIN_M);
            c.setRequestProperty("Origin", ORIGIN_M);
            c.setRequestProperty("Referer", ORIGIN_M + "/");
            c.setRequestProperty("X-Goog-AuthUser", "0");
            c.setRequestProperty("X-Youtube-Client-Name", "67");
            c.setRequestProperty("X-Youtube-Client-Version", "1.20251124.03.00");
            c.setRequestProperty("Accept-Language", l[0]);
            try (OutputStream o = c.getOutputStream()) {
                o.write(body.toString().getBytes(StandardCharsets.UTF_8));
            }
            int code = c.getResponseCode();
            if (code == 401 || code == 403) throw new NeedLogin();
            if (code != 200) throw new IOException("YouTube Music HTTP " + code);
            try (InputStream in = c.getInputStream()) {
                return new JSONObject(NpDownloader.read(in));
            }
        } finally {
            c.disconnect();
        }
    }

    private static void musicWalk(Object o, Found f) {
        if (o instanceof JSONObject) {
            JSONObject j = (JSONObject) o;
            for (Iterator<String> it = j.keys(); it.hasNext(); ) {
                String k = it.next();
                Object v = j.opt(k);
                if (v instanceof JSONObject) {
                    JSONObject jo = (JSONObject) v;
                    if ("musicResponsiveListItemRenderer".equals(k)) {
                        String id = firstBrowseId(jo);
                        if (id.startsWith("UC") && f.seen.add(id)) {
                            String title = firstRunText(jo);
                            Item c = new Item();
                            c.kind = Item.CHANNEL;
                            c.url = "https://www.youtube.com/channel/" + id;
                            c.title = title.isEmpty() ? id : title;
                            c.extra = id;
                            f.items.add(c);
                        }
                        continue;
                    }
                    if ("nextContinuationData".equals(k)) {
                        String t = jo.optString("continuation", "");
                        if (!t.isEmpty()) f.cont = t;
                    }
                    if ("continuationCommand".equals(k)) {
                        String t = jo.optString("token", "");
                        if (!t.isEmpty()) f.cont = t;
                    }
                }
                musicWalk(v, f);
            }
        } else if (o instanceof JSONArray) {
            JSONArray a = (JSONArray) o;
            for (int k = 0; k < a.length(); k++) musicWalk(a.opt(k), f);
        }
    }

    private static String firstBrowseId(Object o) {
        if (o instanceof JSONObject) {
            JSONObject j = (JSONObject) o;
            if (j.has("browseId")) return j.optString("browseId", "");
            for (Iterator<String> it = j.keys(); it.hasNext(); ) {
                String r = firstBrowseId(j.opt(it.next()));
                if (!r.isEmpty()) return r;
            }
        } else if (o instanceof JSONArray) {
            JSONArray a = (JSONArray) o;
            for (int k = 0; k < a.length(); k++) {
                String r = firstBrowseId(a.opt(k));
                if (!r.isEmpty()) return r;
            }
        }
        return "";
    }

    private static String firstRunText(JSONObject item) {
        JSONArray cols = item.optJSONArray("flexColumns");
        if (cols == null || cols.length() == 0) return "";
        JSONObject c0 = cols.optJSONObject(0);
        JSONObject r = c0 == null ? null : c0.optJSONObject("musicResponsiveListItemFlexColumnRenderer");
        JSONObject t = r == null ? null : r.optJSONObject("text");
        JSONArray runs = t == null ? null : t.optJSONArray("runs");
        return runs == null || runs.length() == 0 ? "" : runs.optJSONObject(0).optString("text", "");
    }

    /** Виконавці, на яких підписані в YouTube Music (а не всі канали YouTube). */
    static List<Item> musicChannels() throws Exception {
        String ck = ck();
        Found f = new Found();
        String cont = null;
        for (int page = 0; page < 20; page++) {
            f.cont = null;
            musicWalk(postMusic(ck, "FEmusic_library_corpus_artists", cont), f);
            if (f.cont == null || f.cont.equals(cont)) break;
            cont = f.cont;
        }
        return f.items;
    }

    // ---------- Підписки ----------

    /** Усі канали, на які підписаний акаунт. */
    static List<Item> channels() throws Exception {
        String ck = ck();
        Found f = new Found();
        String cont = null;
        for (int page = 0; page < 40; page++) {
            f.cont = null;
            walk(browse(ck, "FEchannels", cont), f, false);
            if (f.cont == null || f.cont.equals(cont)) break;
            cont = f.cont;
        }
        return f.items;
    }

    /**
     * Оновити підписки з акаунта: додати нові, прибрати ті, від яких відписалися на YouTube.
     * Канали, на які підписалися тільки в Плейстрімі, не чіпаємо. Повертає текст для озвучення.
     */
    static String syncSubs(Context c) throws Exception {
        boolean music = BuildConfig.APPLICATION_ID.endsWith(".playmusic");
        List<Item> chans = music ? musicChannels() : channels();
        if (music) Journal.add(c, "підписки YouTube Music: виконавців " + chans.size());
        if (chans.isEmpty()) return music
                ? L.t("У YouTube Music не знайдено підписок на виконавців. Нічого не змінено.")
                : L.t("В акаунті не знайдено підписок. Нічого не змінено.");
        Set<String> ids = new HashSet<>();
        for (Item ch : chans) ids.add(ch.extra);
        List<Item> out = new ArrayList<>();
        List<Item> removed = new ArrayList<>();
        Set<String> have = new HashSet<>();
        for (Item s : Subs.list(c)) {
            if (ids.contains(s.extra)) {
                s.acct = true;
                out.add(s);
                have.add(s.extra);
            } else if (s.acct) {
                removed.add(s);
            } else {
                out.add(s);
                if (!s.extra.isEmpty()) have.add(s.extra);
            }
        }
        int added = 0;
        long now = System.currentTimeMillis();
        for (Item ch : chans) {
            if (have.contains(ch.extra)) continue;
            ch.acct = true;
            ch.time = now;
            out.add(ch);
            added++;
        }
        out.sort((a, b) -> a.title.compareToIgnoreCase(b.title));
        Library.save(c, Library.SUBS, out);
        for (Item r : removed) Subs.unsubscribe(c, r);
        Cfg.put(c, PREF_SYNC, now);
        Subs.schedule(c);
        Journal.add(c, "акаунт: підписок " + chans.size() + ", нових " + added + ", прибрано " + removed.size());
        return L.t("Підписки оновлено. Каналів ") + out.size() + L.t(", нових ") + added + L.t(", прибрано ") + removed.size();
    }

    // ---------- Рекомендації ----------

    /** Рекомендації з головної сторінки YouTube цього акаунта. */
    static List<Item> recommendations() throws Exception {
        String ck = ck();
        Found f = new Found();
        String cont = null;
        for (int page = 0; page < 3 && f.items.size() < 60; page++) {
            f.cont = null;
            walk(browse(ck, "FEwhat_to_watch", cont), f, true);
            if (f.cont == null || f.cont.equals(cont)) break;
            cont = f.cont;
        }
        return f.items;
    }

    // ---------- Версія 15: розділи акаунта (історія, переглянути пізніше, сподобалися, плейлисти) ----------

    /** Сторінка розділу акаунта: FEhistory, VLWL, VLLL, FEplaylist_aggregation, VL<плейлист>. */
    static Yt.Result page(String browseId) throws Exception {
        return page(browseId, null);
    }

    private static Yt.Result page(String browseId, String cont) throws Exception {
        Found f = new Found();
        walk(browse(ck(), browseId, cont), f, true);
        Yt.Result r = new Yt.Result();
        r.items.addAll(f.items);
        String next = f.cont;
        if (next != null && !next.equals(cont) && !f.items.isEmpty()) r.more = () -> page(browseId, next);
        return r;
    }

    /** Адреса свого каналу (з меню акаунта). */
    static String myChannel() throws Exception {
        List<String> all = new ArrayList<>();
        strings(post(ck(), "account/account_menu", new JSONObject()), all);
        for (String t : all) if (t.matches("UC[A-Za-z0-9_-]{22}")) return "https://www.youtube.com/channel/" + t;
        return "";
    }

    // ---------- Імпорт з файла Google Takeout ----------

    private static final Pattern UC = Pattern.compile("UC[A-Za-z0-9_-]{22}");

    /** Імпорт підписок з subscriptions.csv (або цілого архіву Takeout .zip). Повертає текст для озвучення. */
    static String importFile(Context c, Uri uri) throws Exception {
        String csv = null;
        try (InputStream raw = c.getContentResolver().openInputStream(uri)) {
            if (raw == null) throw new IOException("no file");
            BufferedInputStream in = new BufferedInputStream(raw);
            in.mark(4);
            int b1 = in.read(), b2 = in.read();
            in.reset();
            if (b1 == 'P' && b2 == 'K') {
                ZipInputStream z = new ZipInputStream(in);
                ZipEntry e;
                while ((e = z.getNextEntry()) != null) {
                    String en = e.getName().toLowerCase(java.util.Locale.ROOT);
                    if (en.endsWith("newpipe.db")) {
                        java.util.Map<String, String> m = new java.util.LinkedHashMap<>();
                        int lists = Imports.newPipeDb(c, z, m);
                        return importMap(c, m) + (lists > 0 ? L.t(". Плейлистів: ") + lists : "");
                    }
                    if (e.isDirectory() || !en.endsWith(".csv")) continue;
                    String t = new String(readAll(z), StandardCharsets.UTF_8);
                    if (UC.matcher(t).find() && t.contains("youtube.com")) {
                        csv = t;
                        break;
                    }
                }
            } else {
                csv = new String(readAll(in), StandardCharsets.UTF_8);
            }
        }
        if (csv == null) return L.t("У файлі не знайдено підписок YouTube.");
        java.util.Map<String, String> other = Imports.parse(csv);
        if (other != null) return importMap(c, other);
        List<Item> subs = Subs.list(c);
        Set<String> have = new HashSet<>();
        for (Item s : subs) have.add(s.extra);
        int added = 0, total = 0;
        long now = System.currentTimeMillis();
        for (String line : csv.split("\r?\n")) {
            List<String> cols = cols(line);
            if (cols.isEmpty()) continue;
            Matcher m = UC.matcher(cols.get(0));
            if (!m.find()) continue;
            String id = m.group();
            total++;
            if (!have.add(id)) continue;
            Item ch = new Item();
            ch.kind = Item.CHANNEL;
            ch.extra = id;
            ch.url = "https://www.youtube.com/channel/" + id;
            ch.title = cols.size() > 2 ? cols.get(2).trim() : id;
            if (ch.title.isEmpty()) ch.title = id;
            ch.time = now;
            subs.add(ch);
            added++;
        }
        if (total == 0) return L.t("У файлі не знайдено підписок YouTube.");
        subs.sort((a, b) -> a.title.compareToIgnoreCase(b.title));
        Library.save(c, Library.SUBS, subs);
        Subs.schedule(c);
        Journal.add(c, "імпорт підписок: у файлі " + total + ", нових " + added);
        return L.t("Імпортовано. У файлі каналів ") + total + L.t(", нових ") + added;
    }

    /** Підписки з NewPipe, FreeTube чи OPML. */
    private static String importMap(Context c, java.util.Map<String, String> found) {
        if (found.isEmpty()) return L.t("У файлі не знайдено підписок YouTube.");
        List<Item> subs = Subs.list(c);
        Set<String> have = new HashSet<>();
        for (Item s : subs) have.add(s.extra);
        int added = 0;
        for (java.util.Map.Entry<String, String> e : found.entrySet()) {
            if (!have.add(e.getKey())) continue;
            Item ch = new Item();
            ch.kind = Item.CHANNEL;
            ch.extra = e.getKey();
            ch.url = "https://www.youtube.com/channel/" + e.getKey();
            ch.title = e.getValue();
            ch.time = System.currentTimeMillis();
            subs.add(ch);
            added++;
        }
        subs.sort((a, b) -> a.title.compareToIgnoreCase(b.title));
        Library.save(c, Library.SUBS, subs);
        Subs.schedule(c);
        Journal.add(c, "імпорт підписок: у файлі " + found.size() + ", нових " + added);
        return L.t("Імпортовано. У файлі каналів ") + found.size() + L.t(", нових ") + added;
    }

    private static byte[] readAll(InputStream in) throws IOException {
        ByteArrayOutputStream o = new ByteArrayOutputStream();
        byte[] buf = new byte[16384];
        int n;
        while ((n = in.read(buf)) > 0) {
            o.write(buf, 0, n);
            if (o.size() > 20 * 1024 * 1024) break;
        }
        return o.toByteArray();
    }

    /** Розбити рядок CSV на стовпці (з урахуванням лапок). */
    private static List<String> cols(String line) {
        List<String> out = new ArrayList<>();
        StringBuilder b = new StringBuilder();
        boolean q = false;
        for (int k = 0; k < line.length(); k++) {
            char ch = line.charAt(k);
            if (q) {
                if (ch == '"') {
                    if (k + 1 < line.length() && line.charAt(k + 1) == '"') {
                        b.append('"');
                        k++;
                    } else q = false;
                } else b.append(ch);
            } else if (ch == '"') q = true;
            else if (ch == ',') {
                out.add(b.toString());
                b.setLength(0);
            } else b.append(ch);
        }
        out.add(b.toString());
        return out;
    }
}
