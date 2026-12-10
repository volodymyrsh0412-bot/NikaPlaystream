package ua.nika.playstream;

import android.content.Context;
import android.content.SharedPreferences;

/** Налаштування Ніки Плейстрім. */
final class Cfg {
    static final String PREFS = "playstream";

    /** Режим: "audio", "video" або "" (ще не вибрано). */
    static final String MODE = "mode";
    static final String MODE_ALWAYS = "mode_always";
    /** Якість відео: auto, 144, 240, 360, 480, 720, 1080, save. */
    static final String VQ = "vq";
    /** Якість звуку: 0 низька, 1 середня, 2 висока. */
    static final String AQ = "aq";
    static final String SPEED = "speed";
    static final String RESUME = "resume";
    /** Після кінця ролика: next, repeat, stop. */
    static final String END = "end";
    static final String REPEAT = "repeat";
    static final String PIP_AUTO = "pip_auto";
    /** Перевірка підписок, годин; 0 — не перевіряти. */
    static final String SUB_HOURS = "sub_hours";
    /** Формат звуку для завантаження: m4a, opus, mp3. */
    static final String DL_FMT = "dl_fmt";

    static final String LAST_URL = "last_url";
    static final String LAST_TITLE = "last_title";
    static final String LAST_POS = "last_pos";

    private Cfg() { }

    static SharedPreferences p(Context c) {
        return c.getApplicationContext().getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    static String mode(Context c) { return p(c).getString(MODE, ""); }
    static boolean audio(Context c) { return !"video".equals(mode(c)); }
    static boolean modeAlways(Context c) { return p(c).getBoolean(MODE_ALWAYS, false); }
    static String vq(Context c) { return p(c).getString(VQ, "auto"); }
    static int aq(Context c) { return p(c).getInt(AQ, 1); }
    static float speed(Context c) { return p(c).getFloat(SPEED, 1f); }
    static boolean resume(Context c) { return p(c).getBoolean(RESUME, true); }
    static String end(Context c) { return p(c).getString(END, "next"); }
    static boolean repeat(Context c) { return p(c).getBoolean(REPEAT, false); }
    static boolean pipAuto(Context c) { return p(c).getBoolean(PIP_AUTO, false); }
    static int subHours(Context c) { return p(c).getInt(SUB_HOURS, 3); }
    static String dlFmt(Context c) { return p(c).getString(DL_FMT, "m4a"); }

    static void put(Context c, String k, String v) { p(c).edit().putString(k, v).apply(); }
    static void put(Context c, String k, int v) { p(c).edit().putInt(k, v).apply(); }
    static void put(Context c, String k, boolean v) { p(c).edit().putBoolean(k, v).apply(); }
    static void put(Context c, String k, float v) { p(c).edit().putFloat(k, v).apply(); }
    static void put(Context c, String k, long v) { p(c).edit().putLong(k, v).apply(); }
}
