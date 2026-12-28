package ua.nika.playstream;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.Service;
import android.content.ContentResolver;
import android.content.ContentValues;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.media.MediaCodec;
import android.media.MediaExtractor;
import android.media.MediaFormat;
import android.media.MediaMuxer;
import android.net.Uri;
import android.os.Build;
import android.os.Environment;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.ParcelFileDescriptor;
import android.provider.MediaStore;
import android.widget.Toast;

import androidx.core.app.NotificationCompat;

import org.schabi.newpipe.extractor.stream.AudioStream;
import org.schabi.newpipe.extractor.stream.Stream;
import org.schabi.newpipe.extractor.stream.StreamInfo;
import org.schabi.newpipe.extractor.stream.VideoStream;

import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Завантаження у фоні: відео MP4, звук M4A, Opus або MP3. Файли — у Download/Ніка Плейстрім.
 * Відсотки — у сповіщенні і в «Бібліотека → Завантажене».
 */
public class DownloadService extends Service {
    static final String CH = "downloads";
    private static final int NOTIF = 4100;
    static final String FOLDER = "Ніка Плейстрім";
    /** Вирізати рекламу блогерів; зберігати поруч субтитри. */
    static final String CUT = "dl_cut", SRT = "dl_srt";
    private static final long CHUNK = 4L * 1024 * 1024;

    /** Що зараз завантажується (для списку «Завантажене»). */
    static final List<Item> active = new ArrayList<>();
    static volatile String progress = "";

    private final ExecutorService one = Executors.newFixedThreadPool(2);
    private android.os.PowerManager.WakeLock wake;
    private android.net.wifi.WifiManager.WifiLock wifi;

    /** Поки йде завантаження, телефон не засинає і Wi-Fi не вимикається. */
    private void lock(boolean on) {
        try {
            if (on) {
                if (wake == null) {
                    wake = ((android.os.PowerManager) getSystemService(POWER_SERVICE))
                            .newWakeLock(android.os.PowerManager.PARTIAL_WAKE_LOCK, "NikaPlaystream:download");
                    wake.setReferenceCounted(false);
                }
                if (!wake.isHeld()) wake.acquire(3 * 60 * 60 * 1000L);
                if (wifi == null) {
                    android.net.wifi.WifiManager wm = (android.net.wifi.WifiManager) getApplicationContext().getSystemService(WIFI_SERVICE);
                    if (wm != null) {
                        wifi = wm.createWifiLock(android.net.wifi.WifiManager.WIFI_MODE_FULL_HIGH_PERF, "NikaPlaystream:download");
                        wifi.setReferenceCounted(false);
                    }
                }
                if (wifi != null && !wifi.isHeld()) wifi.acquire();
            } else {
                if (wake != null && wake.isHeld()) wake.release();
                if (wifi != null && wifi.isHeld()) wifi.release();
            }
        } catch (Exception e) {
            Journal.add(this, "завантаження: блокування сну " + e);
        }
    }

    /** Що заважає роботі у фоні — у журнал і підказка людині. */
    private void checkBackground() {
        try {
            android.net.ConnectivityManager cm = (android.net.ConnectivityManager) getSystemService(CONNECTIVITY_SERVICE);
            int rb = cm.getRestrictBackgroundStatus();
            boolean metered = cm.isActiveNetworkMetered();
            android.os.PowerManager pm = (android.os.PowerManager) getSystemService(POWER_SERVICE);
            boolean freeBattery = pm.isIgnoringBatteryOptimizations(getPackageName());
            Journal.add(this, "фон: економія трафіку " + rb + " (3 — увімкнена), платна мережа " + metered
                    + ", без обмежень батареї " + freeBattery);
            if (rb == android.net.ConnectivityManager.RESTRICT_BACKGROUND_STATUS_ENABLED && metered) {
                tell(L.t("Увімкнено економію трафіку. Щоб завантаження йшло у фоні, дозвольте Ніці Плейстрім фоновий трафік у налаштуваннях Android."));
            }
        } catch (Exception e) {
            Journal.add(this, "фон: " + e);
        }
    }
    private final Handler main = new Handler(Looper.getMainLooper());
    private int jobs = 0;

    static void start(Context c, Item it, boolean video) {
        Intent i = new Intent(c, DownloadService.class)
                .putExtra("url", it.url).putExtra("title", it.title)
                .putExtra("channel", it.channel).putExtra("curl", it.channelUrl)
                .putExtra("dur", it.dur).putExtra("video", video);
        if (Build.VERSION.SDK_INT >= 26) c.startForegroundService(i);
        else c.startService(i);
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        L.init(this);
        ensureChannel(this);
        Notification n = note(L.t("Готуюсь до завантаження"), -1);
        if (Build.VERSION.SDK_INT >= 29) {
            startForeground(NOTIF, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC);
        } else {
            startForeground(NOTIF, n);
        }
        if (intent == null) {
            if (jobs == 0) stopSelf();
            return START_NOT_STICKY;
        }
        Item it = Item.video(intent.getStringExtra("url"), intent.getStringExtra("title"),
                intent.getStringExtra("channel"), intent.getStringExtra("curl"), intent.getLongExtra("dur", -1));
        boolean video = intent.getBooleanExtra("video", false);
        jobs++;
        if (jobs == 1) {
            lock(true);
            checkBackground();
        }
        synchronized (active) {
            active.add(it);
        }
        one.execute(() -> {
            try {
                run(it, video);
            } catch (Throwable e) {
                Journal.add(this, "завантаження: помилка " + it.url + " " + e);
                tell(L.t("Не вдалося завантажити: ") + it.title + ". " + Yt.why(e));
            } finally {
                synchronized (active) {
                    active.remove(it);
                }
                progress = "";
                main.post(() -> {
                    jobs--;
                    if (jobs <= 0) {
                        lock(false);
                        stopForeground(true);
                        stopSelf();
                    }
                });
            }
        });
        return START_NOT_STICKY;
    }

    static void ensureChannel(Context c) {
        if (Build.VERSION.SDK_INT >= 26) {
            NotificationManager nm = c.getSystemService(NotificationManager.class);
            if (nm != null && nm.getNotificationChannel(CH) == null) {
                nm.createNotificationChannel(new NotificationChannel(CH, L.t("Завантаження"), NotificationManager.IMPORTANCE_LOW));
            }
        }
    }

    private Notification note(String text, int pct) {
        NotificationCompat.Builder b = new NotificationCompat.Builder(this, CH)
                .setSmallIcon(R.drawable.ic_stat)
                .setContentTitle(L.t("Ніка Плейстрім: завантаження"))
                .setContentText(text)
                .setOnlyAlertOnce(true)
                .setOngoing(true);
        if (pct >= 0) b.setProgress(100, pct, false);
        return b.build();
    }

    private long lastNote = 0;

    private void show(String title, int pct) {
        if (silent) return;
        progress = title + ", " + pct + L.t(" відсотків");
        long now = System.currentTimeMillis();
        if (now - lastNote < 1000 && pct < 100) return;
        lastNote = now;
        NotificationManager nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
        nm.notify(NOTIF, note(title + " — " + pct + "%", pct));
    }

    private void tell(String text) {
        if (silent) {
            Journal.add(this, "автозавантаження: " + text);
            return;
        }
        main.post(() -> {
            Engine.say(text);
            if (Engine.ui == null) Toast.makeText(getApplicationContext(), text, Toast.LENGTH_LONG).show();
        });
    }

    // ---------- Сама робота ----------

    /** Звідки ролик — назва підтеки: YouTube, TikTok, SoundCloud… */
    private final ThreadLocal<String> source = ThreadLocal.withInitial(() -> "YouTube");
    /** Що вирізати з цього ролика, мкс (кожне завантаження йде у своєму потоці). */
    private final ThreadLocal<long[][]> cuts = ThreadLocal.withInitial(() -> new long[0][]);

    /** Завантаження без людини: не говорити й не показувати відсотків, лише наприкінці тихе сповіщення. */
    private boolean silent = false;

    /** Автозавантаження: та сама робота без служби, просто в потоці WorkManager. */
    static void quietly(Context c, Item it, boolean video) throws Exception {
        DownloadService s = new DownloadService();
        s.attachBaseContext(c.getApplicationContext());
        s.silent = true;
        s.run(it, video);
    }

    /** Реклама в ролику (SponsorBlock), яку просили вирізати. */
    private long[][] cutsFor(Item it, long durSec) {
        if (!Cfg.p(this).getBoolean(CUT, false) || !Yt.isYoutube(it.url)) return new long[0][];
        try {
            List<long[]> l = new ArrayList<>();
            for (Web.Seg g : Web.segments(Item.videoId(it.url), Plus.kinds(this), durSec * 1000)) {
                if (!"poi_highlight".equals(g.kind)) l.add(new long[]{g.a * 1000, g.b * 1000});
            }
            Journal.add(this, "завантаження: вирізати шматків " + l.size());
            return l.toArray(new long[0][]);
        } catch (Exception e) {
            Journal.add(this, "завантаження: SponsorBlock " + e);
            tell(L.t("Базу реклами зараз не прочитано, зберігаю ролик повністю."));
            return new long[0][];
        }
    }

    /** Чи потрапляє час у вирізане: -1 — так, інакше — новий час з урахуванням вирізаного. */
    static long shift(long[][] cut, long t) {
        long off = 0;
        for (long[] x : cut) {
            if (t >= x[1]) off += x[1] - x[0];
            else if (t >= x[0]) return -1;
        }
        return t - off;
    }

    /** Відео можна продовжити лише з ключового кадру: посунути кінець кожного вирізаного шматка до нього. */
    private long[][] align(File video, long[][] cut) throws Exception {
        if (cut.length == 0) return cut;
        MediaExtractor e = new MediaExtractor();
        try {
            e.setDataSource(video.getPath());
            int track = -1;
            for (int t = 0; t < e.getTrackCount(); t++) {
                String mime = e.getTrackFormat(t).getString(MediaFormat.KEY_MIME);
                if (mime != null && mime.startsWith("video/")) track = t;
            }
            if (track < 0) return cut;
            e.selectTrack(track);
            List<Long> keys = new ArrayList<>();
            while (e.getSampleTime() >= 0) {
                if ((e.getSampleFlags() & MediaExtractor.SAMPLE_FLAG_SYNC) != 0) keys.add(e.getSampleTime());
                if (!e.advance()) break;
            }
            return alignTo(keys, cut);
        } finally {
            e.release();
        }
    }

    static long[][] alignTo(List<Long> keys, long[][] cut) {
        java.util.Collections.sort(keys);
        List<long[]> out = new ArrayList<>();
        for (long[] x : cut) {
            long end = Long.MAX_VALUE / 4;
            for (long k : keys) {
                if (k >= x[1]) {
                    end = k;
                    break;
                }
            }
            // Ключовий кадр надто далеко: краще лишити рекламу, ніж викинути шматок самого ролика.
            if (end < Long.MAX_VALUE / 8 && end - x[1] > 12_000_000) continue;
            if (!out.isEmpty() && out.get(out.size() - 1)[1] >= x[0]) {
                out.get(out.size() - 1)[1] = Math.max(out.get(out.size() - 1)[1], end);
            } else out.add(new long[]{x[0], end});
        }
        return out.toArray(new long[0][]);
    }

    /** Субтитри файлом SRT поруч із роликом. */
    private void saveSrt(StreamInfo s, Item it, String base, boolean video) {
        if (!Cfg.p(this).getBoolean(SRT, false) || !Yt.isYoutube(it.url)) return;
        try {
            Cues.Track t = Cues.best(Cues.tracks(this, s, Item.videoId(it.url)), L.titleLang());
            if (t == null) return;
            List<Cues.Cue> out = new ArrayList<>();
            for (Cues.Cue c : Cues.load(this, t, Item.videoId(it.url))) {
                long a = shift(cuts.get(), c.a * 1000);
                if (a >= 0) out.add(new Cues.Cue(a / 1000, a / 1000 + Math.max(300, c.b - c.a), c.text));
            }
            Backup.save(this, sub(video), base + ".srt", Cues.srt(out).getBytes(java.nio.charset.StandardCharsets.UTF_8));
            Journal.add(this, "завантаження: субтитри " + t.lang + ", рядків " + out.size());
        } catch (Exception e) {
            Journal.add(this, "завантаження: субтитри " + e);
        }
    }

    static String sourceOf(String url) {
        String u = url == null ? "" : url.toLowerCase(java.util.Locale.ROOT);
        if (u.contains("youtube.com") || u.contains("youtu.be")) return "YouTube";
        if (u.contains("tiktok.com")) return "TikTok";
        if (u.contains("soundcloud.com")) return "SoundCloud";
        if (u.contains("bandcamp.com")) return "Bandcamp";
        if (u.contains("media.ccc.de")) return "media.ccc.de";
        try {
            String h = Uri.parse(url).getHost();
            if (h != null && !h.isEmpty()) return h.replaceFirst("^www\\.", "");
        } catch (Exception ignored) { }
        return L.t("Інше");
    }

    private void run(Item it, boolean video) throws Exception {
        Yt.init(this);
        L.init(this);
        source.set(sourceOf(it.url));
        cuts.set(new long[0][]);
        if (Tik.is(it.url)) {
            runTik(it, video);
            return;
        }
        StreamInfo s = retry(() -> Yt.stream(it.url));
        String base = safeName(it.title.isEmpty() ? s.getName() : it.title);
        if (it.title.isEmpty()) it.title = base;
        tell(L.t("Завантажую ") + (video ? L.t("відео") : L.t("звук")) + ": " + base);
        cuts.set(cutsFor(it, s.getDuration()));
        File tmp = getCacheDir();
        // Своя назва в кожного завантаження: два одночасні не пишуть в один файл.
        final String id = "dl-" + Long.toString(System.nanoTime(), 36);
        List<File> temps = new ArrayList<>();
        try {
            if (video) {
                String vq = Cfg.dlVq(this);
                int maxH = "best".equals(vq) ? 4320
                        : "play".equals(vq) ? Math.min(1080, Yt.wantedHeight(Cfg.vq(this))) : Yt.wantedHeight(vq);
                boolean webm = "webm".equals(Cfg.dlVfmt(this));
                VideoStream v = null;
                AudioStream a = null;
                if (webm) {
                    v = Yt.videoOnly(s, maxH, org.schabi.newpipe.extractor.MediaFormat.WEBM);
                    a = Yt.audio(s, Cfg.dlAq(this), org.schabi.newpipe.extractor.MediaFormat.WEBMA_OPUS);
                    if (v == null || a == null || a.getFormat() == org.schabi.newpipe.extractor.MediaFormat.M4A) {
                        tell(L.t("WebM для цього ролика немає, зберігаю MP4."));
                        webm = false;
                    }
                }
                if (!webm) {
                    v = Yt.videoOnly(s, maxH, org.schabi.newpipe.extractor.MediaFormat.MPEG_4);
                    a = Yt.audio(s, Cfg.dlAq(this), org.schabi.newpipe.extractor.MediaFormat.M4A);
                }
                Out out = create(base + (webm ? ".webm" : ".mp4"), webm ? "video/webm" : "video/mp4", true);
                if (v != null && a != null) {
                    File fv = new File(tmp, id + "-v.tmp"), fa = new File(tmp, id + "-a.tmp");
                    temps.add(fv);
                    temps.add(fa);
                    fetch(v, fv, it.title, 0, 85);
                    fetch(a, fa, it.title, 85, 98);
                    cuts.set(align(fv, cuts.get()));
                    mux(new File[]{fv, fa}, out, webm ? MediaMuxer.OutputFormat.MUXER_OUTPUT_WEBM
                            : MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4);
                } else {
                    VideoStream m = Yt.muxed(s, maxH);
                    if (m == null) throw new IllegalStateException(L.t("Немає відео у форматі MP4"));
                    File f = new File(tmp, id + "-m.tmp");
                    temps.add(f);
                    fetch(m, f, it.title, 0, 98);
                    cuts.set(new long[0][]);
                    copy(f, out);
                }
                done(out, it, s);
                saveSrt(s, it, base, true);
                return;
            }
            String fmt = Cfg.dlFmt(this);
            if ("mp3".equals(fmt) && !Mp3.available()) {
                tell(L.t("MP3 у цій збірці недоступний, зберігаю як M4A."));
                fmt = "m4a";
            }
            if ("opus".equals(fmt)) {
                AudioStream a = Yt.audio(s, Cfg.dlAq(this), org.schabi.newpipe.extractor.MediaFormat.WEBMA_OPUS);
                if (a == null) throw new IllegalStateException(L.t("Немає звуку Opus"));
                File f = new File(tmp, id + "-a.tmp");
                temps.add(f);
                fetch(a, f, it.title, 0, 97);
                if (Build.VERSION.SDK_INT >= 29) {
                    Out out = create(base + ".opus", "audio/ogg", false);
                    mux(new File[]{f}, out, MediaMuxer.OutputFormat.MUXER_OUTPUT_OGG);
                    done(out, it, s);
                } else {
                    Out out = create(base + ".webm", "audio/webm", false);
                    copy(f, out);
                    cuts.set(new long[0][]);
                    done(out, it, s);
                }
                saveSrt(s, it, base, false);
                return;
            }
            AudioStream a = Yt.audio(s, Cfg.dlAq(this), org.schabi.newpipe.extractor.MediaFormat.M4A);
            if (a == null) a = Yt.audio(s, Cfg.dlAq(this), null);
            if (a == null) throw new IllegalStateException(L.t("У ролика немає звуку"));
            File f = new File(tmp, id + "-a.tmp");
            temps.add(f);
            if ("mp3".equals(fmt)) {
                fetch(a, f, it.title, 0, 60);
                Out out = create(base + ".mp3", "audio/mpeg", false);
                toMp3(f, out, it.title);
                done(out, it, s);
            } else {
                fetch(a, f, it.title, 0, 97);
                Out out = create(base + ".m4a", "audio/mp4", false);
                mux(new File[]{f}, out, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4);
                done(out, it, s);
            }
            saveSrt(s, it, base, false);
        } finally {
            for (File f : temps) f.delete();
        }
    }

    /** TikTok: MP4 одним файлом; звук — доріжка з нього (M4A) або MP3. */
    private void runTik(Item it, boolean video) throws Exception {
        Tik.Info t = retry(() -> Tik.get(it.url));
        Item info = Tik.item(t, it.url);
        String base = safeName(it.title.isEmpty() ? info.title : it.title);
        if (it.title.isEmpty()) it.title = info.title;
        tell(L.t("Завантажую ") + (video ? L.t("відео") : L.t("звук")) + ": " + info.title);
        File f = new File(getCacheDir(), "dl-" + Long.toString(System.nanoTime(), 36) + "-t.tmp");
        try {
            fetchUrl(t.video, t.ua, t.headers(), f, info.title, 0, video ? 98 : 60);
            if (video) {
                Out out = create(base + ".mp4", "video/mp4", true);
                copy(f, out);
                done(out, it, info);
                return;
            }
            String fmt = Cfg.dlFmt(this);
            if ("mp3".equals(fmt) && Mp3.available()) {
                Out out = create(base + ".mp3", "audio/mpeg", false);
                toMp3(f, out, info.title);
                done(out, it, info);
                return;
            }
            if (!"m4a".equals(fmt)) tell(L.t("Для TikTok звук зберігаю як M4A."));
            Out out = create(base + ".m4a", "audio/mp4", false);
            mux(new File[]{f}, out, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4, true);
            done(out, it, info);
        } finally {
            f.delete();
        }
    }

    /** Три спроби з паузою, якщо зв'язок обірвався. */
    private <T> T retry(java.util.concurrent.Callable<T> job) throws Exception {
        Exception last = null;
        for (int k = 0; k < 3; k++) {
            try {
                return job.call();
            } catch (Exception e) {
                last = e;
                String m = String.valueOf(e.getMessage()) + " " + e;
                boolean net = e instanceof java.io.IOException || m.contains("abort") || m.contains("timeout")
                        || m.contains("Timeout") || m.contains("reset") || m.contains("no video data");
                if (!net) throw e;
                Journal.add(this, "завантаження: спроба " + (k + 1) + " не вдалася: " + e);
                Thread.sleep(4000L * (k + 1));
            }
        }
        throw last;
    }

    private static String safeName(String n) {
        String s = n == null ? L.t("ролик") : n.replaceAll("[\\\\/:*?\"<>|\\p{Cntrl}]", " ").replaceAll("\\s+", " ").trim();
        if (s.length() > 90) s = s.substring(0, 90).trim();
        return s.isEmpty() ? L.t("ролик") : s;
    }

    /** Завантажити потік частинами (Range), щоб YouTube не обмежував швидкість. */
    private void fetch(Stream st, File to, String title, int from, int till) throws Exception {
        if (!st.isUrl() || (st.getDeliveryMethod() != org.schabi.newpipe.extractor.stream.DeliveryMethod.PROGRESSIVE_HTTP)) {
            throw new IllegalStateException(L.t("Цей формат не можна завантажити, лише слухати."));
        }
        String url = st.getContent();
        fetchUrl(url, Yt.userAgentFor(url), null, to, title, from, till);
    }

    private void fetchUrl(String url, String ua, java.util.Map<String, String> headers, File to, String title,
                          int from, int till) throws Exception {
        long total = -1, done = 0;
        int fails = 0;
        try (OutputStream o = new FileOutputStream(to)) {
            while (true) {
                long end = done + CHUNK - 1;
                if (total > 0 && end >= total) end = total - 1;
                HttpURLConnection c = null;
                try {
                    c = (HttpURLConnection) new URL(url).openConnection();
                    c.setConnectTimeout(20000);
                    c.setReadTimeout(60000);
                    c.setRequestProperty("User-Agent", ua);
                    c.setRequestProperty("Range", "bytes=" + done + "-" + end);
                    if (headers != null) for (java.util.Map.Entry<String, String> h : headers.entrySet()) c.setRequestProperty(h.getKey(), h.getValue());
                    int code = c.getResponseCode();
                    if (code == 416) break;
                    if (code != 200 && code != 206) throw new IllegalStateException("HTTP " + code);
                    if (total < 0) {
                        String cr = c.getHeaderField("Content-Range");
                        if (cr != null && cr.contains("/")) {
                            try {
                                total = Long.parseLong(cr.substring(cr.indexOf('/') + 1).trim());
                            } catch (NumberFormatException ignored) { }
                        }
                        if (code == 200) total = c.getContentLengthLong();
                    }
                    long got = 0;
                    try (InputStream in = c.getInputStream()) {
                        byte[] buf = new byte[65536];
                        int r;
                        while ((r = in.read(buf)) > 0) {
                            o.write(buf, 0, r);
                            got += r;
                            done += r;
                            if (total > 0) show(title, from + (int) ((till - from) * done / total));
                        }
                    }
                    fails = 0;
                    if (got == 0) break;
                    if (total > 0 && done >= total) break;
                    if (code == 200 && total <= 0) break;
                    if (total <= 0 && got < CHUNK) break;
                } catch (java.io.IOException e) {
                    // Зв'язок обірвався: ще кілька спроб з того самого місця.
                    if (++fails > 5) throw e;
                    Journal.add(this, "завантаження: обрив зв'язку, спроба " + fails + " з місця " + done + ": " + e);
                    Thread.sleep(3000L * fails);
                } finally {
                    if (c != null) c.disconnect();
                }
            }
        }
        if (to.length() == 0) throw new IllegalStateException(L.t("Порожній файл"));
    }

    /** Файл у Download/Ніка Плейстрім. */
    private static final class Out {
        Uri uri;
        File file;
        boolean video;
    }

    /** Ніка Плейстрім / YouTube / Відео — щоб файли не валялися по всьому телефону. */
    private String sub(boolean video) {
        return FOLDER + "/" + source.get() + "/" + (video ? L.t("Відео") : L.t("Аудіо"));
    }

    private Out create(String name, String mime, boolean video) throws Exception {
        Out o = new Out();
        o.video = video;
        if (Build.VERSION.SDK_INT >= 29) {
            ContentValues v = new ContentValues();
            v.put(MediaStore.Downloads.DISPLAY_NAME, name);
            v.put(MediaStore.Downloads.MIME_TYPE, mime);
            v.put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS + "/" + sub(video));
            v.put(MediaStore.Downloads.IS_PENDING, 1);
            o.uri = getContentResolver().insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, v);
            if (o.uri == null) throw new IllegalStateException(L.t("Не вдалося створити файл у теці Download"));
        } else {
            File dir = new File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS), sub(video));
            if (!dir.exists() && !dir.mkdirs()) throw new IllegalStateException(L.t("Немає доступу до теки Download"));
            File f = new File(dir, name);
            int n = 2;
            String stem = name.contains(".") ? name.substring(0, name.lastIndexOf('.')) : name;
            String ext = name.contains(".") ? name.substring(name.lastIndexOf('.')) : "";
            while (f.exists()) f = new File(dir, stem + " " + (n++) + ext);
            o.file = f;
            o.uri = Uri.fromFile(f);
        }
        return o;
    }

    private ParcelFileDescriptor openFd(Out o) throws Exception {
        if (o.file != null) {
            return ParcelFileDescriptor.open(o.file, ParcelFileDescriptor.MODE_READ_WRITE
                    | ParcelFileDescriptor.MODE_CREATE | ParcelFileDescriptor.MODE_TRUNCATE);
        }
        return getContentResolver().openFileDescriptor(o.uri, "rw");
    }

    private OutputStream openOut(Out o) throws Exception {
        if (o.file != null) return new FileOutputStream(o.file);
        return getContentResolver().openOutputStream(o.uri, "w");
    }

    private void copy(File f, Out out) throws Exception {
        try (InputStream in = new java.io.FileInputStream(f); OutputStream o = openOut(out)) {
            byte[] buf = new byte[65536];
            int r;
            while ((r = in.read(buf)) > 0) o.write(buf, 0, r);
        }
    }

    /** Перепакувати доріжки (без перекодування) у MP4 або OGG. */
    private void mux(File[] inputs, Out out, int format) throws Exception {
        mux(inputs, out, format, false);
    }

    private void mux(File[] inputs, Out out, int format, boolean audioOnly) throws Exception {
        try (ParcelFileDescriptor pfd = openFd(out)) {
            MediaMuxer m = new MediaMuxer(pfd.getFileDescriptor(), format);
            List<MediaExtractor> ex = new ArrayList<>();
            List<int[]> map = new ArrayList<>();
            try {
                for (File f : inputs) {
                    MediaExtractor e = new MediaExtractor();
                    e.setDataSource(f.getPath());
                    for (int t = 0; t < e.getTrackCount(); t++) {
                        MediaFormat mf = e.getTrackFormat(t);
                        String mime = mf.getString(MediaFormat.KEY_MIME);
                        if (mime == null || !(mime.startsWith("audio/") || mime.startsWith("video/"))) continue;
                        if (audioOnly && !mime.startsWith("audio/")) continue;
                        e.selectTrack(t);
                        map.add(new int[]{ex.size(), t, m.addTrack(mf)});
                        break;
                    }
                    ex.add(e);
                }
                m.start();
                ByteBuffer buf = ByteBuffer.allocateDirect(4 * 1024 * 1024);
                MediaCodec.BufferInfo info = new MediaCodec.BufferInfo();
                final long[][] cut = cuts.get();
                for (int[] tr : map) {
                    MediaExtractor e = ex.get(tr[0]);
                    while (true) {
                        buf.clear();
                        int size = e.readSampleData(buf, 0);
                        if (size < 0) break;
                        info.offset = 0;
                        info.size = size;
                        info.presentationTimeUs = shift(cut, e.getSampleTime());
                        if (info.presentationTimeUs < 0 && cut.length > 0) {
                            e.advance();
                            continue;
                        }
                        info.flags = (e.getSampleFlags() & MediaExtractor.SAMPLE_FLAG_SYNC) != 0 ? MediaCodec.BUFFER_FLAG_KEY_FRAME : 0;
                        m.writeSampleData(tr[2], buf, info);
                        e.advance();
                    }
                }
                m.stop();
            } finally {
                m.release();
                for (MediaExtractor e : ex) e.release();
            }
        }
    }

    /** Розпакувати звук і закодувати в MP3 (LAME), 192 кбіт/с. */
    private void toMp3(File in, Out out, String title) throws Exception {
        MediaExtractor e = new MediaExtractor();
        e.setDataSource(in.getPath());
        int track = -1;
        MediaFormat f = null;
        for (int t = 0; t < e.getTrackCount(); t++) {
            MediaFormat mf = e.getTrackFormat(t);
            String mime = mf.getString(MediaFormat.KEY_MIME);
            if (mime != null && mime.startsWith("audio/")) {
                track = t;
                f = mf;
                break;
            }
        }
        if (track < 0) throw new IllegalStateException(L.t("Немає звукової доріжки"));
        e.selectTrack(track);
        long durUs = f.containsKey(MediaFormat.KEY_DURATION) ? f.getLong(MediaFormat.KEY_DURATION) : 0;
        MediaCodec dec = MediaCodec.createDecoderByType(f.getString(MediaFormat.KEY_MIME));
        dec.configure(f, null, null, 0);
        dec.start();
        int rate = f.getInteger(MediaFormat.KEY_SAMPLE_RATE), ch = f.getInteger(MediaFormat.KEY_CHANNEL_COUNT);
        long lame = 0;
        byte[] mp3 = new byte[1024 * 1024];
        final long[][] cut = cuts.get();
        try (OutputStream o = openOut(out)) {
            MediaCodec.BufferInfo info = new MediaCodec.BufferInfo();
            boolean inDone = false, outDone = false;
            while (!outDone) {
                if (!inDone) {
                    int ii = dec.dequeueInputBuffer(10000);
                    if (ii >= 0) {
                        ByteBuffer b = dec.getInputBuffer(ii);
                        int size = e.readSampleData(b, 0);
                        if (size < 0) {
                            dec.queueInputBuffer(ii, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM);
                            inDone = true;
                        } else {
                            dec.queueInputBuffer(ii, 0, size, e.getSampleTime(), 0);
                            e.advance();
                        }
                    }
                }
                int oi = dec.dequeueOutputBuffer(info, 10000);
                if (oi == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                    MediaFormat of = dec.getOutputFormat();
                    rate = of.getInteger(MediaFormat.KEY_SAMPLE_RATE);
                    ch = of.getInteger(MediaFormat.KEY_CHANNEL_COUNT);
                } else if (oi >= 0) {
                    if (info.size > 0 && shift(cut, info.presentationTimeUs) >= 0) {
                        if (lame == 0) {
                            if (ch > 2) ch = 2;
                            int[] kb = {128, 192, 320};
                            int kbps = kb[Math.max(0, Math.min(2, Cfg.dlAq(this)))];
                            lame = Mp3.init(rate, ch, ch == 1 ? Math.min(kbps, 160) : kbps);
                            if (lame == 0) throw new IllegalStateException(L.t("LAME не запустився"));
                        }
                        ByteBuffer b = dec.getOutputBuffer(oi);
                        b.position(info.offset);
                        b.limit(info.offset + info.size);
                        short[] pcm = new short[info.size / 2];
                        b.order(ByteOrder.nativeOrder()).asShortBuffer().get(pcm);
                        int frames = pcm.length / Math.max(1, ch);
                        int need = (int) (1.25 * frames + 7200);
                        if (mp3.length < need) mp3 = new byte[need];
                        int n = Mp3.encode(lame, ch, pcm, frames, mp3);
                        if (n > 0) o.write(mp3, 0, n);
                        if (durUs > 0) show(title, 60 + (int) (39 * Math.min(1.0, info.presentationTimeUs / (double) durUs)));
                    }
                    dec.releaseOutputBuffer(oi, false);
                    if ((info.flags & MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) outDone = true;
                }
            }
            if (lame != 0) {
                int n = Mp3.flush(lame, mp3);
                if (n > 0) o.write(mp3, 0, n);
            }
        } finally {
            if (lame != 0) Mp3.close(lame);
            dec.stop();
            dec.release();
            e.release();
        }
    }

    private void done(Out out, Item it, StreamInfo s) {
        done(out, it, Item.video(it.url, s.getName(), s.getUploaderName(), s.getUploaderUrl(), s.getDuration()));
    }

    private void done(Out out, Item it, Item info) {
        if (Build.VERSION.SDK_INT >= 29 && out.file == null) {
            ContentValues v = new ContentValues();
            v.put(MediaStore.Downloads.IS_PENDING, 0);
            ContentResolver r = getContentResolver();
            r.update(out.uri, v, null, null);
        }
        Item f = Item.of(info.json());
        // Назва — та сама, що в списку (переклад або оригінал).
        if (!it.title.isEmpty()) {
            f.title = it.title;
            f.orig = it.orig;
        }
        f.kind = Item.FILE;
        f.extra = out.uri.toString();
        long gone = 0;
        for (long[] x : cuts.get()) if (x[1] < Long.MAX_VALUE / 8) gone += (x[1] - x[0]) / 1_000_000;
        f.cut = cuts.get().length > 0;
        f.time = System.currentTimeMillis();
        Library.addFirst(this, Library.DOWNLOADS, f, 0);
        show(it.title, 100);
        if (silent) {
            ensureChannel(this);
            ((NotificationManager) getSystemService(NOTIFICATION_SERVICE)).notify(it.url.hashCode() ^ 0x5a, new NotificationCompat.Builder(this, CH)
                    .setSmallIcon(R.drawable.ic_stat).setContentTitle(L.t("Завантажено нове: ") + f.channel).setContentText(f.title)
                    .setContentIntent(android.app.PendingIntent.getActivity(this, 0, new Intent(this, MainActivity.class),
                            android.app.PendingIntent.FLAG_IMMUTABLE)).setAutoCancel(true).build());
        }
        Journal.add(this, "завантажено: " + f.title + " → " + f.extra);
        tell(L.t("Завантажено: ") + f.title + L.t(". Тека: Download/") + sub(out.video) + "."
                + (gone > 0 ? L.t(" Вирізано реклами: ") + Item.spoken(gone) + "." : ""));
    }
}
