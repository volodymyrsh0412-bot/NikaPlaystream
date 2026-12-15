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
    /** Якість звуку для завантаження: 0, 1, 2. */
    static final String DL_AQ = "dl_aq";
    /** Відео для завантаження: формат mp4 або webm; якість play (як для перегляду), 144…1080, best. */
    static final String DL_VFMT = "dl_vfmt";
    static final String DL_VQ = "dl_vq";
    /** Крок перемотки, секунд. */
    static final String SEEK = "seek";

    static final String LAST_URL = "last_url";
    static final String LAST_TITLE = "last_title";
    static final String LAST_POS = "last_pos";

    private Cfg() { }

    static boolean batteryFree(Context c) {
        android.os.PowerManager pm = (android.os.PowerManager) c.getSystemService(Context.POWER_SERVICE);
        return pm == null || pm.isIgnoringBatteryOptimizations(c.getPackageName());
    }

    /** Вікно Android «Дозволити роботу без обмежень батареї». */
    static void askBatteryFree(android.app.Activity a) {
        try {
            a.startActivity(new android.content.Intent(android.provider.Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
                    android.net.Uri.parse("package:" + a.getPackageName())));
        } catch (Exception e) {
            try {
                a.startActivity(new android.content.Intent(android.provider.Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS));
            } catch (Exception ignored) { }
        }
    }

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
    /** Версія 13: перевірка підписок у хвилинах (найменше 15); 0 — не перевіряти. Стара настройка в годинах теж читається. */
    static final String SUB_MIN = "sub_min";
    /** Версія 17: сповіщення: 0 — зі звуком, 1 — без звуку, 2 — вимкнені. */
    static final String NOTIF_MODE = "notif_mode";
    /** Версія 23: Shorts по одному на весь екран (інакше — списком). */
    static final String SHORTS_ONE = "shorts_one";
    static boolean shortsOne(Context c) { return p(c).getBoolean(SHORTS_ONE, false); }
    /** Версія 30: «Назад» ставить на паузу: exit — тільки при виході з програвача чи на початок; always — завжди. */
    static final String BACK_PAUSE = "back_pause";
    static String backPause(Context c) { return p(c).getString(BACK_PAUSE, "exit"); }
    /** Версія 30: що вписано в поле пошуку вкладки Shorts. */
    static final String SHORTS_FIELD = "shorts_field";
    static String shortsField(Context c) { return p(c).getString(SHORTS_FIELD, ""); }
    /** Версія 26: що робити, коли Short закінчився (next / repeat), і тема Shorts. */
    static final String SHORTS_END = "shorts_end";
    static String shortsEnd(Context c) { return p(c).getString(SHORTS_END, "repeat"); }
    static final String SHORTS_SUBS = "shorts_subs";
    static boolean shortsFromSubs(Context c) { return p(c).getBoolean(SHORTS_SUBS, true); }
    static final String SHORTS_Q = "shorts_q";
    static String shortsQuery(Context c) {
        String q = p(c).getString(SHORTS_Q, "");
        return q == null || q.trim().isEmpty() ? "shorts українською" : q.trim();
    }
    /** Версія 25: відео внизу екрана (у вертикальному положенні). */
    static final String VIDEO_BOTTOM = "video_bottom";
    static boolean videoBottom(Context c) { return p(c).getBoolean(VIDEO_BOTTOM, false); }
    static int notifMode(Context c) { return p(c).getInt(NOTIF_MODE, 0); }
    static int subMinutes(Context c) {
        SharedPreferences s = p(c);
        if (s.contains(SUB_MIN)) return s.getInt(SUB_MIN, 180);
        return subHours(c) * 60;
    }
    static String dlFmt(Context c) { return p(c).getString(DL_FMT, "m4a"); }
    static int dlAq(Context c) { return p(c).getInt(DL_AQ, 2); }
    static String dlVfmt(Context c) { return p(c).getString(DL_VFMT, "mp4"); }
    static String dlVq(Context c) { return p(c).getString(DL_VQ, "play"); }
    static int seek(Context c) { return p(c).getInt(SEEK, 10); }
    /** Версія 8: на весь екран, коли телефон повернули боком. */
    static final String AUTO_ROTATE = "auto_rotate";
    static boolean autoRotate(Context c) { return p(c).getBoolean(AUTO_ROTATE, true); }
    /** Версія 8: через скільки секунд ховати кнопки на весь екран (0 — не ховати). */
    static final String HIDE_DELAY = "hide_delay";
    static int hideDelay(Context c) { return p(c).getInt(HIDE_DELAY, 5); }
    /** Версія 10: кнопки керування для скрінрідера: 0 — автоматично, 1 — показувати, 2 — ховати. */
    static final String CTL_READER = "ctl_reader";
    static int ctlReader(Context c) { return p(c).getInt(CTL_READER, 0); }

    static void put(Context c, String k, String v) { p(c).edit().putString(k, v).apply(); }
    static void put(Context c, String k, int v) { p(c).edit().putInt(k, v).apply(); }
    static void put(Context c, String k, boolean v) { p(c).edit().putBoolean(k, v).apply(); }
    static void put(Context c, String k, float v) { p(c).edit().putFloat(k, v).apply(); }
    static void put(Context c, String k, long v) { p(c).edit().putLong(k, v).apply(); }
}
