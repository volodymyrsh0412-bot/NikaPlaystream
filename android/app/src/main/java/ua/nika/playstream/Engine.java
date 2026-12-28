package ua.nika.playstream;

import android.content.ComponentName;
import android.content.Context;
import android.os.Handler;
import android.os.Looper;

import androidx.media3.common.AudioAttributes;
import androidx.media3.common.C;
import androidx.media3.common.ForwardingPlayer;
import androidx.media3.common.PlaybackException;
import androidx.media3.common.Player;
import androidx.media3.exoplayer.ExoPlayer;
import androidx.media3.exoplayer.source.MediaSource;
import androidx.media3.session.MediaController;
import androidx.media3.session.SessionToken;

import com.google.common.util.concurrent.ListenableFuture;

import org.schabi.newpipe.extractor.stream.StreamInfo;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Програвач і черга. Один на всю програму: ним керують екран, сповіщення, кнопки гарнітури,
 * Ніка і Ніка SmartKey (через CommandActivity).
 */
final class Engine {
    interface Ui {
        /** Повідомлення для озвучення. */
        void say(String text);

        /** Почав грати інший ролик або змінився стан. */
        void changed();

        /** Версія 36: відтворення не почалось, бо немає ні Ніки, ні ключа. */
        default void blocked() { }

        /** Рядок субтитрів на екрані; порожньо — прибрати. */
        default void cue(String text) { }

        /** Версія 54: YouTube дає цей ролик лише після входу в акаунт (18+). false — вікно зараз не на екрані. */
        default boolean needPage(Item it, long startMs) { return false; }
    }

    static volatile Ui ui;

    private static ExoPlayer player;
    private static Player sessionPlayer;
    private static Context app;
    private static final Handler main = new Handler(Looper.getMainLooper());
    static final ExecutorService bg = Executors.newFixedThreadPool(3);

    private static final List<Item> queue = new ArrayList<>();
    private static int index = -1;
    private static Item current;
    private static List<Item> related = new ArrayList<>();
    private static boolean loadedAudioOnly = true;
    private static int loadToken = 0;
    private static ListenableFuture<MediaController> controller;

    private Engine() { }

    static synchronized ExoPlayer player(Context c) {
        if (player == null) {
            app = c.getApplicationContext();
            L.init(app);
            PosMem.prune(app);
            player = new ExoPlayer.Builder(app)
                    .setAudioAttributes(new AudioAttributes.Builder()
                            .setUsage(C.USAGE_MEDIA)
                            .setContentType(C.AUDIO_CONTENT_TYPE_MOVIE)
                            .build(), true)
                    .setHandleAudioBecomingNoisy(true)
                    .setWakeMode(C.WAKE_MODE_NETWORK)
                    // Версія 43 / 19: більший запас наперед — пісня до 10 хвилин вантажиться повністю,
                    // довгі ролики — скільки влізе в 64 МБ (кілька хвилин відео).
                    .setLoadControl(new androidx.media3.exoplayer.DefaultLoadControl.Builder()
                            .setBufferDurationsMs(600_000, 600_000, 2_500, 5_000)
                            .setTargetBufferBytes(64 * 1024 * 1024)
                            .setPrioritizeTimeOverSizeThresholds(false)
                            .build())
                    .build();
            SoundFx.attach(app, player.getAudioSessionId());
            player.addListener(new Player.Listener() {
                @Override
                public void onAudioSessionIdChanged(int audioSessionId) {
                    SoundFx.attach(app, audioSessionId);
                }

                @Override
                public void onPlaybackStateChanged(int state) {
                    if (state == Player.STATE_READY) netRetry = 0;
                    if (state == Player.STATE_ENDED) onEnded();
                    keepNet("стан " + state);
                    notifyUi();
                }

                @Override
                public void onPlayWhenReadyChanged(boolean playWhenReady, int reason) {
                    keepNet(playWhenReady ? "грати" : "пауза");
                    if (playWhenReady) Plus.resumed();
                }

                @Override
                public void onIsPlayingChanged(boolean playing) {
                    savePos();
                    if (playing) {
                        tick();
                        watchCalls();
                    }
                    notifyUi();
                }

                @Override
                public void onPlayerError(PlaybackException e) {
                    Journal.add(app, "програвач: помилка " + e.getErrorCodeName() + " " + e.getMessage()
                            + (e.getCause() != null ? " / " + e.getCause() : ""));
                    // Версія 16: YouTube не віддав потік — ще раз зі свіжими посиланнями, потім із запасних джерел.
                    boolean io = e.errorCode >= PlaybackException.ERROR_CODE_IO_UNSPECIFIED
                            && e.errorCode < PlaybackException.ERROR_CODE_PARSING_CONTAINER_MALFORMED;
                    Item cur = current;
                    // Версія 40 / 16: інтернету нема (екран замкнений, телефон «заснув») — чекаємо на нього
                    // і продовжуємо з того самого місця, а не здаємось.
                    if (io && cur != null && cur.kind != Item.FILE && !isOnline(app)) {
                        long wp = player.getCurrentPosition();
                        if (wp <= 0) wp = Cfg.p(app).getLong(Cfg.LAST_POS, 0);
                        waitNet(app, cur, wp, true, loadToken, "помилка програвача без інтернету");
                        return;
                    }
                    if (io && cur != null && cur.kind != Item.FILE && Yt.isYoutube(cur.url) && attempt < 2) {
                        attempt++;
                        long pos = player.getCurrentPosition();
                        Item ld = loaded;
                        if (pos <= 0 && ld != null && PosMem.eligible(app, ld) && PosMem.key(ld).equals(PosMem.key(cur))) pos = PosMem.get(app, ld);
                        if (pos <= 0) pos = Cfg.p(app).getLong(Cfg.LAST_POS, 0);
                        Journal.add(app, "помилка, пробую ще раз з " + TimeBar.fmt(Math.max(0, pos)));
                        say(attempt == 1 ? L.t("YouTube не віддав ролик. Пробую ще раз.") : L.t("Пробую інше джерело."));
                        load(app, cur, pos, true, attempt);
                        return;
                    }
                    say(attempt >= 2 ? L.t("Не вдалося відтворити: YouTube не дає цей ролик, і запасні джерела теж.")
                            : L.t("Не вдалося відтворити. ") + e.getErrorCodeName());
                }
            });
            applySettings(app);
        }
        return player;
    }

    /** Програвач для сповіщення і Ніки: кнопки «Попередній» і «Наступний» працюють з нашою чергою. */
    static synchronized Player sessionPlayer(Context c) {
        if (sessionPlayer == null) {
            sessionPlayer = new ForwardingPlayer(player(c)) {
                @Override
                public Player.Commands getAvailableCommands() {
                    return super.getAvailableCommands().buildUpon()
                            .add(COMMAND_SEEK_TO_NEXT).add(COMMAND_SEEK_TO_PREVIOUS)
                            .add(COMMAND_SEEK_TO_NEXT_MEDIA_ITEM).add(COMMAND_SEEK_TO_PREVIOUS_MEDIA_ITEM)
                            .build();
                }

                @Override
                public boolean isCommandAvailable(int command) {
                    if (command == COMMAND_SEEK_TO_NEXT || command == COMMAND_SEEK_TO_PREVIOUS
                            || command == COMMAND_SEEK_TO_NEXT_MEDIA_ITEM || command == COMMAND_SEEK_TO_PREVIOUS_MEDIA_ITEM) {
                        return true;
                    }
                    return super.isCommandAvailable(command);
                }

                @Override
                public boolean hasNextMediaItem() { return true; }

                @Override
                public boolean hasPreviousMediaItem() { return true; }

                @Override
                public void seekToNext() { mediaNext("seekToNext"); }

                @Override
                public void seekToNextMediaItem() { mediaNext("seekToNextMediaItem"); }

                @Override
                public void seekToPrevious() { mediaPrev("seekToPrevious"); }

                @Override
                public void seekToPreviousMediaItem() { mediaPrev("seekToPreviousMediaItem"); }

                @Override
                public void play() {
                    if (!NikaGuard.allowed(app)) {
                        denied(app);
                        return;
                    }
                    if (current == null && resumeLast(app, true)) return;
                    super.play();
                }
            };
        }
        return sessionPlayer;
    }

    /** Підключитися до служби, щоб музика грала у фоні і було сповіщення. */
    static void ensureService(Context c) {
        main.post(() -> {
            if (controller != null) {
                if (!controller.isDone()) return;
                try {
                    MediaController mc = controller.get();
                    if (mc.isConnected()) return;
                    mc.release();
                } catch (Exception ignored) { }
            }
            Context a = c.getApplicationContext();
            player(a);
            controller = new MediaController.Builder(a, new SessionToken(a, new ComponentName(a, PlayerService.class))).buildAsync();
        });
    }

    static void applySettings(Context c) {
        if (player == null) return;
        player.setPlaybackSpeed(Plus.speed(c));
        player.setSkipSilenceEnabled(Cfg.p(c).getBoolean(Plus.SILENCE, false));
        player.setRepeatMode(Cfg.repeat(c) && !Plus.sleepEnd ? Player.REPEAT_MODE_ONE : Player.REPEAT_MODE_OFF);
        Plus.applyVolume(c);
    }

    static Item current() { return current; }

    static boolean playing() { return player != null && player.isPlaying(); }

    static boolean hasMedia() { return current != null; }

    static boolean loadedAudioOnly() { return loadedAudioOnly; }

    static List<Item> queue() { return new ArrayList<>(queue); }

    private static void notifyUi() {
        Ui u = ui;
        if (u != null) main.post(u::changed);
        // Версія 47 / 23: віджет «Програвач» показує, що грає
        main.removeCallbacks(widgetRefresh);
        main.postDelayed(widgetRefresh, 400);
    }

    private static final Runnable widgetRefresh = () -> PlayerWidget.refresh(app);

    static void say(String text) {
        Ui u = ui;
        if (u != null) main.post(() -> u.say(text));
    }

    // ---------- Запуск ----------

    /** Грати елемент idx зі списку; список стає чергою. */
    static void play(Context c, List<Item> list, int idx) {
        listOnly = false;
        List<Item> keep = keepManual(list.get(idx));
        queue.clear();
        for (Item i : list) if (i.kind == Item.VIDEO || i.kind == Item.FILE) queue.add(i);
        Item it = list.get(idx);
        index = queue.indexOf(it);
        queue.addAll(index + 1, keep);
        load(c, it, 0, true);
    }

    // ---------- Черга: «Грати наступним», «Додати в чергу» ----------

    /** Що людина сама поставила в чергу (грає далі, навіть якщо потім відкрили інший список). */
    private static final java.util.Set<Item> manual = java.util.Collections.newSetFromMap(new java.util.IdentityHashMap<>());

    /** Добірка під час: після останнього ролика зупинитися. */
    static boolean listOnly = false;

    private static List<Item> keepManual(Item now) {
        List<Item> keep = new ArrayList<>();
        for (int k = index + 1; k < queue.size(); k++) {
            Item q = queue.get(k);
            if (manual.contains(q) && !PosMem.key(q).equals(PosMem.key(now))) keep.add(q);
        }
        manual.clear();
        manual.addAll(keep);
        return keep;
    }

    /** Поставити в чергу: next — одразу після поточного. false — нічого не грало, тому граємо зараз. */
    static boolean enqueue(Context c, Item src, boolean next) {
        if (current == null || index < 0) {
            playOne(c, src);
            return false;
        }
        Item it = Item.of(src.json());
        int at = index + 1;
        if (!next) while (at < queue.size() && manual.contains(queue.get(at))) at++;
        queue.add(at, it);
        manual.add(it);
        return true;
    }

    static int index() { return index; }

    /** Скільки роликів у черзі після поточного. */
    static int ahead() { return Math.max(0, queue.size() - index - 1); }

    static void clearAhead() {
        while (queue.size() > index + 1) queue.remove(queue.size() - 1);
        manual.clear();
    }

    private static int find(Item it) {
        for (int k = index + 1; k < queue.size(); k++) if (queue.get(k) == it) return k;
        return -1;
    }

    static void drop(Item it) {
        int k = find(it);
        if (k > 0) queue.remove(k);
        manual.remove(it);
    }

    static void moveNext(Item it) {
        int k = find(it);
        if (k < 0) return;
        queue.remove(k);
        queue.add(index + 1, it);
        manual.add(it);
    }

    static void playIndex(int k) {
        if (app == null || k < 0 || k >= queue.size()) return;
        index = k;
        load(app, queue.get(k), 0, true);
    }

    /** Грати з певного місця (посилання з часом, рядок тексту). */
    static void playAt(Context c, Item it, long ms) {
        listOnly = false;
        List<Item> keep = keepManual(it);
        queue.clear();
        queue.add(it);
        index = 0;
        queue.addAll(keep);
        load(c, it, ms, true);
    }

    // ---------- Для Plus ----------

    static ExoPlayer raw() { return player; }

    static Context ctx() { return app; }

    static boolean live() {
        return player != null && current != null && player.isCurrentMediaItemLive();
    }

    static void toLive() {
        if (player == null) return;
        player.seekToDefaultPosition();
        player.play();
    }

    static void sleepPause() {
        pauseWhenReady = true;
        if (player != null) player.pause();
    }

    static void playOne(Context c, Item it) {
        long at = Feed.timeOf(it.url);
        if (at > 0) {
            playAt(c, it, at);
            return;
        }
        List<Item> l = new ArrayList<>();
        l.add(it);
        play(c, l, 0);
    }

    /** Продовжити останній ролик з місця, де зупинились. */
    static boolean resumeLast(Context c, boolean start) {
        String url = Cfg.p(c).getString(Cfg.LAST_URL, "");
        if (url.isEmpty()) return false;
        Item it = Item.video(url, Cfg.p(c).getString(Cfg.LAST_TITLE, ""), "", "", -1);
        String fileUri = Cfg.p(c).getString("last_file", "");
        if (!fileUri.isEmpty()) {
            it.kind = Item.FILE;
            it.extra = fileUri;
        }
        queue.clear();
        queue.add(it);
        index = 0;
        load(c, it, Cfg.p(c).getLong(Cfg.LAST_POS, 0), start);
        return true;
    }

    /** Версія 16: спроба для поточного ролика: 0 — звичайно, 1 — свіжі посилання, 2 — запасні джерела. */
    private static int attempt = 0;

    /** Версія 32: після «Назад» відео має лишитися на паузі, навіть якщо наступне ще вантажилось. */
    static volatile boolean pauseWhenReady = false;

    static void pauseNow(Context c) {
        if (current == null) return;
        pauseWhenReady = true;
        if (player != null && player.isPlaying()) {
            player.pause();
            say(L.t("Пауза"));
        } else if (player != null) {
            player.setPlayWhenReady(false);
        }
    }

    /** Версія 36: елемент, який зараз справді лежить у програвачі (для пам'яті місця зупинки). */
    private static volatile Item loaded;

    /** Версія 36: без Ніки і без ключа відео й звук не грають; пояснення показує вікно програми. */
    static void denied(Context c) {
        final Context a = c.getApplicationContext();
        L.init(a);
        Ui u = ui;
        if (u != null) main.post(u::blocked);
        else main.post(() -> android.widget.Toast.makeText(a,
                L.t("Відтворення вимкнено: немає Ніки і ключа. Відкрийте програму, там можна попросити ключ."),
                android.widget.Toast.LENGTH_LONG).show());
        Journal.add(a, "відтворення заблоковано: немає Ніки і ключа");
    }

    static void load(Context c, Item it, long startMs, boolean start) {
        if (!NikaGuard.allowed(c)) {
            denied(c);
            return;
        }
        savePos();
        if (startMs <= 0 && PosMem.eligible(c, it)) {
            long r = PosMem.get(c, it);
            if (r > 0) {
                startMs = r;
                say(L.t("Продовжую з ") + TimeBar.fmt(r));
                Journal.add(c, "продовжую з " + TimeBar.fmt(r) + ": " + it.title);
            }
        }
        pauseWhenReady = false;
        attempt = 0;
        load(c, it, startMs, start, 0);
    }

    private static void load(Context c, Item it, long startMs, boolean start, int mode) {
        Context a = c.getApplicationContext();
        stopWaitNet(a);
        ensureService(a);
        final int token = ++loadToken;
        final boolean audioOnly = Cfg.audio(a);
        if (start) {
            loadingSince = android.os.SystemClock.elapsedRealtime();
            keepNet("вантажу ролик");
            main.postDelayed(() -> keepNet("перевірка після завантаження"), 91_000);
        }
        current = it;
        say(L.t("Завантажую: ") + it.title);
        bg.execute(() -> {
            try {
                Yt.init(a);
                MediaSource src;
                StreamInfo got = null;
                Item shown = it;
                if (it.kind == Item.FILE) {
                    src = Media.local(a, it);
                    related = new ArrayList<>();
                } else if (Tik.is(it.url)) {
                    Tik.Info t = Tik.get(it.url);
                    shown = Tik.item(t, it.url);
                    src = Media.tiktok(t, shown);
                    related = new ArrayList<>();
                    Journal.add(a, "грає TikTok: " + shown.title + " — " + t.via);
                } else if (mode == 2) {
                    Alt.Found f = Alt.find(a, Item.videoId(it.url), audioOnly, Yt.wantedHeight(Cfg.vq(a)));
                    src = Media.plain(f.url, shown);
                    related = new ArrayList<>();
                    Journal.add(a, "грає з запасного джерела: " + it.title + " — " + f.via);
                } else {
                    StreamInfo s = Yt.stream(it.url);
                    got = s;
                    shown = Yt.itemOf(s);
                    // Версія 45 / 21: назва того, що грає (сповіщення, маленьке вікно, «Грає»), — перекладена, як у списку.
                    if (it.kind == Item.VIDEO && !it.title.isEmpty() && it.orig.isEmpty()) {
                        Translate.apply(a, java.util.Collections.singletonList(it));
                    }
                    if (!it.title.isEmpty() && !it.orig.isEmpty()) {
                        shown.orig = shown.title;
                        shown.title = it.title;
                    } else if (it.title.isEmpty()) {
                        Translate.apply(a, java.util.Collections.singletonList(shown));
                    }
                    src = Media.build(a, s, shown, audioOnly);
                    related = Translate.apply(a, Yt.related(s));
                    if (MUSIC) {
                        final String ru = it.url;
                        bg.execute(() -> addRadio(a, ru, token));
                    }
                    Journal.add(a, "грає: " + shown.title + " — " + Media.lastChoice);
                }
                if (it.title.isEmpty() && it.kind != Item.FILE) Translate.apply(a, java.util.Collections.singletonList(shown));
                final Item fin = shown;
                final MediaSource fsrc = src;
                final StreamInfo sinfo = got;
                main.post(() -> {
                    if (token != loadToken) return;
                    if (it.kind != Item.FILE) {
                        // Назву зі списку не міняємо: вона однакова скрізь (переклад або оригінал — за налаштуванням).
                        if (it.title.isEmpty()) {
                            it.title = fin.title;
                            it.orig = fin.orig;
                        }
                        if (!fin.channel.isEmpty()) it.channel = fin.channel;
                        if (!fin.channelUrl.isEmpty()) it.channelUrl = fin.channelUrl;
                        if (fin.dur > 0) it.dur = fin.dur;
                        if (fin.views >= 0) it.views = fin.views;
                        if (it.dateText().isEmpty()) {
                            it.date = fin.date;
                            it.pub = fin.pub;
                        }
                    }
                    current = it;
                    loaded = it;
                    loadedAudioOnly = audioOnly;
                    ExoPlayer p = player(a);
                    Plus.onLoaded(a, it, sinfo, startMs);
                    p.setMediaSource(fsrc, Math.max(0, startMs));
                    p.prepare();
                    applySettings(a);
                    p.setPlayWhenReady(start && !pauseWhenReady);
                    if (mode == 0) Library.addHistory(a, it);
                    if (!Plus.incog) Cfg.p(a).edit().putString(Cfg.LAST_URL, it.url).putString(Cfg.LAST_TITLE, it.title)
                            .putString("last_file", it.kind == Item.FILE ? it.extra : "")
                            .putLong(Cfg.LAST_POS, Math.max(0, startMs)).apply();
                    notifyUi();
                });
            } catch (Throwable e) {
                Journal.add(a, "не вдалося відкрити " + it.url + ": " + e);
                if (token != loadToken) return;
                // Версія 16: YouTube не дав навіть даних ролика — пробуємо запасні джерела.
                String en = e.getClass().getSimpleName();
                // Версія 54: ролик 18+ — з акаунтом людини одразу відкриваємо на сторінці YouTube.
                boolean age = en.contains("AgeRestricted");
                if ((age || en.contains("SignInConfirmNotBot")) && Yt.isYoutube(it.url)) loginUrl = it.url;
                if (age && mode < 2 && start && Acct.on(a) && askPage(it, startMs, token, () -> {
                    attempt = 2;
                    say(L.t("Пробую інше джерело."));
                    load(a, it, startMs, true, 2);
                })) return;
                // Версія 40 / 16: адресу не знайдено або з'єднання нема — чекаємо на інтернет і пробуємо знову.
                if (it.kind != Item.FILE && (e instanceof java.net.UnknownHostException || e instanceof java.net.ConnectException
                        || e instanceof java.net.SocketTimeoutException || e instanceof java.net.NoRouteToHostException
                        || !isOnline(a))) {
                    waitNet(a, it, startMs, start, token, "не вдалося відкрити: " + en);
                    return;
                }
                boolean noNet = e instanceof java.io.IOException || en.contains("Private") || en.contains("Paid");
                if (mode < 2 && !noNet && it.kind != Item.FILE && Yt.isYoutube(it.url) && !Tik.is(it.url)) {
                    attempt = 2;
                    say(L.t("Пробую інше джерело."));
                    load(a, it, startMs, start, 2);
                    return;
                }
                if (mode == 2 && start && it.url != null && it.url.equals(loginUrl)
                        && askPage(it, startMs, token, () -> say(L.t("Не вдалося відтворити: YouTube не дає цей ролик, і запасні джерела теж.")))) return;
                loadingSince = 0;
                keepNet("не вдалося відкрити");
                say(mode == 2 ? L.t("Не вдалося відтворити: YouTube не дає цей ролик, і запасні джерела теж.") : Yt.why(e));
            }
        });
    }

    /** Версія 54: ролик, який YouTube не віддав без входу. */
    private static volatile String loginUrl;

    /** Попросити вікно програми відкрити ролик на сторінці YouTube (або запропонувати ввійти). */
    private static boolean askPage(Item it, long startMs, int token, Runnable otherwise) {
        final Ui u = ui;
        if (u == null || YtPage.id(it.url).isEmpty()) return false;
        loadingSince = 0;
        keepNet("потрібен вхід у YouTube");
        main.post(() -> {
            if (token != loadToken) return;
            if (!u.needPage(it, startMs)) otherwise.run();
        });
        return true;
    }

    /** Сторінка YouTube починає грати — наш програвач мовчить. */
    static void quiet() {
        if (player != null) player.setPlayWhenReady(false);
    }

    /** Змінився режим аудіо або відео — перезапустити з того самого місця. */
    static void reloadForMode(Context c) {
        if (current == null || player == null) return;
        if (loadedAudioOnly == Cfg.audio(c)) return;
        load(c, current, player.getCurrentPosition(), player.getPlayWhenReady());
    }

    // ---------- Керування ----------

    static void toggle(Context c) {
        pauseWhenReady = false;
        if (!NikaGuard.allowed(c) && (player == null || !player.isPlaying())) {
            denied(c);
            return;
        }
        if (current == null) {
            if (!resumeLast(c, true)) say(L.t("Нічого не вибрано. Виберіть ролик у списку."));
            return;
        }
        ExoPlayer p = player(c);
        if (p.getPlaybackState() == Player.STATE_ENDED) {
            p.seekTo(0);
            p.play();
        } else if (p.isPlaying()) {
            p.pause();
            say(L.t("Пауза"));
        } else {
            if (p.getPlaybackState() == Player.STATE_IDLE) p.prepare();
            p.play();
            say(L.t("Грати"));
        }
    }

    static void seekBy(Context c, long ms) {
        if (current == null || player == null) return;
        long pos = Math.max(0, player.getCurrentPosition() + ms);
        long d = player.getDuration();
        if (d != C.TIME_UNSET && pos > d) pos = Math.max(0, d - 1000);
        player.seekTo(pos);
    }

    /** Версія 10: поточний час і тривалість (мс) для смужки перемотки; тривалість 0 — невідома (пряма трансляція). */
    static long posMs() {
        return player == null ? 0 : Math.max(0, player.getCurrentPosition());
    }

    static long durMs() {
        if (player == null) return 0;
        long d = player.getDuration();
        return d == C.TIME_UNSET || d < 0 ? 0 : d;
    }

    static void seekToMs(long ms) {
        if (current == null || player == null) return;
        long pos = Math.max(0, ms);
        long d = player.getDuration();
        if (d != C.TIME_UNSET && pos > d) pos = Math.max(0, d - 1000);
        player.seekTo(pos);
    }

    /** Версія 42 / 18: час останньої команди від системи, щоб одна команда не спрацювала двічі. */
    private static long lastMediaNext = 0, lastMediaPrev = 0;

    /**
     * Версія 42 / 18: команда «наступний» від системи (жест на вимкненому екрані, навушники, годинник, сповіщення).
     * Те саме, що кнопка «Наступний»; кожна команда пишеться в журнал.
     */
    static void mediaNext(String from) {
        long now = android.os.SystemClock.elapsedRealtime();
        if (now - lastMediaNext < 800) {
            if (app != null) Journal.add(app, "команда «наступний» (" + from + ") — повтор, пропускаю");
            return;
        }
        lastMediaNext = now;
        if (app != null) Journal.add(app, "команда «наступний» від системи (" + from + ")");
        next();
    }

    /** Версія 42 / 18: команда «попередній» від системи. Те саме, що кнопка «Попередній». */
    static void mediaPrev(String from) {
        long now = android.os.SystemClock.elapsedRealtime();
        if (now - lastMediaPrev < 800) {
            if (app != null) Journal.add(app, "команда «попередній» (" + from + ") — повтор, пропускаю");
            return;
        }
        lastMediaPrev = now;
        if (app != null) Journal.add(app, "команда «попередній» від системи (" + from + ")");
        prev();
    }

    static void next() {
        if (app == null) return;
        if (index >= 0 && index + 1 < queue.size()) {
            index++;
            load(app, queue.get(index), 0, true);
            return;
        }
        Item r = pickRelated();
        if (r != null) {
            queue.add(r);
            index = queue.size() - 1;
            load(app, r, 0, true);
        } else {
            Journal.add(app, "наступного ролика немає");
            say(L.t("Наступного ролика немає"));
        }
    }

    static void prev() {
        if (app == null || player == null) return;
        if (player.getCurrentPosition() > 5000 || index <= 0) {
            player.seekTo(0);
            say(L.t("Спочатку"));
            return;
        }
        index--;
        load(app, queue.get(index), 0, true);
    }

    /** Пов'язаний ролик, якого ще немає в черзі і нещодавній історії. */
    /** Версія 44 / 20: Плей Мьюзік — наступним тільки музика. */
    private static final boolean MUSIC = BuildConfig.APPLICATION_ID.endsWith(".playmusic");

    /** Версія 44 / 20: пісні з радіо YouTube Music (Плей Мьюзік) — їм довіряємо без перевірки тривалості. */
    private static final java.util.Set<String> radioIds = java.util.Collections.synchronizedSet(new java.util.HashSet<>());

    /**
     * Версія 44 / 20: наступний — схожого типу: після книжки книжка, після фільму фільм, після пісні пісня;
     * схожі слова в назві й той самий канал — вище; переглянуте не повторюється.
     */
    private static Item pickRelated() {
        List<Item> hist = Library.list(app, Library.HISTORY);
        java.util.Set<String> seen = new java.util.HashSet<>();
        for (Item q : queue) seen.add(Item.videoId(q.url));
        for (int k = 0; k < Math.min(40, hist.size()); k++) seen.add(Item.videoId(hist.get(k).url));
        Item cur = current;
        int cc = cur == null ? 0 : kindOf(cur);
        java.util.Set<String> words = cur == null ? new java.util.HashSet<>() : words(cur.title + " " + cur.channel);
        List<Item> rel = new ArrayList<>(related);
        Item best = null;
        double bestScore = -1e9;
        for (int k = 0; k < rel.size(); k++) {
            Item r = rel.get(k);
            String id = Item.videoId(r.url);
            if (seen.contains(id) || !fits(r)) continue;
            if (Feed.clean(app, "next", java.util.Collections.singletonList(r)).isEmpty()) continue;
            double sc = -0.3 * k;
            if (radioIds.contains(id)) sc += 20;
            if (cc != 0 && kindOf(r) == cc) sc += 10;
            int same = 0;
            for (String w : words(r.title + " " + r.channel)) if (words.contains(w)) same++;
            sc += 3 * Math.min(same, 5);
            if (cur != null && !cur.channel.isEmpty() && cur.channel.equals(r.channel)) sc += 2;
            if (sc > bestScore) {
                bestScore = sc;
                best = r;
            }
        }
        if (best != null) return best;
        for (Item r : rel) if (fits(r)) return r;
        return MUSIC || rel.isEmpty() ? null : rel.get(0);
    }

    /** 1 Shorts, 2 пісня (до 12 хв), 3 середнє (до 40 хв), 4 довге, 5 аудіокнига, 6 фільм чи серіал, 0 невідомо. */
    private static int kindOf(Item i) {
        String t = (i.title + " " + i.channel).toLowerCase();
        if (t.contains("аудіокниг") || t.contains("аудиокниг") || t.contains("audiobook") || t.contains("audio book")
                || t.contains("аудіокнiг") || t.contains("chapter") || t.contains("глава ")) return 5;
        if (t.contains("фільм") || t.contains("фильм") || t.contains("movie") || t.contains(" film")
                || t.contains("кіно") || t.contains("кино") || t.contains("серіал") || t.contains("сериал")
                || t.contains("серія") || t.contains("серия")) return 6;
        long d = i.dur;
        if (d <= 0) return 0;
        if (d < 60) return 1;
        if (d <= 720) return 2;
        if (d <= 2400) return 3;
        return 4;
    }

    private static final java.util.Set<String> STOP = new java.util.HashSet<>(java.util.Arrays.asList(
            "official", "video", "audio", "music", "lyrics", "full", "with", "from", "this", "that", "2023", "2024",
            "2025", "2026", "кліп", "клип", "пісня", "песня", "офіційний", "официальный", "повна", "полная", "версія"));

    private static java.util.Set<String> words(String s) {
        java.util.Set<String> out = new java.util.HashSet<>();
        for (String w : (s == null ? "" : s.toLowerCase()).split("[^\\p{L}\\p{N}]+")) {
            if (w.length() >= 4 && !STOP.contains(w)) out.add(w);
        }
        return out;
    }

    /** Чи годиться як наступний (Плей Мьюзік: тільки пісні від 1 до 12 хвилин, без книжок, фільмів і Shorts). */
    private static boolean fits(Item r) {
        if (!MUSIC) return true;
        // Версія 48 / 24: новини, передачі, фільми — ніколи, навіть з радіо.
        if (Item.nonMusic(r)) return false;
        if (radioIds.contains(Item.videoId(r.url))) return true;
        if (r.dur < 60 || r.dur > 720) return false;
        int k = kindOf(r);
        return k != 5 && k != 6;
    }

    /** Версія 44 / 20: Плей Мьюзік — радіо YouTube Music для цієї пісні: наступні пісні звідти. */
    private static void addRadio(Context a, String url, int token) {
        String id = Item.videoId(url);
        if (id.isEmpty()) return;
        try {
            Yt.Result r = Yt.playlist("https://www.youtube.com/watch?v=" + id + "&list=RDAMVM" + id);
            List<Item> out = new ArrayList<>();
            for (Item x : r.items) {
                String xid = Item.videoId(x.url);
                if (x.kind != Item.VIDEO || xid.isEmpty() || xid.equals(id)) continue;
                radioIds.add(xid);
                out.add(x);
            }
            final List<Item> tr = Translate.apply(a, out);
            Journal.add(a, "радіо YouTube Music: пісень " + tr.size());
            main.post(() -> {
                if (token != loadToken) return;
                List<Item> all = new ArrayList<>(tr);
                all.addAll(related);
                related = all;
            });
        } catch (Throwable e) {
            Journal.add(a, "радіо YouTube Music: " + e);
        }
    }

    /** Версія 26: Shorts по одному — свій режим кінця ролика. */
    static volatile boolean shortsMode = false;

    /** Версія 26: кнопка «Назад» у Shorts — попередній ролик (на першому — спочатку). */
    static boolean prevShort() {
        if (app == null || player == null) return false;
        if (index > 0) {
            index--;
            load(app, queue.get(index), 0, true);
            return true;
        }
        player.seekTo(0);
        return false;
    }

    // ---------- Версія 40 / 16: чекаємо на інтернет і продовжуємо з того самого місця ----------

    /** Версія 43 / 19: коли почалося завантаження ролика (щоб тримати зв'язок, поки він вантажиться). */
    private static volatile long loadingSince = 0;

    /**
     * Версія 43 / 19: тримати зв'язок, коли треба: людина хоче слухати (не пауза) і програвач не стоїть,
     * або ролик вантажиться, або програма чекає на інтернет. Інакше — відпустити.
     */
    static void keepNet(String why) {
        main.post(() -> {
            if (app == null) return;
            boolean wants = player != null && player.getPlayWhenReady();
            int st = player == null ? Player.STATE_IDLE : player.getPlaybackState();
            boolean playing = wants && (st == Player.STATE_READY || st == Player.STATE_BUFFERING);
            boolean loading = loadingSince > 0 && android.os.SystemClock.elapsedRealtime() - loadingSince < 90_000
                    && st != Player.STATE_READY;
            boolean waiting = netTimer != null;
            NetKeep.set(app, playing || loading || waiting, why);
        });
    }

    private static int netRetry = 0;
    private static android.net.ConnectivityManager.NetworkCallback netCb;
    private static Runnable netTimer;

    static boolean isOnline(Context c) {
        try {
            android.net.ConnectivityManager cm = (android.net.ConnectivityManager) c.getSystemService(Context.CONNECTIVITY_SERVICE);
            if (cm == null) return true;
            android.net.Network n = cm.getActiveNetwork();
            if (n == null) return false;
            android.net.NetworkCapabilities nc = cm.getNetworkCapabilities(n);
            return nc != null && nc.hasCapability(android.net.NetworkCapabilities.NET_CAPABILITY_INTERNET);
        } catch (RuntimeException e) {
            return true;
        }
    }

    private static void stopWaitNet(Context c) {
        main.removeCallbacks(netTimer == null ? () -> { } : netTimer);
        netTimer = null;
        android.net.ConnectivityManager.NetworkCallback cb = netCb;
        netCb = null;
        if (cb != null && c != null) {
            try {
                ((android.net.ConnectivityManager) c.getSystemService(Context.CONNECTIVITY_SERVICE)).unregisterNetworkCallback(cb);
            } catch (RuntimeException ignored) { }
        }
    }

    /** Чекати інтернету: або він з'явиться (тоді одразу), або через 15, 30, 60 секунд і далі щохвилини (до 120 спроб). */
    private static void waitNet(Context c, Item it, long pos, boolean start, int token, String why) {
        final Context a = c.getApplicationContext();
        if (netRetry >= (isOnline(a) ? 20 : 120)) {
            Journal.add(a, "інтернету так і нема, перестаю чекати");
            loadingSince = 0;
            keepNet("перестав чекати");
            say(L.t("Інтернету нема. Натисніть «Грати», коли він з'явиться."));
            return;
        }
        final int tries = ++netRetry;
        final long p = Math.max(0, pos);
        main.post(() -> {
            stopWaitNet(a);
            if (token != loadToken && token != -1) {
                // за цей час людина відкрила інше
                if (current != it) return;
            }
            Journal.add(a, "чекаю на інтернет (" + why + "), спроба " + tries + ", місце " + TimeBar.fmt(p) + ": " + it.title);
            if (tries == 1) say(L.t("Немає інтернету. Чекаю й продовжу з того самого місця."));
            final Runnable go = () -> {
                if (current != it) return;
                stopWaitNet(a);
                Journal.add(a, "пробую знову з " + TimeBar.fmt(p));
                attempt = 0;
                load(a, it, p > 0 ? p : 1, start, 0);
            };
            try {
                netCb = new android.net.ConnectivityManager.NetworkCallback() {
                    @Override
                    public void onAvailable(android.net.Network network) {
                        // дати мережі хвилину стабілізуватись
                        main.postDelayed(go, Math.min(30000, 1500L * tries));
                    }
                };
                ((android.net.ConnectivityManager) a.getSystemService(Context.CONNECTIVITY_SERVICE)).registerDefaultNetworkCallback(netCb);
            } catch (RuntimeException e) {
                netCb = null;
            }
            long delay = tries == 1 ? 15000 : tries == 2 ? 30000 : 60000;
            netTimer = go;
            main.postDelayed(go, delay);
            keepNet("чекаю на інтернет");
        });
    }

    private static void onEnded() {
        PosMem.clear(app, loaded);
        if (Plus.sleepNow(app)) {
            say(L.t("Таймер сну: ролик закінчився"));
            return;
        }
        boolean own = index + 1 < queue.size() && manual.contains(queue.get(index + 1));
        if (listOnly && index + 1 >= queue.size()) {
            listOnly = false;
            say(L.t("Добірка закінчилася"));
            return;
        }
        String e = shortsMode ? Cfg.shortsEnd(app) : Cfg.end(app);
        if ("repeat".equals(e)) {
            player.seekTo(0);
            player.play();
        } else if ("next".equals(e) || own || listOnly) {
            next();
        } else {
            say(L.t("Ролик закінчився"));
        }
    }

    private static boolean muted = false;

    static boolean muted() { return muted; }

    /** Вимкнути або увімкнути звук; повертає true, якщо звук вимкнено. */
    static boolean toggleMute(Context c) {
        player(c);
        muted = !muted;
        Plus.applyVolume(c);
        notifyUi();
        return muted;
    }

    /** Перемотка на крок з налаштувань: dir 1 — вперед, -1 — назад. */
    static void step(Context c, int dir) {
        seekBy(c, dir * Cfg.seek(c) * 1000L);
    }

    /** Де зараз: «3 хв 20 с з 10 хв». */
    static String position() {
        if (player == null || current == null) return L.t("Нічого не грає");
        long d = player.getDuration();
        return Item.spoken(player.getCurrentPosition() / 1000)
                + (d != C.TIME_UNSET && d > 0 ? " " + L.t("з") + " " + Item.spoken(d / 1000) : "");
    }

    static boolean toggleRepeat(Context c) {
        boolean on = !Cfg.repeat(c);
        Cfg.put(c, Cfg.REPEAT, on);
        applySettings(c);
        return on;
    }

    static String info() {
        if (current == null || player == null) return L.t("Нічого не грає");
        long pos = player.getCurrentPosition() / 1000;
        long dur = player.getDuration();
        StringBuilder b = new StringBuilder(current.title);
        if (!current.channel.isEmpty()) b.append(", ").append(current.channel);
        String d = current.dateText();
        if (!d.isEmpty()) b.append(". ").append(d);
        if (current.views >= 0) b.append(". ").append(L.views(current.views));
        String chap = Plus.chapterName();
        if (!chap.isEmpty()) b.append(L.t(". Розділ: ")).append(chap);
        b.append(player.isPlaying() ? L.t(". Грає") : L.t(". Пауза"));
        if (Plus.sleepOn()) b.append(L.t(". Таймер сну: ")).append(Plus.sleepText());
        b.append(L.t(". Минуло ")).append(Item.spoken(pos));
        if (dur != C.TIME_UNSET && dur > 0) b.append(L.t(", залишилось ")).append(Item.spoken(Math.max(0, dur / 1000 - pos)));
        return b.toString();
    }

    /** У фоні без маленького вікна відео не потрібне — тільки звук (менше трафіку і батареї). */
    static void setVideoDisabled(boolean off) {
        if (player == null) return;
        player.setTrackSelectionParameters(player.getTrackSelectionParameters().buildUpon()
                .setTrackTypeDisabled(C.TRACK_TYPE_VIDEO, off).build());
    }

    private static void savePos() {
        if (player == null || current == null || app == null) return;
        long pos = player.getCurrentPosition();
        if (Plus.incog) return;
        Cfg.p(app).edit().putLong(Cfg.LAST_POS, pos).apply();
        Item l = loaded;
        if (l != null && player.getPlaybackState() == Player.STATE_READY) {
            long dur = player.isCurrentMediaItemLive() ? 0 : player.getDuration();
            PosMem.save(app, l, pos, dur == C.TIME_UNSET ? 0 : dur);
        }
    }

    /** Версія 39 / 15: зберегти місце просто зараз (вихід з програми, закриття задачі). */
    static void saveNow() {
        try {
            savePos();
        } catch (Throwable ignored) { }
    }

    private static boolean ticking = false;

    // ---------- Версія 17: пауза під час дзвінка (звичайного, Viber, Telegram, WhatsApp) ----------

    private static boolean watching = false, pausedByCall = false, lastCall = false;

    private static boolean inCall() {
        android.media.AudioManager am = app == null ? null : (android.media.AudioManager) app.getSystemService(Context.AUDIO_SERVICE);
        if (am == null) return false;
        int m = am.getMode();
        return m == android.media.AudioManager.MODE_IN_CALL || m == android.media.AudioManager.MODE_IN_COMMUNICATION
                || m == android.media.AudioManager.MODE_RINGTONE;
    }

    private static void watchCalls() {
        if (watching) return;
        watching = true;
        main.postDelayed(new Runnable() {
            @Override
            public void run() {
                boolean call = inCall();
                if (call && !lastCall && player != null && player.isPlaying()) {
                    pausedByCall = true;
                    player.pause();
                    Journal.add(app, "дзвінок: пауза");
                } else if (!call && lastCall && pausedByCall) {
                    pausedByCall = false;
                    if (player != null) player.play();
                    Journal.add(app, "дзвінок закінчився: продовжую");
                }
                lastCall = call;
                if ((player != null && player.isPlaying()) || pausedByCall) main.postDelayed(this, 1000);
                else watching = false;
            }
        }, 1000);
    }

    private static void tick() {
        if (ticking) return;
        ticking = true;
        main.postDelayed(new Runnable() {
            @Override
            public void run() {
                savePos();
                if (player != null && player.isPlaying()) main.postDelayed(this, 5000);
                else ticking = false;
            }
        }, 5000);
    }
}
