package ua.nika.playstream;

import android.content.Context;
import android.net.wifi.WifiManager;
import android.os.PowerManager;

/**
 * Версія 43 / 19: зв'язок при заблокованому екрані. Поки музика грає, вантажиться або програма чекає на інтернет,
 * телефон не засинає (тоді не вимикаються мобільні дані) і Wi-Fi лишається ввімкненим. На паузі й у кінці — відпускаємо.
 */
final class NetKeep {
    private static PowerManager.WakeLock wake;
    private static WifiManager.WifiLock wifi;
    private static boolean held = false;

    private NetKeep() { }

    static synchronized void set(Context c, boolean on, String why) {
        if (c == null || on == held) return;
        Context a = c.getApplicationContext();
        try {
            if (on) {
                if (wake == null) {
                    PowerManager pm = (PowerManager) a.getSystemService(Context.POWER_SERVICE);
                    if (pm != null) {
                        wake = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "NikaPlayer:net");
                        wake.setReferenceCounted(false);
                    }
                }
                if (wifi == null) {
                    WifiManager wm = (WifiManager) a.getSystemService(Context.WIFI_SERVICE);
                    if (wm != null) {
                        wifi = newWifiLock(wm);
                        wifi.setReferenceCounted(false);
                    }
                }
                // не довше 6 годин поспіль, щоб забуте блокування не посадило батарею
                if (wake != null) wake.acquire(6L * 60 * 60 * 1000);
                if (wifi != null) wifi.acquire();
            } else {
                if (wake != null && wake.isHeld()) wake.release();
                if (wifi != null && wifi.isHeld()) wifi.release();
            }
            held = on;
            Journal.add(a, (on ? "тримаю зв'язок (Wi-Fi і мобільні дані): " : "відпускаю зв'язок: ") + why);
        } catch (RuntimeException e) {
            Journal.add(a, "зв'язок: не вдалося " + (on ? "утримати" : "відпустити") + " — " + e);
        }
    }

    @SuppressWarnings("deprecation")
    private static WifiManager.WifiLock newWifiLock(WifiManager wm) {
        return wm.createWifiLock(WifiManager.WIFI_MODE_FULL_HIGH_PERF, "NikaPlayer:net");
    }
}
