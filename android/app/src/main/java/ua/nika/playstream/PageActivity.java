package ua.nika.playstream;

import android.app.Activity;
import android.graphics.Color;
import android.os.Build;
import android.os.Bundle;
import android.view.KeyEvent;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;

/**
 * Версія 54: ролик, який YouTube дає лише після входу (18+). Грає справжня сторінка YouTube з акаунтом людини
 * (вхід із LoginActivity), унизу — наші кнопки. Клавіші: 5 — пауза, 4 і 6 — на 10 секунд назад і вперед.
 */
public class PageActivity extends Activity implements YtPage.Cb {
    private YtPage page;
    private Button bPlay;
    private TextView info;
    private long began;
    private boolean told, hinted, ended, ad;

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        L.init(this);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(Color.rgb(16, 32, 56));
        info = new TextView(this);
        info.setTextColor(Color.WHITE);
        info.setTextSize(18);
        info.setPadding(24, 16, 24, 16);
        String t = getIntent().getStringExtra("title");
        info.setText(t == null || t.isEmpty() ? "YouTube" : t);
        if (Build.VERSION.SDK_INT >= 28) info.setAccessibilityHeading(true);
        root.addView(info);
        FrameLayout box = new FrameLayout(this);
        root.addView(box, new LinearLayout.LayoutParams(-1, 0, 1));
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        button(row, L.t("Назад 10 с"), () -> seek(-10000));
        bPlay = button(row, L.t("Грати"), this::toggle);
        button(row, L.t("Вперед 10 с"), () -> seek(10000));
        button(row, L.t("Закрити"), this::finish);
        root.addView(row, new LinearLayout.LayoutParams(-1, -2));
        setContentView(root);

        String id = getIntent().getStringExtra("id");
        if (id == null || !id.matches("[A-Za-z0-9_-]{11}")) {
            finish();
            return;
        }
        try {
            page = new YtPage(this, this);
        } catch (Throwable e) {
            Journal.add(this, "сторінка YouTube не створилася: " + e);
            android.widget.Toast.makeText(this, L.t("На цьому телефоні сторінка YouTube не відкривається. Оновіть Android System WebView."),
                    android.widget.Toast.LENGTH_LONG).show();
            finish();
            return;
        }
        box.addView(page.view(), new FrameLayout.LayoutParams(-1, -1));
        began = System.currentTimeMillis();
        say(L.t("Відкриваю на сторінці YouTube"));
        page.open(id, getIntent().getLongExtra("start", 0));
        bPlay.requestFocus();
    }

    private Button button(LinearLayout row, String text, Runnable r) {
        Button x = new Button(this);
        x.setAllCaps(false);
        x.setText(text);
        x.setOnClickListener(v -> r.run());
        row.addView(x, new LinearLayout.LayoutParams(0, -2, 1));
        return x;
    }

    private void say(String s) {
        info.announceForAccessibility(s);
    }

    private void toggle() {
        if (page == null) return;
        if (page.isPlaying()) page.pause();
        else page.play();
    }

    private void seek(long ms) {
        if (page != null) page.seekBy(ms);
    }

    @Override
    public void state(YtPage.State s) {
        bPlay.setText(s.playing ? L.t("Пауза") : L.t("Грати"));
        if (s.ad && !ad) say(L.t("Спершу йде реклама YouTube"));
        ad = s.ad;
        if (s.started && !s.ad && !told) {
            told = true;
            say(L.t("Грає: ") + info.getText());
        }
        if (!s.started && !hinted && System.currentTimeMillis() - began > 9000) {
            hinted = true;
            if ("LOGIN_REQUIRED".equals(s.status)) {
                say(L.t("YouTube не пускає до цього ролика. Перевірте вік в акаунті або вийдіть і ввійдіть ще раз: Налаштування, Акаунт YouTube.") + " " + s.why);
            } else if ("UNPLAYABLE".equals(s.status) || "ERROR".equals(s.status)) {
                say(L.t("Ролик недоступний.") + " " + s.why);
            } else {
                say(L.t("Ролик ще не почався. Якщо сторінка YouTube просить згоди на перегляд, натисніть на ній кнопку згоди, потім «Грати»."));
            }
        }
        boolean e = s.ended && !s.ad;
        if (e && !ended) say(L.t("Ролик закінчився"));
        ended = e;
    }

    @Override
    public void gone(String why) {
        page = null;
        android.widget.Toast.makeText(this, L.t("Сторінка YouTube закрилася, можливо, замало пам'яті. Відкрийте ролик ще раз."),
                android.widget.Toast.LENGTH_LONG).show();
        finish();
    }

    @Override
    public boolean dispatchKeyEvent(KeyEvent e) {
        int k = e.getKeyCode();
        boolean mine = k == KeyEvent.KEYCODE_4 || k == KeyEvent.KEYCODE_5 || k == KeyEvent.KEYCODE_6
                || k == KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE || k == KeyEvent.KEYCODE_HEADSETHOOK;
        if (!mine) return super.dispatchKeyEvent(e);
        if (e.getAction() == KeyEvent.ACTION_DOWN) {
            if (k == KeyEvent.KEYCODE_4) seek(-10000);
            else if (k == KeyEvent.KEYCODE_6) seek(10000);
            else if (e.getRepeatCount() == 0) toggle();
        }
        return true;
    }

    @Override
    protected void onDestroy() {
        if (page != null) page.close();
        page = null;
        super.onDestroy();
    }
}
