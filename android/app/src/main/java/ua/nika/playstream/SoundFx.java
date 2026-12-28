package ua.nika.playstream;

import android.content.Context;
import android.media.audiofx.BassBoost;
import android.media.audiofx.Equalizer;
import android.media.audiofx.LoudnessEnhancer;

/**
 * Версія 38 / 14: звук. Підсилення для тихого відео й музики (3, 6, 9, 12 дБ), готові режими еквалайзера
 * (музика, кіно, баси, рок, поп, класика, голос і книжки), ручні смуги й баси. Усе це вбудовані ефекти Android,
 * підключені до звуку програвача. На деяких телефонах ефектів немає: тоді програма про це каже й нічого не ламає.
 */
final class SoundFx {
    static final String K_GAIN = "fx_gain";
    static final String K_PRESET = "fx_preset";
    static final String K_BASS = "fx_bass";
    static final String K_BANDS = "fx_bands";

    static final int[] GAINS = {0, 3, 6, 9, 12};
    static final int[] BASS = {0, 250, 500, 750, 1000};
    static final String[] PRESETS = {"Без змін", "Музика", "Кіно", "Підсилені баси", "Рок", "Поп", "Класика", "Голос і книжки", "Свій"};
    static final int MANUAL = 8;

    /** Для кожного режиму: підсилення в дБ на частотах 60, 230, 910, 3600, 14000 Гц. */
    private static final double[] ANCHOR_HZ = {60, 230, 910, 3600, 14000};
    private static final double[][] CURVES = {
            {0, 0, 0, 0, 0},
            {3, 1, 0, 1, 3},
            {4, 1, 2, 3, 1},
            {7, 5, 1, 0, 0},
            {5, 3, -2, 3, 5},
            {-1, 2, 4, 2, -1},
            {3, 2, 0, 2, 3},
            {-4, 0, 4, 3, -2},
    };

    private static Equalizer eq;
    private static BassBoost bb;
    private static LoudnessEnhancer le;

    private SoundFx() { }

    static synchronized void attach(Context c, int session) {
        release();
        if (session <= 0) return;
        try { eq = new Equalizer(0, session); } catch (Throwable e) { eq = null; }
        try { bb = new BassBoost(0, session); } catch (Throwable e) { bb = null; }
        try { le = new LoudnessEnhancer(session); } catch (Throwable e) { le = null; }
        apply(c);
    }

    private static void release() {
        try { if (eq != null) eq.release(); } catch (Throwable ignored) { }
        try { if (bb != null) bb.release(); } catch (Throwable ignored) { }
        try { if (le != null) le.release(); } catch (Throwable ignored) { }
        eq = null;
        bb = null;
        le = null;
    }

    static synchronized boolean available() {
        return eq != null || le != null || bb != null;
    }

    static synchronized void apply(Context c) {
        int gain = Cfg.p(c).getInt(K_GAIN, 0);
        int preset = Cfg.p(c).getInt(K_PRESET, 0);
        int bass = Cfg.p(c).getInt(K_BASS, 0);
        if (le != null) {
            try {
                le.setTargetGain(gain * 100);
                le.setEnabled(gain > 0);
            } catch (Throwable ignored) { }
        }
        if (bb != null) {
            try {
                if (bb.getStrengthSupported()) bb.setStrength((short) bass);
                bb.setEnabled(bass > 0);
            } catch (Throwable ignored) { }
        }
        if (eq != null) {
            try {
                short n = eq.getNumberOfBands();
                short lo = eq.getBandLevelRange()[0], hi = eq.getBandLevelRange()[1];
                int[] manual = manual(c, n);
                for (short i = 0; i < n; i++) {
                    int mb;
                    if (preset == MANUAL) mb = manual[i];
                    else mb = (int) Math.round(curveDb(preset, eq.getCenterFreq(i) / 1000.0) * 100);
                    eq.setBandLevel(i, (short) Math.max(lo, Math.min(hi, mb)));
                }
                eq.setEnabled(preset != 0);
            } catch (Throwable ignored) { }
        }
    }

    private static double curveDb(int preset, double hz) {
        double[] c = CURVES[Math.max(0, Math.min(CURVES.length - 1, preset))];
        if (hz <= ANCHOR_HZ[0]) return c[0];
        for (int i = 1; i < ANCHOR_HZ.length; i++) {
            if (hz <= ANCHOR_HZ[i]) {
                double t = (Math.log(hz) - Math.log(ANCHOR_HZ[i - 1])) / (Math.log(ANCHOR_HZ[i]) - Math.log(ANCHOR_HZ[i - 1]));
                return c[i - 1] + (c[i] - c[i - 1]) * t;
            }
        }
        return c[c.length - 1];
    }

    private static int[] manual(Context c, int n) {
        int[] out = new int[n];
        String s = Cfg.p(c).getString(K_BANDS, "");
        if (!s.isEmpty()) {
            String[] p = s.split(",");
            for (int i = 0; i < n && i < p.length; i++) {
                try { out[i] = Integer.parseInt(p[i].trim()); } catch (Exception ignored) { }
            }
        }
        return out;
    }

    // ------------------------------------------------------------ для налаштувань

    static synchronized int bandCount() {
        try { return eq == null ? 0 : eq.getNumberOfBands(); } catch (Throwable e) { return 0; }
    }

    /** Рівні в децибелах, які можна вибрати для смуги, у межах телефона. */
    static synchronized int[] levelChoices() {
        int lo = -12, hi = 12;
        try {
            lo = Math.max(lo, eq.getBandLevelRange()[0] / 100);
            hi = Math.min(hi, eq.getBandLevelRange()[1] / 100);
        } catch (Throwable ignored) { }
        int cnt = (hi - lo) / 3 + 1;
        int[] out = new int[Math.max(cnt, 1)];
        for (int i = 0; i < out.length; i++) out[i] = lo + i * 3;
        return out;
    }

    /** Поточний рівень смуги в дБ (для режиму «Свій» — збережений, для готових — розрахований). */
    static synchronized int levelDb(Context c, int band) {
        try {
            return Math.round(eq.getBandLevel((short) band) / 100f);
        } catch (Throwable e) {
            return 0;
        }
    }

    static synchronized String bandName(Context c, int band) {
        String f;
        try {
            double hz = eq.getCenterFreq((short) band) / 1000.0;
            f = hz >= 1000 ? String.format(java.util.Locale.US, "%.1f ", hz / 1000).replace(".0 ", " ") + L.t("кГц")
                    : Math.round(hz) + " " + L.t("Гц");
        } catch (Throwable e) {
            f = String.valueOf(band + 1);
        }
        int db = levelDb(c, band);
        return f + ": " + (db > 0 ? "+" : "") + db + " " + L.t("дБ");
    }

    /** Зберегти рівень смуги: усі смуги переходять у режим «Свій» з теперішніх значень. */
    static synchronized void setBand(Context c, int band, int db) {
        int n = bandCount();
        if (n == 0) return;
        int[] cur = new int[n];
        for (int i = 0; i < n; i++) cur[i] = levelDb(c, i) * 100;
        cur[band] = db * 100;
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < n; i++) sb.append(i == 0 ? "" : ",").append(cur[i]);
        Cfg.p(c).edit().putString(K_BANDS, sb.toString()).putInt(K_PRESET, MANUAL).apply();
        apply(c);
    }

    static void reset(Context c) {
        Cfg.p(c).edit().remove(K_GAIN).remove(K_PRESET).remove(K_BASS).remove(K_BANDS).apply();
        apply(c);
    }

    static int gainIndex(Context c) {
        int g = Cfg.p(c).getInt(K_GAIN, 0);
        for (int i = 0; i < GAINS.length; i++) if (GAINS[i] == g) return i;
        return 0;
    }

    static int bassIndex(Context c) {
        int g = Cfg.p(c).getInt(K_BASS, 0);
        for (int i = 0; i < BASS.length; i++) if (BASS[i] == g) return i;
        return 0;
    }
}
