package ua.nika.playstream;

import android.app.Activity;
import android.content.Intent;
import android.os.Bundle;
import android.widget.Toast;

/**
 * Команди без вікна — для Ніки, Ніки SmartKey і ярликів: grати/пауза, ±10 с, наступний, попередній, повтор,
 * що грає. Голосовий пошук, повний екран і маленьке вікно відкривають програму.
 * Дія інтенту: ua.nika.playstream.cmd.PLAY, .NEXT, .PREV, .BACK10, .FWD10, .REPEAT, .INFO, .VOICE, .FULL, .PIP
 * (або додаткове поле "cmd" з тими самими словами).
 */
public class CommandActivity extends Activity {
    static final String PREFIX = "ua.nika.playstream.cmd.";

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        L.init(this);
        try {
            run(getIntent());
        } catch (Throwable e) {
            Journal.add(this, "команда: помилка " + e);
        }
        finish();
    }

    static String cmdOf(Intent i) {
        if (i == null) return "";
        String c = i.getStringExtra("cmd");
        if (c == null || c.isEmpty()) {
            String a = i.getAction();
            c = a != null && a.startsWith(PREFIX) ? a.substring(PREFIX.length()) : "";
        }
        return c.trim().toUpperCase(java.util.Locale.ROOT);
    }

    private void run(Intent i) {
        String cmd = cmdOf(i);
        Journal.add(this, "команда ззовні: " + cmd);
        Engine.player(this);
        switch (cmd) {
            case "PLAY":
                Engine.toggle(this);
                break;
            case "NEXT":
                Engine.next();
                break;
            case "PREV":
                Engine.prev();
                break;
            case "BACK10":
                Engine.step(this, -1);
                break;
            case "FWD10":
                Engine.step(this, 1);
                break;
            case "REPEAT":
                toast(Engine.toggleRepeat(this) ? L.t("Повтор увімкнено") : L.t("Повтор вимкнено"));
                break;
            case "MODE":
                Cfg.put(this, Cfg.MODE, Cfg.audio(this) ? "video" : "audio");
                Engine.reloadForMode(this);
                toast(Cfg.audio(this) ? L.t("Режим аудіо") : L.t("Режим відео"));
                break;
            case "MUTE":
                toast(Engine.toggleMute(this) ? L.t("Звук вимкнено") : L.t("Звук увімкнено"));
                break;
            case "INFO":
                toast(Engine.info());
                break;
            case "CHAPTER_NEXT":
                Plus.chapterStep(1);
                break;
            case "CHAPTER_PREV":
                Plus.chapterStep(-1);
                break;
            case "VOICE":
            case "FULL":
            case "PIP":
            case "SEARCH":
            case "MENU":
            case "SLEEP":
                startActivity(new Intent(this, MainActivity.class).putExtra("cmd", cmd)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_SINGLE_TOP));
                break;
            default:
                startActivity(new Intent(this, MainActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        }
    }

    private void toast(String text) {
        if (Engine.ui != null) Engine.say(text);
        else Toast.makeText(getApplicationContext(), text, Toast.LENGTH_LONG).show();
    }
}
