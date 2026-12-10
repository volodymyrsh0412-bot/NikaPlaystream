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
        if (loaded) return;
        loaded = true;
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
}
