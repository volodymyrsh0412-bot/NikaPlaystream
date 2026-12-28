package ua.nika.playstream;

import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.os.Build;

import androidx.core.app.NotificationCompat;
import androidx.work.Constraints;
import androidx.work.ExistingPeriodicWorkPolicy;
import androidx.work.NetworkType;
import androidx.work.PeriodicWorkRequest;
import androidx.work.WorkManager;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Підписки без входу: канали зберігаються на телефоні, нові ролики — зі стрічки RSS YouTube. */
final class Subs {
    static final String CHANNEL_ID = "subs";
    private static final String WORK = "subs-check";
    private static final long KEEP_MS = 30L * 24 * 3600 * 1000;

    private Subs() { }

    static List<Item> list(Context c) {
        return Library.list(c, Library.SUBS);
    }

    static boolean subscribed(Context c, String channelUrl) {
        String id = Item.channelId(channelUrl);
        for (Item s : list(c)) {
            if (s.url.equals(channelUrl) || (!id.isEmpty() && id.equals(s.extra))) return true;
        }
        return false;
    }

    /** Підписатися (у фоновому потоці: може знадобитися мережа). Повертає текст для озвучення. */
    static String subscribe(Context c, String channelUrl, String name) {
        try {
            Item ch = new Item();
            ch.kind = Item.CHANNEL;
            ch.url = channelUrl;
            ch.title = name == null ? "" : name;
            ch.extra = Item.channelId(channelUrl);
            if (ch.extra.isEmpty() || ch.title.isEmpty()) {
                Yt.init(c);
                Item info = Yt.channelInfo(channelUrl);
                ch.extra = info.extra;
                if (ch.title.isEmpty()) ch.title = info.title;
                if (!info.url.isEmpty()) ch.url = info.url;
            }
            if (subscribed(c, ch.url)) return L.t("Ви вже підписані на ") + ch.title;
            ch.time = System.currentTimeMillis();
            List<Item> l = list(c);
            l.add(ch);
            l.sort((a, b) -> a.title.compareToIgnoreCase(b.title));
            Library.save(c, Library.SUBS, l);
            try {
                Library.addFeed(c, Translate.apply(c, fetch(ch)));
            } catch (Exception ignored) { }
            schedule(c);
            return L.t("Підписано на ") + ch.title;
        } catch (Exception e) {
            Journal.add(c, "підписка: помилка " + e);
            return L.t("Не вдалося підписатися. ") + Yt.why(e);
        }
    }

    static void unsubscribe(Context c, Item ch) {
        Library.remove(c, Library.SUBS, ch);
        List<Item> feed = Library.list(c, Library.FEED);
        List<Item> keep = new ArrayList<>();
        for (Item i : feed) {
            if (!(i.channelUrl.equals(ch.url) || (!ch.extra.isEmpty() && i.channelUrl.contains(ch.extra)))) keep.add(i);
        }
        Library.save(c, Library.FEED, keep);
    }

    /** Останні ролики каналу з RSS (до 15). */
    static List<Item> fetch(Item ch) throws Exception {
        String xml = NpDownloader.getText("https://www.youtube.com/feeds/videos.xml?channel_id=" + ch.extra);
        List<Item> out = new ArrayList<>();
        String[] parts = xml.split("<entry>");
        for (int k = 1; k < parts.length; k++) {
            String e = parts[k];
            String id = tag(e, "yt:videoId");
            if (id.isEmpty()) continue;
            Item v = Item.video("https://www.youtube.com/watch?v=" + id, unescape(tag(e, "title")),
                    unescape(tag(e, "name")), "https://www.youtube.com/channel/" + ch.extra, -1);
            if (v.channel.isEmpty()) v.channel = ch.title;
            try {
                v.time = java.time.OffsetDateTime.parse(tag(e, "published")).toInstant().toEpochMilli();
            } catch (Exception ex) {
                v.time = 0;
            }
            v.pub = v.time;
            Matcher vm = Pattern.compile("<media:statistics views=\"(\\d+)\"").matcher(e);
            if (vm.find()) {
                try {
                    v.views = Long.parseLong(vm.group(1));
                } catch (NumberFormatException ignored) { }
            }
            out.add(v);
        }
        return out;
    }

    private static String tag(String s, String name) {
        Matcher m = Pattern.compile("<" + Pattern.quote(name) + ">([\\s\\S]*?)</" + Pattern.quote(name) + ">").matcher(s);
        return m.find() ? m.group(1).trim() : "";
    }

    static String unescape(String s) {
        return s.replace("&lt;", "<").replace("&gt;", ">").replace("&quot;", "\"").replace("&#39;", "'")
                .replace("&apos;", "'").replace("&amp;", "&");
    }

    /** Перевірити всі канали. notify — показати сповіщення про нові. Повертає кількість нових. */
    static int checkAll(Context c, boolean notify) {
        List<Item> subs = list(c);
        List<Item> fresh = new ArrayList<>();
        List<Item> all = new ArrayList<>();
        long now = System.currentTimeMillis();
        boolean changed = false;
        for (Item ch : subs) {
            if (ch.extra.isEmpty()) continue;
            try {
                long last = ch.time;
                long newest = last;
                for (Item v : fetch(ch)) {
                    if (now - v.time < KEEP_MS) all.add(v);
                    if (v.time > last) {
                        fresh.add(v);
                        newest = Math.max(newest, v.time);
                    }
                }
                if (newest != last) {
                    ch.time = newest;
                    changed = true;
                }
            } catch (Exception e) {
                Journal.add(c, "підписки: " + ch.title + " — " + e);
            }
        }
        if (changed) Library.save(c, Library.SUBS, subs);
        Feed.trueTitles(c, all);
        Translate.apply(c, all);
        Library.addFeed(c, all);
        AutoDl.take(c, fresh);
        if (notify && Cfg.notifMode(c) != 2) {
            int n = 0;
            java.util.Set<String> muted = muted(c);
            for (Item v : fresh) {
                if (muted.contains(Item.channelId(v.channelUrl))) continue;
                if (Feed.clean(c, "feed", java.util.Collections.singletonList(v)).isEmpty()) continue;
                if (n++ >= 10) break;
                notifyNew(c, v);
            }
        }
        Journal.add(c, "підписки перевірено: каналів " + subs.size() + ", нових " + fresh.size());
        return fresh.size();
    }

    // ---------- Версія 13: сповіщення окремо для кожного каналу ----------

    private static final String MUTED = "muted_channels";

    static java.util.Set<String> muted(Context c) {
        return new java.util.HashSet<>(Cfg.p(c).getStringSet(MUTED, new java.util.HashSet<>()));
    }

    /** Ідентифікатор каналу UC… за адресою (з адреси або з підписки). */
    static String idFor(Context c, String channelUrl) {
        String id = Item.channelId(channelUrl);
        if (!id.isEmpty()) return id;
        for (Item s : list(c)) if (s.url.equals(channelUrl)) return s.extra;
        return "";
    }

    static boolean isMuted(Context c, String channelUrl) {
        String id = idFor(c, channelUrl);
        return !id.isEmpty() && muted(c).contains(id);
    }

    /** Увімкнути або вимкнути сповіщення від каналу. Повертає true, якщо тепер вимкнені. */
    static boolean toggleMute(Context c, String channelUrl) {
        String id = idFor(c, channelUrl);
        if (id.isEmpty()) return false;
        java.util.Set<String> m = muted(c);
        boolean now = !m.remove(id);
        if (now) m.add(id);
        Cfg.p(c).edit().putStringSet(MUTED, m).apply();
        return now;
    }

    /** Версія 17: окремий тихий канал для «без звуку». */
    static final String CHANNEL_SILENT = "subs_silent";

    static void ensureChannel(Context c) {
        if (Build.VERSION.SDK_INT >= 26) {
            NotificationManager nm = c.getSystemService(NotificationManager.class);
            if (nm != null && nm.getNotificationChannel(CHANNEL_ID) == null) {
                nm.createNotificationChannel(new NotificationChannel(CHANNEL_ID, L.t("Нові відео з підписок"),
                        NotificationManager.IMPORTANCE_DEFAULT));
            }
            if (nm != null && nm.getNotificationChannel(CHANNEL_SILENT) == null) {
                NotificationChannel ch = new NotificationChannel(CHANNEL_SILENT, L.t("Нові відео з підписок, без звуку"),
                        NotificationManager.IMPORTANCE_LOW);
                ch.setSound(null, null);
                ch.enableVibration(false);
                nm.createNotificationChannel(ch);
            }
        }
    }

    /** Зараз тихі години: сповіщення приходить, але без звуку. */
    private static boolean quietNow(Context c) {
        return quiet(Cfg.p(c).getInt("quiet_from", -1), Cfg.p(c).getInt("quiet_to", -1),
                java.util.Calendar.getInstance().get(java.util.Calendar.HOUR_OF_DAY));
    }

    static boolean quiet(int from, int to, int hour) {
        if (from < 0 || to < 0 || from == to) return false;
        return from < to ? hour >= from && hour < to : hour >= from || hour < to;
    }

    private static void notifyNew(Context c, Item v) {
        try {
            ensureChannel(c);
            Intent open = new Intent(c, MainActivity.class)
                    .setAction("ua.nika.playstream.OPEN_" + Item.videoId(v.url))
                    .putExtra("play_url", v.url).putExtra("play_title", v.title)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_SINGLE_TOP);
            PendingIntent pi = PendingIntent.getActivity(c, v.url.hashCode(), open,
                    PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
            NotificationCompat.Builder b = new NotificationCompat.Builder(c, Cfg.notifMode(c) == 1 || quietNow(c) ? CHANNEL_SILENT : CHANNEL_ID)
                    .setSmallIcon(R.drawable.ic_stat)
                    .setContentTitle(v.channel + L.t(": нове відео"))
                    .setContentText(v.title)
                    .setTicker(v.channel + L.t(": нове відео. ") + v.title)
                    .setStyle(new NotificationCompat.BigTextStyle().bigText(v.title))
                    .setContentIntent(pi)
                    .setAutoCancel(true);
            NotificationManager nm = (NotificationManager) c.getSystemService(Context.NOTIFICATION_SERVICE);
            nm.notify(v.url.hashCode(), b.build());
        } catch (Exception e) {
            Journal.add(c, "сповіщення: " + e);
        }
    }

    /** Запланувати фонову перевірку за налаштуванням (або скасувати). */
    static void schedule(Context c) {
        WorkManager wm = WorkManager.getInstance(c.getApplicationContext());
        int m = Cfg.subMinutes(c);
        if (m <= 0 || list(c).isEmpty()) {
            wm.cancelUniqueWork(WORK);
            return;
        }
        PeriodicWorkRequest r = new PeriodicWorkRequest.Builder(SubsWorker.class, Math.max(15, m), TimeUnit.MINUTES)
                .setConstraints(new Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
                .build();
        wm.enqueueUniquePeriodicWork(WORK, ExistingPeriodicWorkPolicy.UPDATE, r);
    }
}
