package ua.nika.playstream;

import android.content.Context;
import android.provider.Settings;

/**
 * Версія 11: програма працює тільки коли ввімкнена Ніка (або Ніка SmartKey). Перевіряється системний список увімкнених служб
 * спеціальних можливостей. Перевірку для тестів можна вимкнути в режимі розробника (7 натискань на текст у «Про програму»).
 */
final class NikaGuard {
    static final String NEED = "need_nika";
    static final String DEV = "dev_mode";

    private NikaGuard() { }

    /** Чи треба перевіряти (за замовчуванням так). */
    static boolean enabled(Context c) {
        return Cfg.p(c).getBoolean(NEED, true);
    }

    /** Версія 36: чи можна грати: Ніка ввімкнена, або є ключ, або перевірку вимкнено (режим розробника). */
    static boolean allowed(Context c) {
        return !enabled(c) || nikaOn(c) || Activation.active(c);
    }

    /** Чи серед увімкнених служб спеціальних можливостей є Ніка (ua.nika.app) або Ніка SmartKey. */
    static boolean nikaOn(Context c) {
        try {
            if (Settings.Secure.getInt(c.getContentResolver(), Settings.Secure.ACCESSIBILITY_ENABLED, 0) != 1) return false;
            String s = Settings.Secure.getString(c.getContentResolver(), Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES);
            if (s == null || s.isEmpty()) return false;
            for (String part : s.split(":")) {
                String p = part.trim().toLowerCase(java.util.Locale.ROOT);
                if (p.startsWith("ua.nika.app/") || p.startsWith("ua.nika.smartkey/") || p.startsWith("ua.nika.smartkey.lite/")) return true;
            }
        } catch (Exception ignored) { }
        return false;
    }
}
