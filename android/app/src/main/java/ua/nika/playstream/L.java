package ua.nika.playstream;

import android.content.Context;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;

/**
 * Мова програми: українська, російська, польська, німецька, англійська.
 * Тексти пишуться в коді українською, переклади — у assets/lang.tsv (колонки: uk, ru, pl, de, en).
 * Якщо мови телефона немає серед цих п'яти — англійська.
 */
final class L {
    static final String[] CODES = {"", "uk", "ru", "pl", "de", "en"};
    static final String[] NAMES = {"Як у телефоні", "Українська", "Русский", "Polski", "Deutsch", "English"};
    static final String PREF = "lang";

    private static final String[] COLS = {"uk", "ru", "pl", "de", "en"};
    private static final Map<String, String[]> map = new HashMap<>();
    private static volatile String cur;
    /** Версія 49 / 25: мову вибрано в програмі (а не «Як у телефоні»). */
    private static volatile boolean explicit = false;
    private static boolean loaded = false;

    private L() { }

    /** Мова телефона, зведена до однієї з п'яти. */
    static String system() {
        String l = Locale.getDefault().getLanguage();
        if ("uk".equals(l) || "ru".equals(l) || "pl".equals(l) || "de".equals(l)) return l;
        return "en";
    }

    static synchronized void init(Context c) {
        String chosen = Cfg.p(c).getString(PREF, "");
        cur = chosen.isEmpty() ? system() : chosen;
        explicit = !chosen.isEmpty();
        Item.loadFlags(c);
        if (loaded) return;
        loaded = true;
        Web.applyProxy(c);
        try (BufferedReader r = new BufferedReader(new InputStreamReader(c.getAssets().open("lang.tsv"), StandardCharsets.UTF_8))) {
            String line;
            while ((line = r.readLine()) != null) {
                if (line.isEmpty() || line.startsWith("#")) continue;
                String[] p = line.split("\t", -1);
                if (p.length < 5) continue;
                for (int k = 0; k < p.length; k++) p[k] = p[k].replace("\\n", "\n").replace("\\t", "\t");
                map.put(p[0], p);
            }
        } catch (Exception e) {
            Journal.add(c, "мова: не прочитано lang.tsv " + e);
        }
    }

    /**
     * Версія 49 / 25: якою мовою перекладати назви роликів. Мову вибрано в програмі — нею. «Як у телефоні», а телефон
     * російською — українською (як у YouTube з українською мовою); інакше — мовою телефона.
     */
    static String titleLang() {
        String l = lang();
        return !explicit && "ru".equals(l) ? "uk" : l;
    }

    static String lang() {
        String l = cur;
        return l == null ? system() : l;
    }

    /** Переклад тексту (ключ — український текст). */
    static String t(String uk) {
        String l = lang();
        if ("uk".equals(l)) return uk;
        String[] p = map.get(uk);
        if (p == null) return uk;
        for (int k = 1; k < COLS.length; k++) {
            if (COLS[k].equals(l) && k < p.length && !p[k].isEmpty()) return p[k];
        }
        return p.length > 4 && !p[4].isEmpty() ? p[4] : uk;
    }

    static String[] all(String[] uk) {
        String[] out = new String[uk.length];
        for (int k = 0; k < uk.length; k++) out[k] = t(uk[k]);
        return out;
    }

    /** Мова і країна для пошуку на YouTube. */
    static String[] yt() {
        switch (lang()) {
            case "ru": return new String[]{"ru", "UA"};
            case "pl": return new String[]{"pl", "PL"};
            case "de": return new String[]{"de", "DE"};
            case "en": return new String[]{"en", "US"};
            default: return new String[]{"uk", "UA"};
        }
    }

    /** Мова для голосового пошуку. */
    static String speech() {
        switch (lang()) {
            case "ru": return "ru-RU";
            case "pl": return "pl-PL";
            case "de": return "de-DE";
            case "en": return "en-US";
            default: return "uk-UA";
        }
    }

    /** «5 елементів» з правильним закінченням. */
    static String count(int n) {
        String l = lang();
        int a = n % 100, b = n % 10;
        switch (l) {
            case "ru":
                if (a >= 11 && a <= 14) return n + " элементов";
                if (b == 1) return n + " элемент";
                if (b >= 2 && b <= 4) return n + " элемента";
                return n + " элементов";
            case "pl":
                if (n == 1) return "1 element";
                if (b >= 2 && b <= 4 && !(a >= 12 && a <= 14)) return n + " elementy";
                return n + " elementów";
            case "de": return n + (n == 1 ? " Eintrag" : " Einträge");
            case "en": return n + (n == 1 ? " item" : " items");
            default:
                if (a >= 11 && a <= 14) return n + " елементів";
                if (b == 1) return n + " елемент";
                if (b >= 2 && b <= 4) return n + " елементи";
                return n + " елементів";
        }
    }

    /** «15 тис. переглядів». */
    static String views(long n) {
        String l = lang();
        String[][] abbr = {
                {"тис.", "млн", "млрд"}, {"тыс.", "млн", "млрд"}, {"tys.", "mln", "mld"},
                {"Tsd.", "Mio.", "Mrd."}, {"K", "M", "B"}};
        int li = "ru".equals(l) ? 1 : "pl".equals(l) ? 2 : "de".equals(l) ? 3 : "en".equals(l) ? 4 : 0;
        String num;
        boolean small = n < 1000;
        if (small) num = String.valueOf(n);
        else {
            double v;
            int k;
            if (n < 1_000_000) { v = n / 1000.0; k = 0; }
            else if (n < 1_000_000_000L) { v = n / 1_000_000.0; k = 1; }
            else { v = n / 1_000_000_000.0; k = 2; }
            String d = v >= 100 ? String.valueOf((long) v) : String.format(java.util.Locale.US, "%.1f", v).replace(".0", "");
            if (li != 4) d = d.replace('.', ',');
            num = d + (li == 4 ? "" : " ") + abbr[li][k];
        }
        long a = n % 100, b = n % 10;
        switch (l) {
            case "ru": return num + " " + (!small || (a >= 11 && a <= 14) || b == 0 || b >= 5 ? "просмотров" : b == 1 ? "просмотр" : "просмотра");
            case "pl": return num + " " + (small && n == 1 ? "wyświetlenie" : small && b >= 2 && b <= 4 && !(a >= 12 && a <= 14) ? "wyświetlenia" : "wyświetleń");
            case "de": return num + " " + (small && n == 1 ? "Aufruf" : "Aufrufe");
            case "en": return num + " " + (small && n == 1 ? "view" : "views");
            default: return num + " " + (!small || (a >= 11 && a <= 14) || b == 0 || b >= 5 ? "переглядів" : b == 1 ? "перегляд" : "перегляди");
        }
    }

    private static final java.util.regex.Pattern AGO_EN = java.util.regex.Pattern
            .compile("(\\d+)\\s*(second|minute|hour|day|week|month|year)s?\\s+ago", java.util.regex.Pattern.CASE_INSENSITIVE);

    /** Версія 25: YouTube віддає дату англійською («5 hours ago»); показуємо її мовою програми. */
    static String translateAgo(String d) {
        if (d == null || "en".equals(lang())) return d;
        java.util.regex.Matcher m = AGO_EN.matcher(d);
        if (!m.find()) return d;
        long v;
        try {
            v = Long.parseLong(m.group(1));
        } catch (NumberFormatException e) {
            return d;
        }
        int u;
        switch (m.group(2).toLowerCase(java.util.Locale.ROOT)) {
            case "second":
            case "minute": u = 0; break;
            case "hour": u = 1; break;
            case "day": u = 2; break;
            case "week": u = 3; break;
            case "month": u = 4; break;
            default: u = 5;
        }
        return fmtAgo(Math.max(1, v), u);
    }

    /** «3 дн. тому» — скільки часу минуло від публікації. */
    static String ago(long ms) {
        long s = Math.max(0, (System.currentTimeMillis() - ms) / 1000);
        long v;
        int u;
        if (s < 3600) { v = Math.max(1, s / 60); u = 0; }
        else if (s < 86400) { v = s / 3600; u = 1; }
        else if (s < 7 * 86400) { v = s / 86400; u = 2; }
        else if (s < 30 * 86400) { v = s / (7 * 86400); u = 3; }
        else if (s < 365 * 86400) { v = s / (30 * 86400); u = 4; }
        else { v = s / (365 * 86400); u = 5; }
        return fmtAgo(v, u);
    }

    /** Версія 25: «5 год тому» мовою програми; u: 0 хв, 1 год, 2 дн., 3 тиж., 4 міс., 5 р. */
    static String fmtAgo(long v, int u) {
        switch (lang()) {
            case "ru": return v + " " + new String[]{"мин", "ч", "дн.", "нед.", "мес.", "г."}[u] + " назад";
            case "pl": return v + " " + new String[]{"min", "godz.", "dn.", "tyg.", "mies.", "r."}[u] + " temu";
            case "de": return "vor " + v + " " + new String[]{"Min.", "Std.", "T.", "Wo.", "Mon.", "J."}[u];
            case "en": return v + " " + new String[]{"min", "h", "d", "wk", "mo", "y"}[u] + " ago";
            default: return v + " " + new String[]{"хв", "год", "дн.", "тиж.", "міс.", "р."}[u] + " тому";
        }
    }
}
