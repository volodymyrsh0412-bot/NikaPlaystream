package ua.nika.playstream;

import android.content.Context;

import androidx.annotation.NonNull;
import androidx.work.Worker;
import androidx.work.WorkerParameters;

/** Фонова перевірка нових відео з підписок (WorkManager). */
public class SubsWorker extends Worker {
    public SubsWorker(@NonNull Context c, @NonNull WorkerParameters p) {
        super(c, p);
    }

    @NonNull
    @Override
    public Result doWork() {
        L.init(getApplicationContext());
        try {
            Subs.checkAll(getApplicationContext(), true);
        } catch (Exception e) {
            Journal.add(getApplicationContext(), "перевірка підписок: " + e);
        }
        return Result.success();
    }
}
