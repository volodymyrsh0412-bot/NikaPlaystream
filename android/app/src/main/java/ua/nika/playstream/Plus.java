package ua.nika.playstream;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.speech.tts.TextToSpeech;
import android.speech.tts.UtteranceProgressListener;

import androidx.media3.common.Player;
import androidx.media3.exoplayer.ExoPlayer;

import org.schabi.newpipe.extractor.stream.StreamInfo;
import org.schabi.newpipe.extractor.stream.StreamSegment;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Додаткове для програвача: таймер сну, пропуск реклами блогерів і тиші, гучність програми, плавний перехід,
 * швидкість для каналу, розділи, субтитри на екрані та вголос.
 */
final class Plus {
    static final String SB = "sb_on", SB_KINDS = "sb_kinds", SB_SAY = "sb_say", SILENCE = "skip_silence", FADE = "fade_s",
            VOLUME = "app_volume", MUSIC_1X = "music_1x", CUE_MODE = "cue_mode", HIST_PAUSE = "hist_pause";
    static final boolean MUSIC = BuildConfig.APPLICATION_ID.endsWith(".playmusic");

    static final ExecutorService bg = Executors.newFixedThreadPool(3);
    private static final Handler main = new Handler(Looper.getMainLooper());

    /** Інкогніто: до закриття програми нічого не запам'ятовується (і журнал мовчить). */
    static volatile boolean incog = false;

    static volatile Item item;
    static volatile StreamInfo info;
    static volatile List<Web.Seg> segs = Collections.emptyList();
    static volatile long highlight = -1;
    static volatile List<Cues.Cue> chapters = Collections.emptyList();
    static volatile Web.Seg lastSkip;
    private static volatile boolean isMusic = false;
    private static boolean fadeIn = false;

    private Plus() { }

    static boolean noHistory(Context c) {
        return incog || Cfg.p(c).getBoolean(HIST_PAUSE, false);
    }

    // ---------- Новий ролик ----------

    /** Викликає Engine у головному потоці, коли ролик готовий грати. s — null для файлів і запасних джерел. */
    static void onLoaded(Context c, Item it, StreamInfo s, long startMs) {
        boolean same = item != null && it != null && PosMem.key(item).equals(PosMem.key(it));
        item = it;
        info = s;
        if (!same) {
            segs = Collections.emptyList();
            highlight = -1;
            lastSkip = null;
            chapters = Collections.emptyList();
            stopSpeech();
            cues = Collections.emptyList();
            cueAt = -1;
        }
        fadeIn = startMs < 1000;
        String cat = "";
        try {
            cat = s == null || s.getCategory() == null ? "" : s.getCategory();
        } catch (Throwable ignored) { }
        isMusic = it != null && (s != null ? "Music".equalsIgnoreCase(cat) && it.dur > 0 && it.dur <= 900 : false);
        if (!same) {
            final long dur = it == null || it.dur <= 0 ? 0 : it.dur * 1000;
            chapters = chaptersOf(s, dur);
            final String id = it == null || !Yt.isYoutube(it.url) ? "" : Item.videoId(it.url);
            if (!id.isEmpty() && !it.cut && Cfg.p(c).getBoolean(SB, true)) {
                final List<String> kinds = kinds(c);
                bg.execute(() -> {
                    try {
                        List<Web.Seg> l = Web.segments(id, kinds, dur);
                        List<Web.Seg> skip = new ArrayList<>();
                        long hi = -1;
                        for (Web.Seg g : l) {
                            if ("poi_highlight".equals(g.kind)) hi = g.a;
                            else skip.add(g);
                        }
                        if (item != it) return;
                        segs = skip;
                        highlight = hi;
                        if (!l.isEmpty()) Journal.add(c, "SponsorBlock: шматків " + skip.size() + (hi >= 0 ? ", є найцікавіший момент" : ""));
                        kick();
                    } catch (Exception e) {
                        Journal.add(c, "SponsorBlock: " + e);
                    }
                });
            }
            if (!id.isEmpty() && cueMode(c) > 0) loadCues(c, null);
        }
        kick();
    }

    static List<Cues.Cue> chaptersOf(StreamInfo s, long durMs) {
        List<Cues.Cue> out = new ArrayList<>();
        if (s == null) return out;
        try {
            if (s.getStreamSegments() != null) {
                for (StreamSegment g : s.getStreamSegments()) {
                    out.add(new Cues.Cue(g.getStartTimeSeconds() * 1000L, 0, g.getTitle() == null ? "" : g.getTitle()));
                }
            }
            if (out.size() < 2) out = Feed.chaptersFrom(s.getDescription() == null ? "" : s.getDescription().content(), durMs);
            Feed.ends(out, durMs);
        } catch (Throwable ignored) { }
        return out;
    }

    static List<String> kinds(Context c) {
        List<String> l = new ArrayList<>();
        String v = Cfg.p(c).getString(SB_KINDS, MUSIC ? "sponsor,selfpromo,interaction,music_offtopic" : "sponsor,selfpromo,interaction");
        for (String s : v.split(",")) if (!s.trim().isEmpty()) l.add(s.trim());
        return l;
    }

    // ---------- Швидкість ----------

    static float speed(Context c) {
        Item it = Engine.current();
        if (musicNow(c)) return 1f;
        String k = Feed.channelKey(it);
        if (!k.isEmpty()) {
            String v = Feed.map(c, Feed.CH_SPEED).get(k);
            if (v != null) {
                try {
                    // значення: «швидкість|назва каналу»
                    return Float.parseFloat(v.split("\\|")[0]);
                } catch (NumberFormatException ignored) { }
            }
        }
        return Cfg.speed(c);
    }

    /** Грає пісня, і в налаштуваннях сказано музику не прискорювати. */
    static boolean musicNow(Context c) {
        return Cfg.p(c).getBoolean(MUSIC_1X, !MUSIC) && isMusic && item == Engine.current();
    }

    // ---------- Гучність: своя для програми, таймер сну, плавний перехід, читання субтитрів ----------

    private static float sleepMul = 1f, fadeMul = 1f, duck = 1f, lastVol = -1f;

    static int volume(Context c) {
        return Math.max(0, Math.min(100, Cfg.p(c).getInt(VOLUME, 100)));
    }

    static void applyVolume(Context c) {
        ExoPlayer p = Engine.raw();
        if (p == null) return;
        float v = Engine.muted() ? 0f : volume(c) / 100f * sleepMul * fadeMul * duck;
        v = Math.max(0f, Math.min(1f, v));
        if (Math.abs(v - lastVol) < 0.005f && Math.abs(p.getVolume() - v) < 0.005f) return;
        lastVol = v;
        p.setVolume(v);
    }

    // ---------- Таймер сну ----------

    private static long sleepAt = 0;
    static volatile boolean sleepEnd = false;

    /** minutes: 0 — вимкнути, -1 — після цього ролика. */
    static void sleep(Context c, int minutes) {
        sleepAt = minutes > 0 ? SystemClock.elapsedRealtime() + minutes * 60_000L : 0;
        sleepEnd = minutes < 0;
        sleepMul = 1f;
        applyVolume(c);
        Engine.applySettings(c);
        kick();
        Journal.add(c, "таймер сну: " + (minutes < 0 ? "після ролика" : minutes + " хв"));
    }

    /** Людина знову натиснула «Грати»: прострочений, поки була пауза, таймер більше не діє. */
    static void resumed() {
        if (sleepAt > 0 && SystemClock.elapsedRealtime() > sleepAt) {
            sleepAt = 0;
            sleepMul = 1f;
        }
        kick();
    }

    static String sleepText() {
        if (sleepEnd) return L.t("після цього ролика");
        if (sleepAt <= 0) return L.t("вимкнено");
        long m = (sleepAt - SystemClock.elapsedRealtime() + 59_000) / 60_000;
        return L.t("лишилося") + " " + Math.max(1, m) + " " + L.t("хв");
    }

    static boolean sleepOn() {
        return sleepEnd || sleepAt > 0;
    }

    /** Ролик закінчився, а таймер «після цього ролика»: true — далі не грати. */
    static boolean sleepNow(Context c) {
        if (!sleepEnd) return false;
        sleepEnd = false;
        Engine.applySettings(c);
        Journal.add(c, "таймер сну: ролик закінчився");
        return true;
    }

    // ---------- Цикл, поки щось грає ----------

    private static boolean running = false;

    /** Щось змінилося: запустити стеження, якщо є за чим. */
    static void kick() {
        main.post(() -> {
            if (running) return;
            running = true;
            tick();
        });
    }

    private static final Runnable loop = Plus::tick;

    private static void tick() {
        ExoPlayer p = Engine.raw();
        Context c = Engine.ctx();
        if (p == null || c == null || !p.getPlayWhenReady() || p.getPlaybackState() == Player.STATE_ENDED
                || p.getPlaybackState() == Player.STATE_IDLE) {
            running = false;
            pauseSpeech();
            return;
        }
        long now = SystemClock.elapsedRealtime();
        if (sleepAt > 0) {
            long left = sleepAt - now;
            if (left <= 0) {
                sleepAt = 0;
                sleepMul = 1f;
                running = false;
                Engine.sleepPause();
                pauseSpeech();
                applyVolume(c);
                Journal.add(c, "таймер сну: пауза");
                return;
            }
            sleepMul = left < 20_000 ? Math.max(0.05f, left / 20_000f) : 1f;
        }
        long pos = p.getCurrentPosition(), dur = Engine.durMs();
        boolean live = p.isCurrentMediaItemLive();
        int fade = live || Engine.shortsMode ? 0 : Cfg.p(c).getInt(FADE, 0) * 1000;
        if (fade > 0 && dur > fade * 4L) {
            float m = 1f;
            if (dur - pos < fade) m = (dur - pos) / (float) fade;
            if (fadeIn && pos < fade) m = Math.min(m, pos / (float) fade);
            else fadeIn = false;
            fadeMul = Math.max(0.03f, Math.min(1f, m));
        } else {
            fadeMul = 1f;
        }
        skipTick(c, p, pos, dur);
        cueTick(c, pos, p.isPlaying(), p.getPlaybackParameters().speed);
        applyVolume(c);
        boolean busy = sleepAt > 0 || fade > 0 || !segs.isEmpty() || !cues.isEmpty();
        if (!busy) {
            running = false;
            return;
        }
        main.removeCallbacks(loop);
        main.postDelayed(loop, fadeMul < 1f ? 120 : 300);
    }

    private static void skipTick(Context c, ExoPlayer p, long pos, long dur) {
        if (item == null || item != Engine.current() || !p.isPlaying()) return;
        for (Web.Seg g : segs) {
            // Лише коли відтворення саме дійшло до шматка: якщо людина перемотала в його середину, хай слухає.
            if (g.off || pos < g.a || pos > g.a + (g.a < 1500 ? 15000 : 2500) || pos > g.b - 700) continue;
            long to = dur > 0 ? Math.min(g.b, Math.max(0, dur - 300)) : g.b;
            if (to <= pos) continue;
            p.seekTo(to);
            lastSkip = g;
            Journal.add(c, "пропущено " + g.kind + " " + TimeBar.fmt(g.a) + "–" + TimeBar.fmt(g.b));
            if (Cfg.p(c).getBoolean(SB_SAY, true)) {
                Engine.say(L.t("Пропущено: ") + Web.kindName(g.kind) + ", " + Item.spoken((to - g.a + 500) / 1000));
            }
            return;
        }
    }

    /** Повернутися до щойно пропущеного і більше його не пропускати. */
    static boolean unskip(Context c) {
        Web.Seg g = lastSkip;
        if (g == null) return false;
        g.off = true;
        lastSkip = null;
        Engine.seekToMs(g.a);
        return true;
    }

    // ---------- Розділи ----------

    static int chapterAt(long pos) {
        int r = -1;
        List<Cues.Cue> l = chapters;
        for (int k = 0; k < l.size(); k++) if (l.get(k).a <= pos + 300) r = k;
        return r;
    }

    static String chapterName() {
        if (item == null || item != Engine.current()) return "";
        int k = chapterAt(Engine.posMs());
        return k < 0 ? "" : chapters.get(k).text;
    }

    static void chapterStep(int dir) {
        List<Cues.Cue> l = chapters;
        if (l.isEmpty() || item != Engine.current()) {
            Engine.say(L.t("У цього ролика немає розділів"));
            return;
        }
        int k = chapterAt(Engine.posMs());
        // «Назад» усередині розділу — на його початок, а вже потім на попередній.
        if (dir < 0 && k >= 0 && Engine.posMs() - l.get(k).a > 4000) k++;
        k += dir;
        if (k < 0) k = 0;
        if (k >= l.size()) {
            Engine.say(L.t("Це останній розділ"));
            return;
        }
        Engine.seekToMs(l.get(k).a);
        Engine.say(l.get(k).text);
    }

    // ---------- Субтитри під час перегляду ----------

    /** 0 — вимкнено, 1 — на екрані, 2 — читати вголос (перекладом), 3 — і те, і те. */
    static int cueMode(Context c) {
        return Math.max(0, Math.min(3, Cfg.p(c).getInt(CUE_MODE, 0)));
    }

    static volatile List<Cues.Cue> cues = Collections.emptyList();
    private static int cueAt = -1;
    private static volatile boolean speakCues = false;
    private static volatile int cueJob = 0;

    static void cuesOff(Context c) {
        cueJob++;
        cues = Collections.emptyList();
        cueAt = -1;
        duck = 1f;
        stopSpeech();
        showCue("");
        applyVolume(c);
    }

    /** Отримати субтитри поточного ролика й перекладати їх наперед. tell — повідомити людині, чим скінчилося. */
    static void loadCues(Context c, Runnable1 tell) {
        final Item it = item;
        final StreamInfo s0 = info;
        final int job = ++cueJob;
        final int mode = cueMode(c);
        if (it == null || mode == 0) return;
        if (it.cut) {
            if (tell != null) tell.run(L.t("З цього файла вирізано рекламу, тому час не збігається."));
            return;
        }
        bg.execute(() -> {
            try {
                Yt.init(c);
                StreamInfo s = s0 != null ? s0 : Yt.stream(it.url);
                List<Cues.Track> tr = Cues.tracks(c, s, Item.videoId(it.url));
                String tl = L.titleLang();
                Cues.Track t = Cues.best(tr, tl);
                if (t == null) {
                    if (tell != null) tell.run(L.t("У цього ролика немає субтитрів"));
                    return;
                }
                boolean own = t.lang.toLowerCase(Locale.ROOT).startsWith(tl);
                String spoken = Cues.spoken(tr);
                List<Cues.Cue> l = Cues.merge(Cues.load(c, t, Item.videoId(it.url)));
                if (job != cueJob || item != it) return;
                // Ролик і так мовою людини — вголос не читаємо, лише на екрані.
                speakCues = mode >= 2 && !(own && (t.auto || spoken.equals(tl)));
                cueAt = -1;
                cues = l;
                kick();
                if (tell != null) tell.run(L.t("Субтитри увімкнено") + ": " + t.title());
                Journal.add(c, "субтитри: " + t.lang + (t.auto ? " авто" : "") + ", рядків " + l.size() + (speakCues ? ", вголос" : ""));
                if (!own) translateAhead(c, l, tl, job);
            } catch (Throwable e) {
                Journal.add(c, "субтитри: " + e);
                if (tell != null) tell.run(e.getMessage() != null && e instanceof java.io.IOException ? e.getMessage() : Yt.why(e));
            }
        });
    }

    interface Runnable1 {
        void run(String text);
    }

    /** Перекладаємо шматками з того місця, де людина слухає. */
    private static void translateAhead(Context c, List<Cues.Cue> l, String tl, int job) {
        int done = 0;
        while (job == cueJob) {
            int from = 0;
            long pos = posAny;
            while (from < l.size() && (l.get(from).b < pos - 2000 || l.get(from).tr != null)) from++;
            if (from >= l.size()) return;
            List<Cues.Cue> part = new ArrayList<>();
            for (int k = from; k < l.size() && part.size() < 10; k++) if (l.get(k).tr == null) part.add(l.get(k));
            List<String> src = new ArrayList<>();
            for (Cues.Cue x : part) src.add(x.text);
            String[] got = Translate.lines(c, src, tl);
            int ok = 0;
            for (int k = 0; k < part.size(); k++) {
                part.get(k).tr = got[k] == null ? part.get(k).text : got[k];
                if (got[k] != null) ok++;
            }
            done += ok;
            if (ok == 0 && done == 0) {
                Engine.say(L.t("Перекласти субтитри не вдалося. Завантажте мову ролика: Налаштування, Мова і переклад, Перекладач на телефоні."));
                return;
            }
        }
    }

    private static volatile long posAny = 0;

    private static void cueTick(Context c, long pos, boolean playing, float speed) {
        posAny = pos;
        List<Cues.Cue> l = cues;
        if (l.isEmpty()) return;
        int at = -1;
        // Шукаємо поруч із попереднім, а після перемотки — спочатку.
        int from = cueAt >= 0 && cueAt < l.size() && l.get(cueAt).a <= pos ? cueAt : 0;
        for (int k = from; k < l.size() && l.get(k).a <= pos; k++) at = k;
        if (at >= 0 && pos > l.get(at).b + 1200) at = -2 - at;
        if (at == cueAt) return;
        boolean jump = at >= 0 && cueAt >= 0 && Math.abs(at - cueAt) > 2;
        cueAt = at;
        int mode = cueMode(c);
        if (at < 0) {
            showCue("");
            return;
        }
        Cues.Cue x = l.get(at);
        String text = x.tr == null ? x.text : x.tr;
        if (mode == 1 || mode == 3) showCue(text);
        if (speakCues && playing && x.tr != null) {
            long room = (at + 1 < l.size() ? l.get(at + 1).a : x.b + 2000) - pos;
            speak(c, text, Math.max(600, (long) (room / Math.max(0.25f, speed))), jump);
        }
    }

    private static void showCue(String t) {
        Engine.Ui u = Engine.ui;
        if (u != null) main.post(() -> u.cue(t));
    }

    // Голос: окремо від скрінрідера, щоб не заважати йому читати кнопки.
    private static TextToSpeech tts;
    private static boolean ttsReady = false;
    private static final java.util.concurrent.atomic.AtomicInteger said = new java.util.concurrent.atomic.AtomicInteger();

    private static void speak(Context c, String text, long roomMs, boolean flush) {
        if (tts == null) {
            tts = new TextToSpeech(c.getApplicationContext(), st -> main.post(() -> {
                ttsReady = st == TextToSpeech.SUCCESS;
                if (!ttsReady) return;
                try {
                    if (tts.setLanguage(Locale.forLanguageTag(L.titleLang())) < 0) {
                        Engine.say(L.t("Синтезатор телефона не знає цієї мови"));
                    }
                    tts.setOnUtteranceProgressListener(new UtteranceProgressListener() {
                        @Override
                        public void onStart(String id) { }

                        @Override
                        public void onDone(String id) { over(); }

                        @Override
                        public void onError(String id) { over(); }

                        @Override
                        public void onStop(String id, boolean interrupted) { over(); }
                    });
                } catch (Exception ignored) { }
            }));
            return;
        }
        if (!ttsReady) return;
        // Не встигає — говорити швидше: звичайний голос вимовляє близько 14 знаків за секунду.
        float rate = Math.max(1f, Math.min(2.2f, text.length() * 1000f / roomMs / 14f));
        tts.setSpeechRate(rate);
        boolean late = said.get() >= 2;
        duck = 0.35f;
        said.incrementAndGet();
        if (tts.speak(text, flush || late ? TextToSpeech.QUEUE_FLUSH : TextToSpeech.QUEUE_ADD, null, "cue") != TextToSpeech.SUCCESS) over();
    }

    private static void over() {
        if (said.decrementAndGet() > 0) return;
        said.set(0);
        main.post(() -> {
            if (said.get() > 0) return;
            duck = 1f;
            Context c = Engine.ctx();
            if (c != null) applyVolume(c);
        });
    }

    private static void pauseSpeech() {
        if (tts != null && said.get() > 0) {
            tts.stop();
            cueAt = -1;
        }
    }

    private static void stopSpeech() {
        if (tts != null) tts.stop();
        said.set(0);
        duck = 1f;
    }
}
