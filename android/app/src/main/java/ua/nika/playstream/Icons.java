package ua.nika.playstream;

import android.content.ComponentName;
import android.content.Context;
import android.content.pm.PackageManager;

/** Версія 47 / 23: значок програми на екрані телефона (кілька варіантів через activity-alias). */
final class Icons {
    static final String[] KEYS = {"Default", "Ua", "Flag", "Forest", "Night"};
    static final String[] NAMES = {"Звичайний", "Україна: тризуб", "Прапор України", "Ліс", "Ніч"};

    private Icons() { }

    static int index(Context c) {
        int i = Cfg.p(c).getInt("app_icon", 0);
        return i < 0 || i >= KEYS.length ? 0 : i;
    }

    static void set(Context c, int idx) {
        PackageManager pm = c.getPackageManager();
        try {
            // спершу вмикаємо новий, потім вимикаємо інші — щоб значок не зникав зовсім
            pm.setComponentEnabledSetting(new ComponentName(c, "ua.nika.playstream.Icon" + KEYS[idx]),
                    PackageManager.COMPONENT_ENABLED_STATE_ENABLED, PackageManager.DONT_KILL_APP);
            for (int k = 0; k < KEYS.length; k++) {
                if (k == idx) continue;
                pm.setComponentEnabledSetting(new ComponentName(c, "ua.nika.playstream.Icon" + KEYS[k]),
                        PackageManager.COMPONENT_ENABLED_STATE_DISABLED, PackageManager.DONT_KILL_APP);
            }
            Cfg.p(c).edit().putInt("app_icon", idx).apply();
            Journal.add(c, "значок програми: " + KEYS[idx]);
        } catch (RuntimeException e) {
            Journal.add(c, "значок програми: " + e);
        }
    }
}
