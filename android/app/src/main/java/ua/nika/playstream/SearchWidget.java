package ua.nika.playstream;

import android.appwidget.AppWidgetManager;
import android.appwidget.AppWidgetProvider;
import android.content.Context;
import android.widget.RemoteViews;

/** Версія 47 / 23: віджет «Пошук»: відкрити пошук або голосовий пошук одним дотиком. */
public class SearchWidget extends AppWidgetProvider {

    @Override
    public void onUpdate(Context c, AppWidgetManager m, int[] ids) {
        L.init(c);
        RemoteViews v = new RemoteViews(c.getPackageName(), R.layout.widget_search);
        v.setTextViewText(R.id.w_search, L.t("Пошук"));
        v.setContentDescription(R.id.w_search, L.t("Пошук") + ", " + c.getString(R.string.app_name));
        v.setTextViewText(R.id.w_voice, L.t("Голосом"));
        v.setContentDescription(R.id.w_voice, L.t("Голосовий пошук") + ", " + c.getString(R.string.app_name));
        v.setOnClickPendingIntent(R.id.w_search, PlayerWidget.cmd(c, "SEARCH", 121));
        v.setOnClickPendingIntent(R.id.w_voice, PlayerWidget.cmd(c, "VOICE", 122));
        for (int id : ids) m.updateAppWidget(id, v);
    }
}
