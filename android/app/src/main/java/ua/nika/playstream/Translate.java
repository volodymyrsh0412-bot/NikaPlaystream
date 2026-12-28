package ua.nika.playstream;

import android.content.Context;

import com.google.android.gms.tasks.Tasks;
import com.google.mlkit.common.model.DownloadConditions;
import com.google.mlkit.common.model.RemoteModelManager;
import com.google.mlkit.nl.languageid.LanguageIdentification;
import com.google.mlkit.nl.languageid.LanguageIdentifier;
import com.google.mlkit.nl.translate.TranslateLanguage;
import com.google.mlkit.nl.translate.TranslateRemoteModel;
import com.google.mlkit.nl.translate.Translation;
import com.google.mlkit.nl.translate.Translator;
import com.google.mlkit.nl.translate.TranslatorOptions;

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
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.TimeUnit;

/**
 * Переклад назв роликів мовою програми.
 * Версія 51 / 27: перекладачі по черзі — Google (два різні сервери), MyMemory і перекладач на телефоні (Google ML Kit,
 * без інтернету, модель мови завантажується один раз, коли її вибрано в налаштуваннях). Якщо сервіс відповів
 * «забагато запитів» (HTTP 429), він відпочиває: 30 хвилин, далі вдвічі довше, до 6 годин. Неперекладене більше
 * не запам'ятовується як «перекладене» (раніше через це назви лишались англійськими назавжди).
 */
final class Translate {
    static final String PREF = "translate";
    /** Спосіб: 0 — онлайн, а якщо не вийшло — на телефоні; 1 — тільки онлайн; 2 — тільки на телефоні. */
    static final String MODE = "translate_mode";
    static final String[] MODE_NAMES = {"Онлайн, а якщо не вийшло — на телефоні", "Тільки онлайн", "Тільки на телефоні, без інтернету"};
    private static final int MAX_CACHE = 6000;
    private static final String KEY = "v3|";

    private static JSONObject cache;
    private static boolean dirty = false;

    private Translate() { }

    static boolean on(Context c) {
        return Cfg.p(c).getBoolean(PREF, true);
    }

    static int mode(Context c) {
        int m = Cfg.p(c).getInt(MODE, 0);
        return m < 0 || m > 2 ? 0 : m;
    }

    private static File file(Context c) {
        return new File(c.getApplicationContext().getFilesDir(), "translate-cache.json");
    }

    private static synchronized JSONObject cache(Context c) {
        if (cache == null) {
            try (InputStream in = new FileInputStream(file(c))) {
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

    // ------------------------------------------------------------------ відпочинок сервісів після «429»

    private static final String[] SERVICES = {"google", "google2", "mymemory"};

    private static boolean resting(Context c, String s) {
        return System.currentTimeMillis() < Cfg.p(c).getLong("tr_rest_" + s, 0);
    }

    private static void rest(Context c, String s) {
        int lvl = Math.min(4, Cfg.p(c).getInt("tr_lvl_" + s, 0));
        long ms = 30L * 60_000L << lvl; // 30 хв, 1 год, 2, 4, 8 (не більше 6 годин)
        ms = Math.min(ms, 6L * 3_600_000L);
        Cfg.p(c).edit().putLong("tr_rest_" + s, System.currentTimeMillis() + ms).putInt("tr_lvl_" + s, lvl + 1).apply();
        Journal.add(c, "переклад назв: " + s + " відповів «забагато запитів», відпочиває до "
                + new SimpleDateFormat("HH:mm", Locale.US).format(new Date(System.currentTimeMillis() + ms)));
    }

    private static void ok(Context c, String s) {
        if (Cfg.p(c).getInt("tr_lvl_" + s, 0) != 0) Cfg.p(c).edit().putInt("tr_lvl_" + s, 0).apply();
    }

    /** Для журналу і налаштувань: які сервіси зараз відпочивають. */
    static String restInfo(Context c) {
        StringBuilder b = new StringBuilder();
        SimpleDateFormat f = new SimpleDateFormat("HH:mm", Locale.US);
        for (String s : SERVICES) {
            long t = Cfg.p(c).getLong("tr_rest_" + s, 0);
            if (t > System.currentTimeMillis()) b.append(b.length() > 0 ? ", " : "").append(s).append(" до ").append(f.format(new Date(t)));
        }
        return b.toString();
    }

    private static final class TooMany extends Exception {
        TooMany() {
            super("HTTP 429");
        }
    }

    // ------------------------------------------------------------------ головне

    /** Перекласти назви (викликати не з головного потоку). Повертає той самий список. */
    static List<Item> apply(Context c, List<Item> items) {
        if (items == null || items.isEmpty() || !on(c)) return items;
        String tl = L.titleLang();
        JSONObject cc = cache(c);
        List<Item> todo = new ArrayList<>();
        for (Item it : items) {
            if (it.kind != Item.VIDEO || !it.orig.isEmpty() || it.title.isEmpty()) continue;
            String have;
            synchronized (Translate.class) {
                have = cc.optString(KEY + tl + "|" + it.title, null);
            }
            if (have != null) set(it, have);
            else todo.add(it);
        }
        if (todo.isEmpty()) return items;
        // Перекладач визначає мову один раз на весь шматок тексту. Тому назви, вже українські, не надсилаємо,
        // а решту ділимо: латиниця окремо, кирилиця окремо, шматками по 12.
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
        int mode = mode(c);
        int[] stat = new int[4]; // онлайн, на телефоні, окремо, запитів в інтернет (не більше ONLINE_MAX за раз)
        for (List<Item> grp : java.util.Arrays.asList(lat, cyr)) {
            for (int from = 0; from < grp.size(); from += 12) {
                List<Item> part = grp.subList(from, Math.min(grp.size(), from + 12));
                List<String> src = new ArrayList<>();
                for (Item it : part) src.add(it.title.replace('\n', ' ').replace('\r', ' '));
                String[] got = new String[src.size()];
                // Версія 52 / 28: спершу на телефоні (без обмежень), в інтернет — лише те, що телефон не зміг.
                if (mode != 1) local(c, src, tl, got, stat);
                if (mode != 2 && stat[3] < ONLINE_MAX && pending(src, got)) online(c, src, tl, got, stat);
                for (int k = 0; k < part.size(); k++) {
                    if (got[k] == null) continue; // не вдалося — не запам'ятовуємо, наступного разу ще раз
                    Item it = part.get(k);
                    remember(cc, tl, it.title, got[k]);
                    set(it, got[k]);
                }
            }
        }
        int done = 0;
        for (Item it : todo) if (!it.orig.isEmpty()) done++;
        String rest = restInfo(c);
        Journal.add(c, "переклад назв: мова " + tl + ", латиницею " + lat.size() + ", кирилицею " + cyr.size() + ", запитів в інтернет " + stat[3]
                + ", вже українською " + ukr + ", перекладено " + done + " (онлайн " + stat[0] + ", на телефоні " + stat[1]
                + (stat[2] > 0 ? ", окремо " + stat[2] : "") + ")" + (rest.isEmpty() ? "" : ", відпочивають: " + rest));
        save(c);
        return items;
    }

    /** Перекласти рядки (субтитри, коментарі): спершу на телефоні, решту — онлайн. null у відповіді — не вдалося. */
    static String[] lines(Context c, List<String> src, String tl) {
        String[] got = new String[src.size()];
        int mode = mode(c);
        int[] stat = new int[4];
        try {
            if (mode != 1) local(c, src, tl, got, stat);
            if (mode != 2 && pending(src, got)) online(c, src, tl, got, stat);
        } catch (Throwable e) {
            Journal.add(c, "переклад рядків: " + e);
        }
        return got;
    }

    /** Скільки запитів в інтернет за один переклад списку: решта — наступного разу, щоб перекладач не блокував. */
    private static final int ONLINE_MAX = 10;

    /** Чи лишилось щось неперекладене. */
    private static boolean pending(List<String> src, String[] got) {
        for (int k = 0; k < src.size(); k++) if (got[k] == null) return true;
        return false;
    }

    /** Онлайн: Google, другий сервер Google, для латиниці — ще MyMemory. Лише для got[k] == null. */
    private static void online(Context c, List<String> all, String tl, String[] gotAll, int[] stat) {
        List<Integer> idx = new ArrayList<>();
        List<String> src = new ArrayList<>();
        for (int k = 0; k < all.size(); k++) {
            if (gotAll[k] == null) {
                idx.add(k);
                src.add(all.get(k));
            }
        }
        String[] got = new String[src.size()];
        onlinePart(c, src, tl, got, stat);
        for (int k = 0; k < src.size(); k++) if (got[k] != null) gotAll[idx.get(k)] = got[k];
    }

    private static void onlinePart(Context c, List<String> src, String tl, String[] got, int[] stat) {
        List<String> res = null;
        String used = null;
        for (String s : new String[]{"google", "google2"}) {
            if (resting(c, s) || stat[3] >= ONLINE_MAX) continue;
            try {
                stat[3]++;
                res = batch(s, src, tl);
                used = s;
                ok(c, s);
                break;
            } catch (TooMany e) {
                rest(c, s);
            } catch (Exception e) {
                Journal.add(c, "переклад назв: " + s + " " + e);
            }
        }
        int single = 0, mm = 0;
        for (int k = 0; k < src.size(); k++) {
            String tr = res == null ? null : res.get(k);
            boolean checked = false;
            // повернулось без змін (перекладач не впізнав мову в суміші) — ще раз окремо, тим самим сервісом
            if ((tr == null || same(tr, src.get(k))) && used != null && single < 12 && !resting(c, used) && stat[3] < ONLINE_MAX) {
                try {
                    stat[3]++;
                    tr = one(used, src.get(k), tl);
                    checked = true;
                    single++;
                    stat[2]++;
                } catch (TooMany e) {
                    rest(c, used);
                } catch (Exception ignored) { }
            }
            if ((tr == null || (same(tr, src.get(k)) && !checked)) && latin(src.get(k)) && mm < 5 && !resting(c, "mymemory")
                    && stat[3] < ONLINE_MAX) {
                try {
                    stat[3]++;
                    tr = myMemory(src.get(k), tl);
                    checked = true;
                    mm++;
                    stat[2]++;
                    ok(c, "mymemory");
                } catch (TooMany e) {
                    rest(c, "mymemory");
                } catch (Exception ignored) { }
            }
            if (tr == null || tr.trim().isEmpty()) continue;
            // без змін і не перевірено окремим запитом — не вважаємо перекладеним (спробуємо на телефоні чи пізніше)
            if (same(tr, src.get(k)) && !checked) continue;
            got[k] = tr;
            if (!same(tr, src.get(k))) stat[0]++;
        }
    }

    private static boolean same(String a, String b) {
        return a.trim().equalsIgnoreCase(b.trim());
    }

    // ------------------------------------------------------------------ онлайн-сервіси

    /** Кілька рядків одним запитом; кількість рядків має збігтися. */
    private static List<String> batch(String service, List<String> lines, String tl) throws Exception {
        StringBuilder b = new StringBuilder();
        for (String s : lines) {
            if (b.length() > 0) b.append('\n');
            b.append(s);
        }
        String out = "google2".equals(service) ? google2(b.toString(), tl) : google(b.toString(), tl);
        String[] parts = out.split("\n", -1);
        if (parts.length != lines.size()) throw new IllegalStateException("рядків " + parts.length + " замість " + lines.size());
        List<String> r = new ArrayList<>();
        for (String p : parts) r.add(p);
        return r;
    }

    private static String one(String service, String s, String tl) throws Exception {
        return ("google2".equals(service) ? google2(s, tl) : google(s, tl)).replace('\n', ' ');
    }

    private static String google(String text, String tl) throws Exception {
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
            if (code == 429) throw new TooMany();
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

    /** Другий сервер Google (той, що в розширенні браузера): свої обмеження, окремо від першого. */
    private static String google2(String text, String tl) throws Exception {
        HttpURLConnection c = (HttpURLConnection) new URL("https://clients5.google.com/translate_a/t?client=dict-chrome-ex&sl=auto&tl="
                + tl + "&q=" + URLEncoder.encode(text, "UTF-8")).openConnection();
        String resp;
        try {
            c.setConnectTimeout(10000);
            c.setReadTimeout(15000);
            c.setRequestProperty("User-Agent", NpDownloader.USER_AGENT);
            int code = c.getResponseCode();
            if (code == 429) throw new TooMany();
            if (code != 200) throw new IllegalStateException("translate2 HTTP " + code);
            try (InputStream in = c.getInputStream()) {
                resp = NpDownloader.read(in);
            }
        } finally {
            c.disconnect();
        }
        // відповідь: ["переклад"] або [["переклад","en"]] або {"sentences":[{"trans":"…"}]}
        String t = resp.trim();
        if (t.startsWith("{")) {
            JSONArray s = new JSONObject(t).optJSONArray("sentences");
            StringBuilder b = new StringBuilder();
            if (s != null) for (int k = 0; k < s.length(); k++) b.append(s.optJSONObject(k).optString("trans", ""));
            return b.toString();
        }
        JSONArray root = new JSONArray(t);
        Object first = root.opt(0);
        if (first instanceof JSONArray) return ((JSONArray) first).optString(0, "");
        return root.optString(0, "");
    }

    /** MyMemory: безкоштовно, без ключа, до кількох тисяч символів на день; лише окремі назви латиницею. */
    private static String myMemory(String text, String tl) throws Exception {
        HttpURLConnection c = (HttpURLConnection) new URL("https://api.mymemory.translated.net/get?q="
                + URLEncoder.encode(text, "UTF-8") + "&langpair=" + URLEncoder.encode("autodetect|" + tl, "UTF-8")).openConnection();
        String resp;
        try {
            c.setConnectTimeout(10000);
            c.setReadTimeout(15000);
            int code = c.getResponseCode();
            if (code == 429) throw new TooMany();
            if (code != 200) throw new IllegalStateException("mymemory HTTP " + code);
            try (InputStream in = c.getInputStream()) {
                resp = NpDownloader.read(in);
            }
        } finally {
            c.disconnect();
        }
        JSONObject o = new JSONObject(resp);
        int st = o.optInt("responseStatus", 200);
        if (st == 429 || st == 403) throw new TooMany();
        if (st != 200) throw new IllegalStateException("mymemory " + st);
        String tr = o.optJSONObject("responseData") == null ? "" : o.optJSONObject("responseData").optString("translatedText", "");
        if (tr.toUpperCase(Locale.ROOT).startsWith("MYMEMORY WARNING")) throw new TooMany();
        return tr;
    }

    // ------------------------------------------------------------------ на телефоні (Google ML Kit)

    private static final Map<String, Translator> translators = new HashMap<>();
    private static LanguageIdentifier langId;
    private static Set<String> haveModels;
    private static long haveAt;

    /** Код мови ML Kit для коду програми (uk, pl, en…) або null, якщо ML Kit цієї мови не знає. */
    static String mlLang(String tag) {
        try {
            return TranslateLanguage.fromLanguageTag(tag);
        } catch (Throwable e) {
            return null;
        }
    }

    /** Завантажені моделі (оновлюється не частіше ніж раз на хвилину). Не з головного потоку. */
    static synchronized Set<String> models() {
        if (haveModels != null && System.currentTimeMillis() - haveAt < 60_000) return haveModels;
        Set<String> out = new HashSet<>();
        try {
            Set<TranslateRemoteModel> s = Tasks.await(RemoteModelManager.getInstance().getDownloadedModels(TranslateRemoteModel.class),
                    20, TimeUnit.SECONDS);
            for (TranslateRemoteModel m : s) out.add(m.getLanguage());
        } catch (Throwable ignored) { }
        haveModels = out;
        haveAt = System.currentTimeMillis();
        return out;
    }

    /** Завантажити модель мови (близько 30 МБ). Не з головного потоку. null — гаразд, інакше пояснення. */
    static String download(Context c, String tag) {
        String ml = mlLang(tag);
        if (ml == null) return L.t("Цієї мови перекладач на телефоні не знає");
        try {
            Journal.add(c, "переклад назв: завантажую модель " + ml);
            Tasks.await(RemoteModelManager.getInstance().download(new TranslateRemoteModel.Builder(ml).build(),
                    new DownloadConditions.Builder().build()), 15, TimeUnit.MINUTES);
            synchronized (Translate.class) {
                haveModels = null;
            }
            Journal.add(c, "переклад назв: модель " + ml + " завантажено");
            return null;
        } catch (Throwable e) {
            Journal.add(c, "переклад назв: модель " + ml + " не завантажено: " + e);
            return L.t("Не вдалося завантажити. Потрібні інтернет і сервіси Google.");
        }
    }

    /** Видалити модель мови. Не з головного потоку. */
    static void delete(Context c, String tag) {
        String ml = mlLang(tag);
        if (ml == null || TranslateLanguage.ENGLISH.equals(ml)) return;
        try {
            Tasks.await(RemoteModelManager.getInstance().deleteDownloadedModel(new TranslateRemoteModel.Builder(ml).build()), 60, TimeUnit.SECONDS);
            synchronized (Translate.class) {
                haveModels = null;
                Translator t = null;
                for (String k : new ArrayList<>(translators.keySet())) {
                    if (k.startsWith(ml + ">") || k.endsWith(">" + ml)) {
                        t = translators.remove(k);
                        if (t != null) t.close();
                    }
                }
            }
            Journal.add(c, "переклад назв: модель " + ml + " видалено");
        } catch (Throwable e) {
            Journal.add(c, "переклад назв: модель " + ml + " не видалено: " + e);
        }
    }

    /** Модель мови назв: завантажити саму (лише через Wi-Fi), якщо перекладач на телефоні увімкнено, а моделі ще немає. */
    static void autoModel(Context ctx) {
        final Context c = ctx.getApplicationContext();
        if (!on(c) || mode(c) == 1) return;
        final String tl = L.titleLang();
        if (mlLang(tl) == null) return;
        // Версія 52 / 28: для української й білоруської — ще й російська (багато назв російською).
        final List<String> want = new ArrayList<>();
        want.add(tl);
        if ("uk".equals(tl) || "be".equals(tl)) want.add("ru");
        new Thread(() -> {
            for (String tag : want) {
                String ml = mlLang(tag);
                if (ml == null) continue;
                if (hasModel(tag)) {
                    Cfg.put(c, "trm_" + tag, true);
                    continue;
                }
                if (Cfg.p(c).getBoolean("trm_off_" + tag, false)) continue; // людина сама видалила — не завантажуємо знову
                try {
                    Journal.add(c, "переклад назв: сама завантажую модель " + ml + " (через Wi-Fi)");
                    Tasks.await(RemoteModelManager.getInstance().download(new TranslateRemoteModel.Builder(ml).build(),
                            new DownloadConditions.Builder().requireWifi().build()), 30, TimeUnit.MINUTES);
                    synchronized (Translate.class) {
                        haveModels = null;
                    }
                    Cfg.put(c, "trm_" + tag, true);
                    Journal.add(c, "переклад назв: модель " + ml + " завантажено");
                } catch (Throwable e) {
                    Journal.add(c, "переклад назв: модель " + ml + " поки не завантажено: " + e);
                }
            }
        }).start();
    }

    /** Чи є модель мови назв (тоді на телефоні можна перекладати). Не з головного потоку. */
    static boolean hasModel(String tag) {
        String ml = mlLang(tag);
        return ml != null && models().contains(ml);
    }

    /**
     * На телефоні: мова кожної назви визначається окремо. Латиниця, мову якої телефон не впізнав чи моделі якої
     * немає, перекладається як англійська (коротку назву з іменами він часто вважає іншою мовою).
     */
    private static void local(Context c, List<String> src, String tl, String[] got, int[] stat) {
        String tgt = mlLang(tl);
        if (tgt == null) return;
        Set<String> have = models();
        if (!have.contains(tgt)) return;
        int errors = 0;
        for (int k = 0; k < src.size(); k++) {
            if (got[k] != null) continue;
            String text = src.get(k);
            try {
                String lang = identify(text);
                String sl = "und".equals(lang) ? null : mlLang(lang);
                boolean lat = latin(text);
                if (lat && (sl == null || (!TranslateLanguage.ENGLISH.equals(sl) && !have.contains(sl)))) sl = TranslateLanguage.ENGLISH;
                if (sl == null) continue;
                if (sl.equals(tgt)) {
                    got[k] = text;
                    continue;
                }
                if (!TranslateLanguage.ENGLISH.equals(sl) && !have.contains(sl)) continue; // модель цієї мови не завантажено
                String tr = Tasks.await(translator(sl, tgt).translate(text), 20, TimeUnit.SECONDS);
                if (tr != null && !tr.trim().isEmpty()) {
                    got[k] = tr;
                    stat[1]++;
                }
            } catch (Throwable e) {
                if (errors++ == 0) Journal.add(c, "переклад назв на телефоні: " + e);
                if (errors > 5) return;
            }
        }
    }

    private static synchronized Translator translator(String sl, String tgt) throws Exception {
        String key = sl + ">" + tgt;
        Translator t = translators.get(key);
        if (t == null) {
            t = Translation.getClient(new TranslatorOptions.Builder().setSourceLanguage(sl).setTargetLanguage(tgt).build());
            // мовні моделі людина вже завантажила в налаштуваннях; англійська — частина перекладача
            Tasks.await(t.downloadModelIfNeeded(new DownloadConditions.Builder().build()), 5, TimeUnit.MINUTES);
            translators.put(key, t);
        }
        return t;
    }

    private static String identify(String text) throws Exception {
        LanguageIdentifier id;
        synchronized (Translate.class) {
            if (langId == null) langId = LanguageIdentification.getClient();
            id = langId;
        }
        return Tasks.await(id.identifyLanguage(text), 10, TimeUnit.SECONDS);
    }

    // ------------------------------------------------------------------ дрібниці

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
                cc.put(KEY + tl + "|" + title, tr);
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

    /** Смайлики з оригіналу, які перекладач загубив, дописуємо в кінець. */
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

    /** Мову змінено — старі переклади іншою мовою не заважають (ключ містить мову). */
    static void clear(Context c) {
        synchronized (Translate.class) {
            cache = new JSONObject();
            dirty = true;
        }
        save(c);
    }
}
