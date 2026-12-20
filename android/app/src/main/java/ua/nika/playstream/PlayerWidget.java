package ua.nika.playstream;

import android.app.PendingIntent;
import android.appwidget.AppWidgetManager;
import android.appwidget.AppWidgetProvider;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.widget.RemoteViews;

/** Версія 47 / 23: віджет «Програвач»: що грає і кнопки «Попередній», «Грати / пауза», «Наступний». */
public class PlayerWidget extends AppWidgetProvider {

    @Override
    public void onUpdate(Context c, AppWidgetManager m, int[] ids) {
        RemoteViews v = views(c);
        for (int id : ids) m.updateAppWidget(id, v);
    }

    /** Оновити всі віджети (що грає, грати чи пауза). */
    static void refresh(Context c) {
        if (c == null) return;
        try {
            AppWidgetManager m = AppWidgetManager.getInstance(c);
            int[] ids = m.getAppWidgetIds(new ComponentName(c, PlayerWidget.class));
            if (ids == null || ids.length == 0) return;
            RemoteViews v = views(c);
            for (int id : ids) m.updateAppWidget(id, v);
        } catch (Throwable ignored) { }
    }

    /** Команда програмі (та сама, що в ярликах): PLAY, NEXT, PREV, SEARCH, VOICE. */
    static PendingIntent cmd(Context c, String cmd, int req) {
        Intent i = new Intent(c, CommandActivity.class).putExtra("cmd", cmd)
                .setAction("ua.nika.playstream.widget." + cmd)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        return PendingIntent.getActivity(c, req, i, PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
    }

    static PendingIntent openApp(Context c, int req) {
        Intent i = new Intent(c, MainActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_SINGLE_TOP);
        return PendingIntent.getActivity(c, req, i, PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
    }

    private static RemoteViews views(Context c) {
        L.init(c);
        RemoteViews v = new RemoteViews(c.getPackageName(), R.layout.widget_player);
        Item it = Engine.current();
        String title = it == null || it.title.isEmpty() ? c.getString(R.string.app_name) : it.title;
        boolean playing = Engine.playing();
        v.setTextViewText(R.id.w_title, title);
        v.setContentDescription(R.id.w_title, (playing ? L.t("Грає: ") : "") + title + ". " + L.t("Відкрити програму"));
        v.setImageViewResource(R.id.w_play, playing ? android.R.drawable.ic_media_pause : android.R.drawable.ic_media_play);
        v.setContentDescription(R.id.w_play, playing ? L.t("Пауза") : L.t("Грати"));
        v.setContentDescription(R.id.w_prev, L.t("Попередній"));
        v.setContentDescription(R.id.w_next, L.t("Наступний"));
        v.setOnClickPendingIntent(R.id.w_title, openApp(c, 110));
        v.setOnClickPendingIntent(R.id.w_prev, cmd(c, "PREV", 111));
        v.setOnClickPendingIntent(R.id.w_play, cmd(c, "PLAY", 112));
        v.setOnClickPendingIntent(R.id.w_next, cmd(c, "NEXT", 113));
        return v;
    }
}
