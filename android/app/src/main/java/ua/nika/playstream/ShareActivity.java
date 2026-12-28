package ua.nika.playstream;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.os.Bundle;
import android.widget.Toast;

/**
 * «Поділитися» з TikTok, YouTube та інших програм: маленьке вікно поверх тієї програми.
 * «Завантажити» — вікно зникає одразу, завантаження йде у фоні, у кінці Ніка скаже «Завантажено».
 */
public class ShareActivity extends Activity {
    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        L.init(this);
        Intent i = getIntent();
        String text = null;
        if (i != null && Intent.ACTION_SEND.equals(i.getAction())) text = i.getStringExtra(Intent.EXTRA_TEXT);
        else if (i != null && i.getData() != null) text = i.getData().toString();
        String url = MainActivity.findUrl(text);
        if (url == null) {
            toast(L.t("Посилання не знайдено. Скопіюйте посилання на ролик і натисніть «Вставити посилання»."));
            finish();
            return;
        }
        Journal.add(this, "поділились посиланням: " + url);
        if (!Tik.is(url)) {
            String type = Yt.linkType(url);
            if ("channel".equals(type) || "playlist".equals(type)) {
                startActivity(new Intent(this, MainActivity.class).putExtra("open_link", url)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_SINGLE_TOP));
                finish();
                return;
            }
            if (!"stream".equals(type)) {
                toast(L.t("Цей сайт поки не підтримується."));
                finish();
                return;
            }
        }
        if (android.os.Build.VERSION.SDK_INT < 29 && checkSelfPermission(android.Manifest.permission.WRITE_EXTERNAL_STORAGE)
                != android.content.pm.PackageManager.PERMISSION_GRANTED) {
            // Старий Android: дозвіл на пам'ять питає головне вікно.
            startActivity(new Intent(this, MainActivity.class).putExtra("open_link", url)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_SINGLE_TOP));
            finish();
            return;
        }
        Item it = Item.video(url, "", "", "", -1);
        String[] names = {L.t("Грати"), L.t("Завантажити відео"), L.t("Завантажити аудіо")};
        AlertDialog d = new AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                .setTitle(L.t("Ніка Плейстрім") + ": " + DownloadService.sourceOf(url))
                .setItems(names, (x, w) -> {
                    if (w == 0) {
                        startActivity(new Intent(this, MainActivity.class).putExtra("play_url", url)
                                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_SINGLE_TOP));
                    } else {
                        DownloadService.start(this, it, w == 1);
                        toast(L.t("Завантаження почалося. Коли закінчиться, я скажу."));
                        // Один раз попросити роботу без обмежень батареї, щоб завантаження не обривалось у фоні.
                        if (!Cfg.batteryFree(this) && !Cfg.p(this).getBoolean("asked_battery", false)) {
                            Cfg.put(this, "asked_battery", true);
                            Cfg.askBatteryFree(this);
                        }
                    }
                    finish();
                })
                .setNegativeButton(L.t("Закрити"), (x, w) -> finish())
                .setOnCancelListener(x -> finish())
                .create();
        d.show();
    }

    private void toast(String t) {
        Toast.makeText(getApplicationContext(), t, Toast.LENGTH_LONG).show();
    }
}
