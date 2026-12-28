package ua.nika.playstream;

import android.content.Context;

import androidx.annotation.NonNull;
import androidx.work.Constraints;
import androidx.work.Data;
import androidx.work.ExistingWorkPolicy;
import androidx.work.NetworkType;
import androidx.work.OneTimeWorkRequest;
import androidx.work.WorkManager;
import androidx.work.Worker;
import androidx.work.WorkerParameters;

import java.util.List;
import java.util.Map;

/** Автозавантаження нових відео з вибраних каналів. Працює у фоні через WorkManager, без окремої служби. */
public class AutoDl extends Worker {
    public AutoDl(@NonNull Context c, @NonNull WorkerParameters p) {
        super(c, p);
    }

    static boolean video(Context c) {
        return Cfg.p(c).getBoolean("autodl_video", false);
    }

    static boolean wifi(Context c) {
        return Cfg.p(c).getBoolean("autodl_wifi", true);
    }

    /** Нові ролики після перевірки підписок: поставити в чергу ті, чиї канали вибрано (не більше 10 за раз). */
    static void take(Context c, List<Item> fresh) {
        Map<String, String> on = Feed.map(c, Feed.AUTODL);
        if (on.isEmpty()) return;
        int n = 0;
        for (Item v : fresh) {
            if (!on.containsKey(Item.channelId(v.channelUrl))) continue;
            if (n++ >= 10) break;
            Data d = new Data.Builder().putString("url", v.url).putString("title", v.title).putString("orig", v.orig)
                    .putString("channel", v.channel).putString("curl", v.channelUrl).build();
            OneTimeWorkRequest r = new OneTimeWorkRequest.Builder(AutoDl.class).setInputData(d)
                    .setConstraints(new Constraints.Builder().setRequiredNetworkType(wifi(c) ? NetworkType.UNMETERED : NetworkType.CONNECTED).build())
                    .build();
            WorkManager.getInstance(c.getApplicationContext()).enqueueUniqueWork("autodl-" + Item.videoId(v.url), ExistingWorkPolicy.KEEP, r);
        }
        if (n > 0) Journal.add(c, "автозавантаження: у черзі " + Math.min(n, 10));
    }

    @NonNull
    @Override
    public Result doWork() {
        Context c = getApplicationContext();
        L.init(c);
        Data d = getInputData();
        Item it = Item.video(d.getString("url"), d.getString("title"), d.getString("channel"), d.getString("curl"), -1);
        if (d.getString("orig") != null) it.orig = d.getString("orig");
        for (Item x : Library.list(c, Library.DOWNLOADS)) {
            if (Item.videoId(x.url).equals(Item.videoId(it.url))) return Result.success();
        }
        try {
            DownloadService.quietly(c, it, video(c));
            return Result.success();
        } catch (Throwable e) {
            Journal.add(c, "автозавантаження: " + it.url + " " + e);
            return getRunAttemptCount() < 3 ? Result.retry() : Result.failure();
        }
    }
}
