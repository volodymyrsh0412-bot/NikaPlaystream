package ua.nika.playstream;

import android.content.Context;
import android.media.AudioAttributes;
import android.media.AudioFormat;
import android.media.AudioTrack;
import android.os.Handler;
import android.os.Looper;
import android.speech.tts.TextToSpeech;
import android.view.View;

/**
 * Відсотки голосом (оновлення, завантаження).
 * Коли програма на екрані, говорить скрінрідер; коли ні — синтезатор телефона.
 */
final class Announce {
    static final int[] STEPS = {0, 1, 5, 10, 20, 25};
    static volatile View view;
    private static int last = -100;
    private static TextToSpeech tts;
    private static boolean ttsReady = false;
    private static final Handler main = new Handler(Looper.getMainLooper());

    private Announce() { }

    static int step(Context c) { return Cfg.p(c).getInt("a_pct_step", 10); }
    /** 0 — лише відсотки, 1 — відсотки і сигнал, 2 — лише сигнал. */
    static int mode(Context c) { return Cfg.p(c).getInt("a_pct_mode", 0); }

    /** Не частіше, ніж раз на 1,5 с — інакше скрінрідер накопичує чергу і договорює відсотки вже після кінця. */
    private static long lastAt = 0;
    private static final long MIN_GAP_MS = 1500;

    static void reset() {
        last = -100;
        lastAt = 0;
    }

    static void percent(Context c, int pct) {
        int step = step(c);
        if (step <= 0 || pct < 0) return;
        if (pct < last) last = -100;
        if (pct < last + step && pct != 100) return;
        if (pct == 100 && last == 100) return;
        long now = android.os.SystemClock.uptimeMillis();
        if (pct != 100 && now - lastAt < MIN_GAP_MS) return;
        lastAt = now;
        last = pct == 100 ? 100 : pct - pct % step;
        int m = mode(c);
        if (m != 2) say(c, pct + " відсотків");
        if (m >= 1) beep(pct);
    }

    static void say(Context c, String text) {
        View v = view;
        if (v != null) {
            v.announceForAccessibility(text);
            return;
        }
        main.post(() -> {
            if (tts == null) {
                tts = new TextToSpeech(c.getApplicationContext(), status -> {
                    ttsReady = status == TextToSpeech.SUCCESS;
                    if (ttsReady) tts.speak(text, TextToSpeech.QUEUE_FLUSH, null, "pct");
                });
                return;
            }
            if (ttsReady) tts.speak(text, TextToSpeech.QUEUE_FLUSH, null, "pct");
        });
    }

    /** Короткий сигнал: чим більше відсотків, тим вищий. */
    static void beep(int pct) {
        try {
            int rate = 22050, ms = 70, n = rate * ms / 1000;
            double f = 350 + pct * 9.0;
            short[] d = new short[n];
            for (int i = 0; i < n; i++) {
                double fade = Math.min(1.0, Math.min(i, n - 1 - i) / (rate * 0.006));
                d[i] = (short) (Math.sin(2 * Math.PI * f * i / rate) * 9000 * fade);
            }
            AudioTrack t = new AudioTrack.Builder()
                    .setAudioAttributes(new AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ASSISTANCE_SONIFICATION)
                            .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION).build())
                    .setAudioFormat(new AudioFormat.Builder().setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                            .setSampleRate(rate).setChannelMask(AudioFormat.CHANNEL_OUT_MONO).build())
                    .setBufferSizeInBytes(n * 2).setTransferMode(AudioTrack.MODE_STATIC).build();
            t.write(d, 0, n);
            t.play();
            main.postDelayed(t::release, ms + 200);
        } catch (Exception ignored) { }
    }
}
