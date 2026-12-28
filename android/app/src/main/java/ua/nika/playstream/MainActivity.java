package ua.nika.playstream;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.app.PictureInPictureParams;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.ActivityInfo;
import android.content.pm.PackageManager;
import android.content.res.Configuration;
import android.graphics.Color;
import android.os.Build;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.speech.RecognizerIntent;
import android.text.InputType;
import android.util.Rational;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.view.accessibility.AccessibilityEvent;
import android.view.accessibility.AccessibilityManager;
import android.view.accessibility.AccessibilityNodeInfo;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputMethodManager;
import android.widget.AbsListView;
import android.widget.ArrayAdapter;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.TextView;
import android.widget.Toast;

import androidx.core.view.ViewCompat;
import androidx.media3.ui.AspectRatioFrameLayout;
import androidx.media3.ui.PlayerView;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.Locale;

/** Головне вікно: вкладки зверху, список роликів посередині, керування знизу. */
public class MainActivity extends Activity implements Engine.Ui {
    private static final int T_HOME = 0, T_DISCOVER = 1, T_SHORTS = 2, T_SUBS = 3, T_NOTIF = 4, T_LIB = 5, T_SET = 6;
    private static final String[] TABS = {"Головна", "Домашня сторінка", "Shorts", "Підписки", "Сповіщення", "Бібліотека", "Налаштування"};
    private static final int REQ_VOICE = 11;
    /** Версія 13: вхід в акаунт і імпорт підписок з файла. */
    private static final int REQ_LOGIN = 12, REQ_IMPORT = 13;
    /** Версія 54: ролик, який відкрити після входу. */
    private Item pageItem;
    private long pageStart;

    private final Handler main = new Handler(Looper.getMainLooper());
    final PlusUi plus = new PlusUi(this);

    private LinearLayout content;
    private FrameLayout playerBox;
    private PlayerView playerView;
    private TextView hdrTabs, hdrList, hdrCtl, nowText;
    /** 1 і 3 переводять фокус по вкладках, не відкриваючи їх (відкриває утримання 5). */
    private boolean tabCursor = false;
    private final Button[] tabBtn = new Button[TABS.length];
    private LinearLayout searchRow, ctlRow1, ctlRow2;
    private EditText searchEdit;
    private ListView listView;
    private Button bPlay, bFull, bPip, bMute, bEq, bSearch, bPaste;
    /** Версія 8: кнопка-значок «на весь екран» у кутку відео. */
    private android.widget.ImageButton bFullIcon;
    /** На весь екран увімкнено поворотом телефона (тоді поворот назад вимикає). */
    private boolean fullByRotation = false;
    private int lastOrientation = Configuration.ORIENTATION_UNDEFINED;
    private boolean controlsShown = true;
    static final int[] HIDE_DELAYS = {2, 3, 5, 10, 15, 0};
    /** Версія 10: 0 — автоматично (на кнопковому телефоні сховані), 1 — завжди показувати, 2 — ховати. */
    static final String[] CTL_NAMES = {"автоматично: на кнопковому телефоні сховані", "завжди показувати", "ховати"};

    private int tab = T_HOME;
    /** Версія 10: Головна, якою вона була, поки відкрита інша вкладка (щоб «Назад» повернув на те саме місце). */
    private State homeSt;
    private final Deque<State> homeBack = new ArrayDeque<>();
    private boolean full = false;
    private boolean inPip = false;
    private boolean started = false;

    /** Поточний список. */
    private static final class State {
        String title = "";
        final List<Item> items = new ArrayList<>();
        Yt.More more;
        int pos = 0;
        /** Що це за список (щоб оновити після змін): lib:saved, subs, settings тощо. */
        String key = "";
    }

    private State st = new State();
    private final Deque<State> back = new ArrayDeque<>();
    private ArrayAdapter<Item> adapter;
    private int loadToken = 0;

    // ---------- Створення вікна ----------

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        L.init(this);
        loadPalette(this);
        buildUi();
        main.postDelayed(this::whatsNewOnce, 2500);
        Engine.player(this);
        playerView.setPlayer(Engine.player(this));
        Engine.bg.execute(() -> {
            try {
                Yt.init(this);
            } catch (Throwable e) {
                Journal.add(this, "ініціалізація: " + e);
            }
        });
        Subs.schedule(this);
        // Версія 13: підготувати сховище входу в головному потоці (потім його читають фонові завдання).
        if (Acct.on(this)) Acct.cookies();
        if (Build.VERSION.SDK_INT >= 33 && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS}, 1);
        }
        Updater.autoCheck(this, this::say);
        // Версія 51 / 27: модель перекладу мовою назв — сама, через Wi-Fi, якщо її ще немає.
        Translate.autoModel(this);
        selectTab(T_HOME, false);
        askModeThen(() -> {
            applyMode();
            if (!handleIntent(getIntent()) && !Engine.hasMedia() && Cfg.resume(this)) {
                if (Engine.resumeLast(this, true)) say(L.t("Продовжую: ") + Cfg.p(this).getString(Cfg.LAST_TITLE, ""));
            }
        });
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        handleIntent(intent);
    }

    /** Ролик зі сповіщення або команда з Ніки. */
    private boolean handleIntent(Intent i) {
        if (i == null) return false;
        if (i.getBooleanExtra("install_update", false)) {
            i.removeExtra("install_update");
            Updater.check(this, true, this::say);
            return false;
        }
        String link = i.getStringExtra("open_link");
        if (link != null) {
            i.removeExtra("open_link");
            main.postDelayed(() -> openLink(link), 300);
            return true;
        }
        if (Intent.ACTION_SEND.equals(i.getAction())) {
            String text = i.getStringExtra(Intent.EXTRA_TEXT);
            i.setAction(null);
            if (text != null) {
                main.postDelayed(() -> openLink(text), 300);
                return true;
            }
        }
        if (Intent.ACTION_VIEW.equals(i.getAction()) && i.getData() != null) {
            String text = i.getData().toString();
            i.setAction(null);
            main.postDelayed(() -> openLink(text), 300);
            return true;
        }
        String url = i.getStringExtra("play_url");
        if (url != null && !url.isEmpty()) {
            i.removeExtra("play_url");
            Engine.playOne(this, Item.video(url, i.getStringExtra("play_title"), "", "", -1));
            return true;
        }
        String cmd = CommandActivity.cmdOf(i);
        i.removeExtra("cmd");
        switch (cmd) {
            case "VOICE": main.postDelayed(this::voice, 400); return false;
            case "SEARCH": openSearch(); return false;
            case "FULL": toggleFull(); return false;
            case "PIP": enterPip(); return false;
            case "MENU": main.postDelayed(plus::menu, 400); return false;
            case "SLEEP": main.postDelayed(plus::sleepMenu, 400); return false;
            default: return false;
        }
    }

    private int dp(int v) {
        return (int) TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v, getResources().getDisplayMetrics());
    }

    // Кольори України: синій і жовтий.
    static int BLUE = Color.rgb(0, 87, 183), YELLOW = Color.rgb(255, 215, 0),
            BG = Color.rgb(10, 22, 40), BLUE_DARK = Color.rgb(0, 58, 122);

    /** Версія 47 / 23: кольори кнопок і значків. Перший — «Україна» (синій і жовтий), як було. */
    static final String PAL_PREF = "palette";
    private static final String[] PAL_KEYS = {"ua", "forest", "night", "sky", "sunset"};
    private static final String[] PAL_NAMES = {"Україна: синій і жовтий", "Ліс: зелені", "Ніч: сріблясті",
            "Небо: блакитні", "Захід сонця: теплі"};
    private static final int[][] PAL = {
            {Color.rgb(0, 87, 183), Color.rgb(255, 215, 0), Color.rgb(10, 22, 40), Color.rgb(0, 58, 122)},
            {Color.rgb(30, 110, 55), Color.rgb(205, 235, 130), Color.rgb(8, 28, 16), Color.rgb(18, 72, 36)},
            {Color.rgb(60, 70, 110), Color.rgb(225, 230, 245), Color.rgb(8, 10, 22), Color.rgb(36, 42, 72)},
            {Color.rgb(25, 125, 215), Color.rgb(255, 255, 255), Color.rgb(10, 36, 64), Color.rgb(14, 84, 150)},
            {Color.rgb(185, 70, 50), Color.rgb(255, 205, 130), Color.rgb(36, 14, 18), Color.rgb(125, 45, 35)}};

    static void loadPalette(Context c) {
        int i = indexOf(PAL_KEYS, Cfg.p(c).getString(PAL_PREF, "ua"));
        if (i < 0) i = 0;
        BLUE = PAL[i][0];
        YELLOW = PAL[i][1];
        BG = PAL[i][2];
        BLUE_DARK = PAL[i][3];
    }

    /** Кнопка: синя з жовтим написом; у фокусі або вибрана — жовта з синім. */
    private void style(Button b, boolean selected) {
        android.graphics.drawable.GradientDrawable normal = new android.graphics.drawable.GradientDrawable();
        normal.setCornerRadius(dp(12));
        normal.setColor(selected ? YELLOW : BLUE);
        normal.setStroke(dp(1), selected ? BLUE : Color.rgb(90, 140, 210));
        android.graphics.drawable.GradientDrawable focused = new android.graphics.drawable.GradientDrawable();
        focused.setCornerRadius(dp(12));
        focused.setColor(YELLOW);
        focused.setStroke(dp(3), Color.WHITE);
        android.graphics.drawable.GradientDrawable pressed = new android.graphics.drawable.GradientDrawable();
        pressed.setCornerRadius(dp(12));
        pressed.setColor(BLUE_DARK);
        android.graphics.drawable.StateListDrawable sl = new android.graphics.drawable.StateListDrawable();
        sl.addState(new int[]{android.R.attr.state_pressed}, pressed);
        sl.addState(new int[]{android.R.attr.state_focused}, focused);
        sl.addState(new int[]{}, normal);
        b.setBackground(sl);
        int[][] states = {{android.R.attr.state_pressed}, {android.R.attr.state_focused}, {}};
        int[] colors = {YELLOW, BLUE, selected ? BLUE : YELLOW};
        android.content.res.ColorStateList csl = new android.content.res.ColorStateList(states, colors);
        b.setTextColor(csl);
        b.setCompoundDrawableTintList(csl);
    }

    private android.widget.ImageView bgView;
    static final String BG_PREF = "bg";
    private static final String[] BG_KEYS = {"none", "wheat", "carpathians", "flag", "sky", "night", "sunset", "forest",
            "sea", "winter"};
    private static final String[] BG_NAMES = {"Без фону", "Пшеничне поле", "Карпати", "Прапор з тризубом",
            "Денне небо з хмарами", "Нічне небо із зорями", "Захід сонця", "Ліс", "Море", "Зимові гори"};

    /** Фоновий малюнок, напівпрозорий, щоб написи читались добре. */
    private void applyBackground() {
        String b = Cfg.p(this).getString(BG_PREF, "wheat");
        int res = "carpathians".equals(b) ? R.drawable.bg_carpathians : "flag".equals(b) ? R.drawable.bg_flag
                : "wheat".equals(b) ? R.drawable.bg_wheat
                // Версія 47 / 23: нові фони
                : "sky".equals(b) ? R.drawable.bg_sky : "night".equals(b) ? R.drawable.bg_night
                : "sunset".equals(b) ? R.drawable.bg_sunset : "forest".equals(b) ? R.drawable.bg_forest
                : "sea".equals(b) ? R.drawable.bg_sea : "winter".equals(b) ? R.drawable.bg_winter : 0;
        if (res == 0) {
            bgView.setImageDrawable(null);
            bgView.setVisibility(View.GONE);
        } else {
            bgView.setImageResource(res);
            bgView.setAlpha(0.3f);
            bgView.setVisibility(View.VISIBLE);
        }
    }

    private static final int[] TAB_ICONS = {R.drawable.ic_tab_home, R.drawable.ic_tab_discover, R.drawable.ic_tab_shorts, R.drawable.ic_tab_subs,
            R.drawable.ic_tab_notif, R.drawable.ic_tab_lib, R.drawable.ic_tab_set};

    private TextView heading(String text) {
        TextView t = new TextView(this);
        t.setText(text);
        t.setTextSize(13);
        t.setTextColor(YELLOW);
        t.setPadding(dp(8), dp(2), dp(8), dp(2));
        // Версія 12: підписи зон лише для очей — Ніка їх не читає і на них не зупиняється.
        t.setFocusable(false);
        t.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        return t;
    }

    private Button button(String text, View.OnClickListener l) {
        Button b = new Button(this);
        b.setText(text);
        b.setAllCaps(false);
        b.setTextSize(15);
        b.setOnClickListener(l);
        style(b, false);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-2, -2);
        lp.setMargins(dp(3), dp(3), dp(3), dp(3));
        b.setLayoutParams(lp);
        b.setMinHeight(dp(48));
        return b;
    }

    // ---------- Зони: вкладки, ролики, керування ----------

    /**
     * Зона екрана. Коли скрінрідер гортає жестами, фокус не виходить із зони: у кінці списку він лишається
     * на останньому пункті. В іншу зону — дотиком пальця або клавішами.
     */
    private final class Zone extends LinearLayout {
        final int id;

        Zone(int id) {
            super(MainActivity.this);
            this.id = id;
            setOrientation(VERTICAL);
        }

        @Override
        public boolean onRequestSendAccessibilityEvent(View child, AccessibilityEvent e) {
            if (!zoneEvent(this, child, e)) return false;
            return super.onRequestSendAccessibilityEvent(child, e);
        }
    }

    static final String ZONE_LOCK = "zone_lock";
    private static final int Z_TABS = 1, Z_LIST = 2, Z_CTL = 3;
    private int curZone = -1, hoverZone = -1;
    private long hoverAt = 0, keyAt = 0, allowAt = 0;
    private Zone zTabs, zList, zCtl;
    private int guardFails;
    private boolean guardShown;
    private int devTaps;
    private final Runnable guardRun = new Runnable() {
        @Override
        public void run() {
            guardCheck();
        }
    };

    /**
     * Версія 36: м'яке блокування. Програма відкривається і працює всюди, усі налаштування доступні, але без Ніки
     * (і без ключа) відео й звук не грають. Якщо Ніку вимкнули під час відтворення, ставимо на паузу. Кілька спроб
     * із паузою, щоб перезапуск Ніки не рахувався за її відсутність.
     */
    private void guardCheck() {
        if (isFinishing()) return;
        if (NikaGuard.allowed(this)) {
            guardFails = 0;
            guardShown = false;
        } else if (Engine.playing() && !guardShown) {
            if (++guardFails < 3) {
                main.postDelayed(guardRun, 2000);
                return;
            }
            guardShown = true;
            Engine.pauseNow(this);
            blocked();
        }
        main.postDelayed(guardRun, 10000);
    }

    private boolean blockedOpen;

    @Override
    public void blocked() {
        if (blockedOpen || isFinishing()) return;
        blockedOpen = true;
        say(L.t("Відтворення вимкнено: немає Ніки і ключа."));
        new AlertDialog.Builder(this)
                .setTitle(L.t("Відео й звук не грають"))
                .setMessage(L.t("Відтворення працює, коли на телефоні ввімкнена Ніка або Ніка SmartKey. Тут вони не знайдені чи вимкнені. Усе інше в програмі працює. Щоб слухати без Ніки, потрібен ключ: його можна попросити в розробника просто тут, і програма отримає його сама."))
                .setPositiveButton(L.t("Попросити ключ через інтернет"), (d, w) -> askKey())
                .setNeutralButton(L.t("Ввести ключ"), (d, w) -> enterKey())
                .setNegativeButton(L.t("Закрити"), null)
                .setOnDismissListener(d -> blockedOpen = false)
                .show();
    }

    /** Версія 36: запит ключа через інтернет: ім'я або телефон, строк; розробник підтверджує в боті, ключ приходить сам. */
    private void askKey() {
        if (Activation.pending(this)) {
            say(L.t("Запит уже надіслано розробнику. Чекайте підтвердження, ключ прийде сам."));
            pollKey();
            return;
        }
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(40, 10, 40, 0);
        final EditText name = new EditText(this);
        name.setHint(L.t("Ваше ім'я"));
        name.setSingleLine(true);
        final EditText phone = new EditText(this);
        phone.setHint(L.t("Телефон або Telegram для зв'язку"));
        phone.setSingleLine(true);
        box.addView(name);
        box.addView(phone);
        new AlertDialog.Builder(this).setTitle(L.t("Запит ключа")).setView(box)
                .setPositiveButton(L.t("Далі"), (d, w) -> {
                    final String n = name.getText().toString().trim();
                    final String ph = phone.getText().toString().trim();
                    if (n.isEmpty() && ph.isEmpty()) {
                        say(L.t("Напишіть ім'я або телефон"));
                        return;
                    }
                    choose(L.t("На який строк ключ"), L.all(Activation.TERM_NAMES), 0, k -> sendAsk(n, ph, Activation.TERM_IDS[k]));
                })
                .setNegativeButton(L.t("Скасувати"), null).show();
    }

    private void sendAsk(String n, String ph, String term) {
        say(L.t("Надсилаю запит…"));
        new Thread(() -> {
            final String err = Activation.ask(this, n, ph, term);
            main.post(() -> {
                if (err == null) {
                    say(L.t("Запит надіслано розробнику. Коли він підтвердить, ключ прийде сам, зазвичай за кілька хвилин. Програму можна не закривати."));
                    refreshSettings();
                    main.removeCallbacks(keyPollRun);
                    main.postDelayed(keyPollRun, 15000);
                } else {
                    say(L.t("Не вдалося надіслати: ") + err);
                }
            });
        }).start();
    }

    private final Runnable keyPollRun = new Runnable() {
        @Override
        public void run() {
            pollKey();
        }
    };

    /** Спитати бота, чи розробник уже відповів; поки чекаємо, питаємо раз на 2 хвилини. */
    private void pollKey() {
        main.removeCallbacks(keyPollRun);
        if (!Activation.pending(this)) return;
        new Thread(() -> {
            final String r = Activation.poll(this);
            main.post(() -> {
                if ("ok".equals(r)) {
                    say(L.t("Ключ отримано. Тепер відео й звук грають на будь-якому скрінрідері."));
                    refreshSettings();
                } else if ("no".equals(r)) {
                    say(L.t("Розробник не підтвердив запит на ключ."));
                    refreshSettings();
                } else if (r.startsWith("err:")) {
                    say(r.substring(4));
                }
                if (started && Activation.pending(this)) main.postDelayed(keyPollRun, 120000);
            });
        }).start();
    }

    private void enterKey() {
        final EditText e = new EditText(this);
        e.setHint(L.t("Вставте ключ"));
        e.setMinLines(3);
        new AlertDialog.Builder(this).setTitle(L.t("Ключ")).setView(e)
                .setPositiveButton(L.t("Прийняти"), (d, w) -> keyEntered(Activation.enter(this, e.getText().toString())))
                .setNeutralButton(L.t("Вставити з буфера"), (d, w) -> {
                    android.content.ClipboardManager cm = (android.content.ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
                    android.content.ClipData cd = cm.getPrimaryClip();
                    String t = cd != null && cd.getItemCount() > 0 && cd.getItemAt(0).getText() != null ? cd.getItemAt(0).getText().toString() : "";
                    keyEntered(Activation.enter(this, t));
                })
                .setNegativeButton(L.t("Скасувати"), null).show();
    }

    /** Версія 38 / 14: ручні смуги еквалайзера: список смуг, у кожній вибір рівня. */
    private void fxBands() {
        int n = SoundFx.bandCount();
        if (n == 0) {
            say(L.t("Підсилення й еквалайзер на цьому телефоні недоступні"));
            return;
        }
        String[] names = new String[n];
        for (int i = 0; i < n; i++) names[i] = SoundFx.bandName(this, i);
        new AlertDialog.Builder(this).setTitle(L.t("Ручне налаштування смуг")).setItems(names, (d, w) -> fxLevel(w))
                .setNegativeButton(L.t("Закрити"), (d, w) -> {
                    if (fxFromPanel) main.post(this::fxPanel);
                }).show();
    }

    // ---------- Версія 39 / 15: еквалайзер біля кнопок керування ----------

    private boolean fxFromPanel = false;

    /** Панель звуку: режим, баси, підсилення, ручні смуги, скидання. У кінці «Закрити» — повертає на кнопку «Еквалайзер». */
    private void fxPanel() {
        Engine.player(this);
        if (!SoundFx.available()) {
            say(L.t("Підсилення й еквалайзер на цьому телефоні недоступні"));
            return;
        }
        fxFromPanel = true;
        final int preset = Math.max(0, Math.min(SoundFx.MANUAL, Cfg.p(this).getInt(SoundFx.K_PRESET, 0)));
        final int bs = SoundFx.bassIndex(this);
        final int gi = SoundFx.gainIndex(this);
        final List<String> names = new ArrayList<>();
        final List<Runnable> acts = new ArrayList<>();
        names.add(L.t("Режим звуку") + ": " + L.t(SoundFx.PRESETS[preset]));
        acts.add(this::fxPickPreset);
        names.add(L.t("Баси") + ": " + (SoundFx.BASS[bs] == 0 ? L.t("Вимкнено") : (SoundFx.BASS[bs] / 10) + "%"));
        acts.add(this::fxPickBass);
        names.add(L.t("Підсилення тихого звуку") + ": " + (SoundFx.GAINS[gi] == 0 ? L.t("Вимкнено") : L.t("+" + SoundFx.GAINS[gi] + " дБ")));
        acts.add(this::fxPickGain);
        if (SoundFx.bandCount() > 0) {
            names.add(L.t("Ручне налаштування смуг"));
            acts.add(this::fxBands);
        }
        names.add(L.t("Скинути звук"));
        acts.add(() -> {
            SoundFx.reset(this);
            say(L.t("Звук скинуто"));
            main.post(this::fxPanel);
        });
        new AlertDialog.Builder(this).setTitle(L.t("Еквалайзер"))
                .setItems(names.toArray(new String[0]), (d, w) -> acts.get(w).run())
                .setNegativeButton(L.t("Закрити"), (d, w) -> {
                    fxFromPanel = false;
                    if (bEq != null && bEq.getVisibility() == View.VISIBLE) main.post(() -> focusView(bEq));
                })
                .setOnCancelListener(d -> fxFromPanel = false)
                .show();
    }

    /** Вибір зі списку для панелі звуку: після вибору чи скасування панель відкривається знову. */
    private void fxChoose(String title, String[] names, int checked, Pick p) {
        new AlertDialog.Builder(this)
                .setTitle(title)
                .setSingleChoiceItems(names, checked, (d, w) -> {
                    d.dismiss();
                    p.pick(w);
                    main.post(this::fxPanel);
                })
                .setNegativeButton(L.t("Скасувати"), (d, w) -> main.post(this::fxPanel))
                .setOnCancelListener(d -> main.post(this::fxPanel))
                .show();
    }

    private void fxPickPreset() {
        String[] names = new String[SoundFx.PRESETS.length - 1];
        for (int i = 0; i < names.length; i++) names[i] = L.t(SoundFx.PRESETS[i]);
        fxChoose(L.t("Режим звуку"), names, Math.min(names.length - 1, Cfg.p(this).getInt(SoundFx.K_PRESET, 0)), idx -> {
            Cfg.put(this, SoundFx.K_PRESET, idx);
            if (idx == 3 && Cfg.p(this).getInt(SoundFx.K_BASS, 0) == 0) Cfg.put(this, SoundFx.K_BASS, 500);
            SoundFx.apply(this);
        });
    }

    private void fxPickBass() {
        String[] names = new String[SoundFx.BASS.length];
        for (int i = 0; i < names.length; i++) names[i] = SoundFx.BASS[i] == 0 ? L.t("Вимкнено") : (SoundFx.BASS[i] / 10) + "%";
        fxChoose(L.t("Баси"), names, SoundFx.bassIndex(this), idx -> {
            Cfg.put(this, SoundFx.K_BASS, SoundFx.BASS[idx]);
            SoundFx.apply(this);
        });
    }

    private void fxPickGain() {
        String[] names = new String[SoundFx.GAINS.length];
        for (int i = 0; i < names.length; i++) names[i] = L.t(SoundFx.GAINS[i] == 0 ? "Вимкнено" : "+" + SoundFx.GAINS[i] + " дБ");
        fxChoose(L.t("Підсилення тихого звуку"), names, SoundFx.gainIndex(this), idx -> {
            Cfg.put(this, SoundFx.K_GAIN, SoundFx.GAINS[idx]);
            SoundFx.apply(this);
        });
    }

    private void fxLevel(int band) {
        int[] db = SoundFx.levelChoices();
        String[] names = new String[db.length];
        int cur = 0, now = SoundFx.levelDb(this, band);
        for (int i = 0; i < db.length; i++) {
            names[i] = (db[i] > 0 ? "+" : "") + db[i] + " " + L.t("дБ");
            if (db[i] <= now) cur = i;
        }
        choose(SoundFx.bandName(this, band), names, cur, k -> {
            SoundFx.setBand(this, band, db[k]);
            main.post(this::fxBands);
        });
    }

    private void keyEntered(String err) {
        say(err == null ? L.t("Дякуємо! ") + Activation.status(this) : err);
        refreshSettings();
    }

    /** Версія 35: 7 натискань на текст «Про програму» вмикають режим розробника. */
    private void devTap(AlertDialog dlg) {
        android.view.View msg = dlg.findViewById(android.R.id.message);
        if (msg == null) return;
        msg.setOnClickListener(v -> {
            if (Cfg.p(this).getBoolean(NikaGuard.DEV, false)) {
                say(L.t("Режим розробника вже увімкнено"));
                return;
            }
            devTaps++;
            if (devTaps >= 7) {
                devTaps = 0;
                Cfg.put(this, NikaGuard.DEV, true);
                say(L.t("Режим розробника увімкнено. У налаштуваннях з'явився пункт про перевірку Ніки"));
            } else if (devTaps >= 4) {
                say(L.t("Ще натискань до режиму розробника: ") + (7 - devTaps));
            }
        });
    }

    private TimeBar timeBar;
    private TextView timeText;
    private final Runnable timeTick = new Runnable() {
        @Override
        public void run() {
            updateTime();
            main.postDelayed(this, 1000);
        }
    };

    /** Версія 10: оновити смужку перемотки і текст «минуло / триває». */
    private void updateTime() {
        if (timeBar == null) return;
        boolean has = Engine.hasMedia();
        long p = has ? Engine.posMs() : 0, d = has ? Engine.durMs() : 0;
        timeBar.set(p, d);
        timeText.setText(has ? TimeBar.fmt(p) + (d > 0 ? " / " + TimeBar.fmt(d) : "") : "");
    }

    private int blockedTo = -1;
    private long blockedAt = 0;

    private boolean zoneEvent(Zone z, View child, AccessibilityEvent e) {
        long now = android.os.SystemClock.uptimeMillis();
        int t = e.getEventType();
        if (t == AccessibilityEvent.TYPE_VIEW_HOVER_ENTER) {
            hoverAt = now;
            hoverZone = z.id;
            return true;
        }
        if (t != AccessibilityEvent.TYPE_VIEW_ACCESSIBILITY_FOCUSED) return true;
        boolean lock = Cfg.p(this).getBoolean(ZONE_LOCK, true);
        boolean byTouch = hoverZone == z.id && now - hoverAt < 1500;
        // Заголовок зони («Вкладки», «Ролики», «Керування») — перехід за заголовками завжди дозволено.
        boolean heading = child == hdrTabs || child == hdrList || child == hdrCtl;
        // Друга спроба поспіль у той самий бік на межі — перейти в сусідню зону.
        boolean again = blockedTo == z.id && now - blockedAt < 2500;
        if (!lock || curZone < 0 || z.id == curZone || byTouch || heading || again
                || now - keyAt < 1500 || now - allowAt < 1500) {
            curZone = z.id;
            blockedTo = -1;
            return true;
        }
        blockedTo = z.id;
        blockedAt = now;
        final String hint = L.t("Кінець. Ще раз — ") + zoneName(z.id);
        main.postDelayed(() -> say(hint), 400);
        View edge = edge(curZone, z.id > curZone);
        if (edge == null) {
            curZone = z.id;
            return true;
        }
        main.post(() -> edge.performAccessibilityAction(AccessibilityNodeInfo.ACTION_ACCESSIBILITY_FOCUS, null));
        return false;
    }

    /** Крайній елемент зони: last — останній, інакше перший (заголовок). */
    private View edge(int zone, boolean last) {
        switch (zone) {
            case Z_TABS:
                return last ? tabBtn[tabBtn.length - 1] : tabBtn[1];
            case Z_LIST:
                if (last) {
                    int n = listView.getChildCount();
                    return n > 0 ? listView.getChildAt(n - 1) : null;
                }
                if (searchRow.getVisibility() == View.VISIBLE) return searchEdit;
                return listView.getChildCount() > 0 ? listView.getChildAt(0) : null;
            case Z_CTL:
                if (!last) return nowText.getVisibility() == View.VISIBLE ? nowText : bPlay;
                LinearLayout row = ctlRow2.getVisibility() == View.VISIBLE ? ctlRow2 : ctlRow1;
                for (int k = row.getChildCount() - 1; k >= 0; k--) {
                    if (row.getChildAt(k).getVisibility() == View.VISIBLE) return row.getChildAt(k);
                }
                return bPlay;
            default:
                return null;
        }
    }

    /** Фокус переходить сам (після пошуку, діалогу) — дозволити зміну зони. */
    private void allowZoneChange() {
        allowAt = android.os.SystemClock.uptimeMillis();
    }

    private void buildUi() {
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        FrameLayout root = new FrameLayout(this);
        root.setBackgroundColor(BG);
        bgView = new android.widget.ImageView(this);
        bgView.setScaleType(android.widget.ImageView.ScaleType.CENTER_CROP);
        bgView.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        root.addView(bgView, new FrameLayout.LayoutParams(-1, -1));
        applyBackground();
        content = new LinearLayout(this);
        content.setOrientation(LinearLayout.VERTICAL);
        root.addView(content, new FrameLayout.LayoutParams(-1, -1));

        playerBox = new FrameLayout(this);
        playerBox.setBackgroundColor(Color.BLACK);
        playerView = new PlayerView(this);
        playerView.setUseController(false);
        playerView.setResizeMode(AspectRatioFrameLayout.RESIZE_MODE_FIT);
        playerView.setFocusable(false);
        playerView.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        playerView.setOnClickListener(v -> showControlsTemporarily());
        playerBox.addView(playerView, new FrameLayout.LayoutParams(-1, -1));
        // Версія 19: в аудіорежимі маленьке вікно показує назву ролика.
        pipTitle = new TextView(this);
        pipTitle.setTextColor(Color.WHITE);
        pipTitle.setTextSize(14);
        pipTitle.setGravity(Gravity.CENTER);
        pipTitle.setPadding(dp(6), dp(6), dp(6), dp(6));
        pipTitle.setMaxLines(4);
        pipTitle.setVisibility(View.GONE);
        playerBox.addView(pipTitle, new FrameLayout.LayoutParams(-1, -1));
        // Версія 8: значок «на весь екран» (квадрат зі стрілками) у правому нижньому куті відео.
        bFullIcon = new android.widget.ImageButton(this);
        bFullIcon.setImageResource(R.drawable.ic_fullscreen);
        bFullIcon.setContentDescription(L.t("На весь екран"));
        android.graphics.drawable.GradientDrawable fb = new android.graphics.drawable.GradientDrawable();
        fb.setColor(Color.argb(140, 0, 0, 0));
        fb.setCornerRadius(dp(8));
        bFullIcon.setBackground(fb);
        bFullIcon.setPadding(dp(10), dp(10), dp(10), dp(10));
        bFullIcon.setOnClickListener(v -> toggleFull());
        FrameLayout.LayoutParams flp = new FrameLayout.LayoutParams(dp(52), dp(52), Gravity.BOTTOM | Gravity.END);
        flp.setMargins(dp(8), dp(8), dp(8), dp(8));
        playerBox.addView(bFullIcon, flp);
        // Версія 24: для скрінрідера в маленькому вікні знизу дві справжні кнопки: «Пауза/Грати» і «Закрити програвач».
        pipStrip = new LinearLayout(this);
        pipStrip.setOrientation(LinearLayout.HORIZONTAL);
        pipStrip.setBackgroundColor(Color.argb(200, 0, 0, 0));
        pipPlayBtn = pipButton();
        pipPlayBtn.setOnClickListener(v -> pipToggle());
        pipCloseBtn = pipButton();
        pipCloseBtn.setText(L.t("Закрити програвач"));
        pipCloseBtn.setContentDescription(L.t("Закрити програвач"));
        pipCloseBtn.setOnClickListener(v -> pipClose());
        pipStrip.addView(pipPlayBtn, new LinearLayout.LayoutParams(0, -1, 1));
        pipStrip.addView(pipCloseBtn, new LinearLayout.LayoutParams(0, -1, 1));
        pipStrip.setVisibility(View.GONE);
        playerBox.addView(pipStrip, new FrameLayout.LayoutParams(-1, dp(44), Gravity.BOTTOM));
        lastOrientation = getResources().getConfiguration().orientation;

        zTabs = new Zone(Z_TABS);
        // Версія 11: замість вкладок — ярлики. Головна — сам список; ярлик відкриває екран поверх неї.
        hdrTabs = heading(L.t("Ярлики"));
        hdrTabs.setVisibility(View.GONE);
        zTabs.addView(hdrTabs);
        // Усі вкладки в один ряд на всю ширину, без прокручування.
        LinearLayout tabsRow = new LinearLayout(this);
        for (int k = 0; k < TABS.length; k++) {
            final int idx = k;
            Button t = button(L.t(TABS[k]), v -> selectTab(idx, true));
            t.setTextSize(12);
            t.setMaxLines(2);
            t.setCompoundDrawablesWithIntrinsicBounds(0, TAB_ICONS[k], 0, 0);
            t.setCompoundDrawablePadding(dp(2));
            t.setPadding(dp(2), dp(4), dp(2), dp(4));
            if (k == T_HOME) t.setVisibility(View.GONE);
            tabBtn[k] = t;
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, -2, 1);
            lp.setMargins(dp(2), dp(2), dp(2), dp(2));
            tabsRow.addView(t, lp);
        }
        zTabs.addView(tabsRow);
        content.addView(zTabs);
        // Версія 9: відео під вкладками; вкладки завжди вгорі, кнопки керування — внизу.
        content.addView(playerBox, new LinearLayout.LayoutParams(-1, 0));

        zList = new Zone(Z_LIST);
        searchRow = new LinearLayout(this);
        searchEdit = new EditText(this);
        searchEdit.setHint(L.t("Що шукати"));
        searchEdit.setContentDescription(L.t("Поле пошуку"));
        searchEdit.setSingleLine(true);
        searchEdit.setInputType(InputType.TYPE_CLASS_TEXT);
        searchEdit.setImeOptions(EditorInfo.IME_ACTION_SEARCH);
        searchEdit.setTextColor(Color.WHITE);
        searchEdit.setHintTextColor(Color.rgb(160, 170, 190));
        searchEdit.setOnEditorActionListener((v, id, ev) -> {
            doSearch(searchEdit.getText().toString());
            return true;
        });
        searchRow.addView(searchEdit, new LinearLayout.LayoutParams(0, -2, 1));
        searchRow.addView(button(L.t("Шукати"), v -> doSearch(searchEdit.getText().toString())));
        // Версія 39 / 15: голосовий пошук поруч із полем пошуку, як на YouTube.
        searchRow.addView(button(L.t("Голосовий пошук"), v -> voice()));
        searchRow.setVisibility(View.GONE);
        zList.addView(searchRow);

        hdrList = heading(L.t("Ролики"));
        zList.addView(hdrList);
        listView = new ListView(this);
        listView.setDivider(new android.graphics.drawable.ColorDrawable(Color.rgb(30, 50, 80)));
        listView.setDividerHeight(dp(1));
        android.graphics.drawable.StateListDrawable sel = new android.graphics.drawable.StateListDrawable();
        sel.addState(new int[]{android.R.attr.state_pressed}, new android.graphics.drawable.ColorDrawable(BLUE_DARK));
        sel.addState(new int[]{android.R.attr.state_focused}, new android.graphics.drawable.ColorDrawable(BLUE));
        listView.setSelector(sel);
        adapter = new ArrayAdapter<Item>(this, 0, new ArrayList<>()) {
            @Override
            public View getView(int position, View convert, ViewGroup parent) {
                TextView t = convert instanceof TextView ? (TextView) convert : new TextView(MainActivity.this);
                Item it = getItem(position);
                boolean group = it != null && it.kind == Item.ACTION && it.extra.startsWith("grp:");
                boolean child = it != null && it.time == -2;
                t.setText(it == null ? "" : it.line());
                t.setTextSize(group ? 19 : 18);
                t.setTextColor(group ? YELLOW : Color.WHITE);
                t.setTypeface(null, group ? android.graphics.Typeface.BOLD : android.graphics.Typeface.NORMAL);
                t.setPadding(dp(child ? 28 : 12), dp(10), dp(12), dp(10));
                t.setMinHeight(dp(48));
                return t;
            }
        };
        listView.setAdapter(adapter);
        listView.setOnItemClickListener((p, v, pos, id) -> click(pos));
        listView.setOnItemLongClickListener((p, v, pos, id) -> {
            menu(pos);
            return true;
        });
        listView.setOnScrollListener(new AbsListView.OnScrollListener() {
            @Override
            public void onScrollStateChanged(AbsListView v, int s) { }

            @Override
            public void onScroll(AbsListView v, int first, int visible, int total) {
                if (total > 0 && first + visible >= total - 3 && st.more != null && !loadingMore
                        && !st.items.isEmpty() && st.items.get(st.items.size() - 1).kind == Item.MORE) {
                    loadMore();
                }
            }
        });
        zList.addView(listView, new LinearLayout.LayoutParams(-1, 0, 1));
        content.addView(zList, new LinearLayout.LayoutParams(-1, 0, 1));

        zCtl = new Zone(Z_CTL);
        hdrCtl = heading(L.t("Керування"));
        zCtl.addView(hdrCtl);
        nowText = new TextView(this);
        nowText.setTextColor(Color.rgb(230, 230, 230));
        nowText.setTextSize(14);
        nowText.setPadding(dp(8), 0, dp(8), 0);
        nowText.setSingleLine(true);
        zCtl.addView(nowText);

        // Версія 10: смужка перемотки з часом (минуло / триває).
        LinearLayout timeRow = new LinearLayout(this);
        timeRow.setOrientation(LinearLayout.HORIZONTAL);
        timeRow.setGravity(android.view.Gravity.CENTER_VERTICAL);
        timeBar = new TimeBar(this);
        timeRow.addView(timeBar, new LinearLayout.LayoutParams(0, dp(40), 1));
        timeText = new TextView(this);
        timeText.setTextColor(Color.rgb(230, 230, 230));
        timeText.setTextSize(13);
        timeText.setPadding(dp(8), 0, dp(8), 0);
        timeText.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        timeRow.addView(timeText, new LinearLayout.LayoutParams(-2, -2));
        zCtl.addView(timeRow);

        ctlRow1 = new LinearLayout(this);
        // Натискання — попередній / наступний ролик; подвійний дотик з утриманням — перемотка.
        Button bPrev = button(L.t("Попередній"), v -> Engine.prev());
        bPrev.setOnLongClickListener(v -> {
            seekStep(-1);
            return true;
        });
        ctlRow1.addView(bPrev, weight());
        bPlay = button(L.t("Грати"), v -> Engine.toggle(this));
        bPlay.setOnLongClickListener(v -> {
            say(Engine.info());
            return true;
        });
        ctlRow1.addView(bPlay, weight());
        Button bNext = button(L.t("Наступний"), v -> Engine.next());
        bNext.setOnLongClickListener(v -> {
            seekStep(1);
            return true;
        });
        ctlRow1.addView(bNext, weight());
        bMute = button(L.t("Без звуку"), v -> say(Engine.toggleMute(this) ? L.t("Звук вимкнено") : L.t("Звук увімкнено")));
        ctlRow1.addView(bMute, weight());
        // Версія 39 / 15: еквалайзер у першому ряду, два ряди по п'ять кнопок, трохи менші.
        bEq = button(L.t("Еквалайзер"), v -> fxPanel());
        ctlRow1.addView(bEq, weight());
        zCtl.addView(ctlRow1);

        ctlRow2 = new LinearLayout(this);
        bSearch = button(L.t("Пошук"), v -> openSearch());
        ctlRow2.addView(bSearch, weight());
        bPaste = button(L.t("Вставити посилання"), v -> pasteLink());
        ctlRow2.addView(bPaste, weight());
        bFull = button(L.t("На весь екран"), v -> toggleFull());
        ctlRow2.addView(bFull, weight());
        bPip = button(L.t("Маленьке вікно"), v -> enterPip());
        ctlRow2.addView(bPip, weight());
        ctlRow2.addView(button(L.t("Меню програвача"), v -> plus.menu()), weight());
        zCtl.addView(ctlRow2);
        for (LinearLayout row : new LinearLayout[]{ctlRow1, ctlRow2}) {
            for (int k = 0; k < row.getChildCount(); k++) {
                View c = row.getChildAt(k);
                if (c instanceof Button) {
                    Button cb = (Button) c;
                    cb.setTextSize(13);
                    cb.setMinHeight(dp(44));
                    cb.setMinimumHeight(dp(44));
                    cb.setMinWidth(0);
                    cb.setMinimumWidth(0);
                    cb.setPadding(dp(2), dp(4), dp(2), dp(4));
                    cb.setMaxLines(2);
                }
            }
        }
        content.addView(zCtl);

        setContentView(root);
        Announce.view = listView;
        applyCtlForReader();
    }

    // ---------- Версія 10: кнопки керування на кнопковому телефоні ----------

    /** Телефон з цифровими клавішами чи стрілками (кнопковий). */
    private boolean keypadPhone() {
        Configuration c = getResources().getConfiguration();
        return c.keyboard == Configuration.KEYBOARD_12KEY || c.navigation == Configuration.NAVIGATION_DPAD;
    }

    /** Сховати кнопки керування й значок «На весь екран» від стрілок і читача екрана (на екрані вони лишаються). */
    private boolean ctlHidden() {
        int m = Cfg.ctlReader(this);
        return m == 2 || (m == 0 && keypadPhone());
    }

    private void applyCtlForReader() {
        boolean h = ctlHidden();
        zCtl.setImportantForAccessibility(h ? View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS : View.IMPORTANT_FOR_ACCESSIBILITY_AUTO);
        zCtl.setDescendantFocusability(h ? ViewGroup.FOCUS_BLOCK_DESCENDANTS : ViewGroup.FOCUS_AFTER_DESCENDANTS);
        bFullIcon.setFocusable(!h);
        bFullIcon.setImportantForAccessibility(h ? View.IMPORTANT_FOR_ACCESSIBILITY_NO : View.IMPORTANT_FOR_ACCESSIBILITY_AUTO);
        View f = getCurrentFocus();
        if (h && f != null && (inside(f, zCtl) || f == bFullIcon)) tabTarget().requestFocus();
    }

    /** Версія 11: ярлик відкритого екрана, а на Головній — перший ярлик (кнопки «Головна» немає). */
    private View tabTarget() {
        return tab == T_HOME ? tabBtn[1] : tabBtn[tab];
    }

    /** Вкладки, крім Головної, — окремий шар: відео й кнопки керування під ним сховані. */
    private boolean layer() {
        return tab != T_HOME && !full;
    }

    private void applyLayer() {
        zCtl.setVisibility((layer() && !Engine.hasMedia()) || inPip ? View.GONE : View.VISIBLE);
        layoutPlayer();
    }

    private LinearLayout.LayoutParams weight() {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, -2, 1);
        lp.setMargins(dp(3), dp(3), dp(3), dp(3));
        return lp;
    }

    // ---------- Режим аудіо / відео ----------

    private void askModeThen(Runnable then) {
        if (!Cfg.mode(this).isEmpty() && Cfg.modeAlways(this)) {
            then.run();
            return;
        }
        LinearLayout box = new LinearLayout(this);
        box.setPadding(dp(20), dp(8), dp(20), 0);
        CheckBox always = new CheckBox(this);
        always.setText(L.t("Завжди так, більше не питати"));
        always.setChecked(true);
        box.addView(always);
        AlertDialog d = new AlertDialog.Builder(this)
                .setTitle(L.t("Аудіо чи відео?"))
                .setMessage(L.t("Аудіо — тільки звук, грає і з вимкненим екраном. Відео — з картинкою. Змінити можна в налаштуваннях."))
                .setView(box)
                .setPositiveButton(L.t("Аудіо"), (x, w) -> {
                    Cfg.put(this, Cfg.MODE, "audio");
                    Cfg.put(this, Cfg.MODE_ALWAYS, always.isChecked());
                    then.run();
                })
                .setNegativeButton(L.t("Відео"), (x, w) -> {
                    Cfg.put(this, Cfg.MODE, "video");
                    Cfg.put(this, Cfg.MODE_ALWAYS, always.isChecked());
                    then.run();
                })
                .setCancelable(false)
                .create();
        d.show();
    }

    private void applyMode() {
        setControlsVisible(controlsShown);
        layoutPlayer();
        Engine.reloadForMode(this);
    }

    private TextView pipTitle;
    private LinearLayout pipStrip;
    private Button pipPlayBtn, pipCloseBtn;

    private Button pipButton() {
        Button b = new Button(this);
        b.setTextColor(Color.WHITE);
        b.setTextSize(12);
        b.setAllCaps(false);
        b.setMaxLines(2);
        b.setPadding(dp(2), 0, dp(2), 0);
        b.setMinHeight(0);
        b.setMinimumHeight(0);
        b.setBackgroundColor(Color.TRANSPARENT);
        return b;
    }

    /** Версія 24: підпис кнопки «Пауза/Грати» за станом програвача. */
    private void pipRefreshButtons() {
        if (pipPlayBtn == null) return;
        String t = Engine.playing() ? L.t("Пауза") : L.t("Грати");
        pipPlayBtn.setText(t);
        pipPlayBtn.setContentDescription(t);
    }

    private void pipToggle() {
        Engine.toggle(this);
        pipRefreshButtons();
        main.postDelayed(() -> {
            try {
                pipRefreshButtons();
                if (inPip) setPictureInPictureParams(pipParams());
            } catch (Exception ignored) { }
        }, 300);
    }

    private void pipClose() {
        if (Engine.playing()) Engine.toggle(this);
        finish();
    }

    private final int[] pipActs = {View.NO_ID, View.NO_ID, View.NO_ID};

    private void layoutPlayer() {
        boolean video = !Cfg.audio(this);
        // Версія 25: у вертикальному положенні відео може стояти внизу: список, кнопки керування, відео.
        boolean bottom = Cfg.videoBottom(this)
                && getResources().getConfiguration().orientation == Configuration.ORIENTATION_PORTRAIT;
        int at = content.indexOfChild(playerBox);
        int want = bottom ? content.getChildCount() - 1 : 1;
        if (at >= 0 && at != want) {
            android.view.ViewGroup.LayoutParams old = playerBox.getLayoutParams();
            content.removeView(playerBox);
            content.addView(playerBox, bottom ? -1 : 1, old);
        }
        LinearLayout.LayoutParams lp = (LinearLayout.LayoutParams) playerBox.getLayoutParams();
        if (inPip) {
            lp.height = 0;
            lp.weight = 1;
        } else if (!video || (!Engine.hasMedia() && !full) || layer()) {
            lp.height = 0;
            lp.weight = 0;
        } else if (full || inPip) {
            lp.height = 0;
            lp.weight = 1;
        } else {
            int w = getResources().getDisplayMetrics().widthPixels;
            lp.height = w * 9 / 16;
            lp.weight = 0;
        }
        playerBox.setLayoutParams(lp);
        // Версія 10: схований програвач не ловить фокус стрілок.
        playerBox.setVisibility(lp.height == 0 && lp.weight == 0 ? View.GONE : View.VISIBLE);
        updateVideoNode();
    }

    /** Версія 25: для скрінрідера вікно відео — окремий елемент «Відео: назва»; подвійний дотик — пауза або грати. */
    private void updateVideoNode() {
        if (playerBox == null || shortsMode) return;
        boolean on = screenReader() && !Cfg.audio(this) && Engine.hasMedia() && !inPip;
        if (on) {
            Item c = Engine.current();
            playerBox.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_YES);
            playerBox.setFocusable(true);
            playerBox.setClickable(true);
            playerBox.setContentDescription(L.t("Відео") + ": " + (c == null ? "" : c.title));
            playerBox.setOnClickListener(v -> Engine.toggle(this));
        } else {
            playerBox.setContentDescription(null);
            playerBox.setFocusable(false);
            playerBox.setClickable(false);
            playerBox.setOnClickListener(null);
        }
    }

    // ---------- Вкладки і списки ----------

    private void selectTab(int t, boolean speak) {
        if (tab == T_HOME && t != T_HOME && "home".equals(rootKey())) {
            st.pos = listView.getFirstVisiblePosition();
            homeSt = st;
            homeBack.clear();
            homeBack.addAll(back);
        }
        boolean restore = t == T_HOME && tab != T_HOME && homeSt != null;
        tab = t;
        back.clear();
        openGroups.clear();
        applyLayer();
        for (int k = 0; k < tabBtn.length; k++) {
            tabBtn[k].setSelected(k == t);
            style(tabBtn[k], k == t);
            tabBtn[k].setText(tabLabel(k));
            tabBtn[k].setContentDescription(tabLabel(k));
        }
        if (speak) say(L.t(TABS[t]));
        if (restore) {
            back.addAll(homeBack);
            ++loadToken;
            show(homeSt);
            homeSt = null;
            homeBack.clear();
            return;
        }
        switch (t) {
            case T_HOME: showHome(false); break;
            case T_DISCOVER: showDiscover(); break;
            case T_SHORTS: showShortsTab(); break;
            case T_SUBS: showSubs(); break;
            case T_NOTIF: showNotif(); break;
            case T_LIB: showLibrary(); break;
            default: showSettings(); break;
        }
    }

    /** Ключ першого списку вкладки (найглибший у стеку «Назад»). */
    private String rootKey() {
        return back.isEmpty() ? st.key : back.peekLast().key;
    }

    private void switchTab(int delta) {
        int t = (tab + delta + TABS.length) % TABS.length;
        selectTab(t, true);
    }

    /**
     * Версія 53 / 29: той самий список з новими підписами. Місце в списку не змінюється, тому фокус не стрибає.
     */
    private void showSame(State s) {
        s.pos = listView.getFirstVisiblePosition();
        st = s;
        adapter.setNotifyOnChange(false);
        adapter.clear();
        adapter.addAll(new ArrayList<>(s.items));
        adapter.notifyDataSetChanged();
    }

    private void show(State s) {
        st = s;
        Item.inChannel = "channel".equals(s.key);
        hdrList.setText(s.title.isEmpty() ? L.t("Ролики") : L.t("Ролики: ") + s.title);
        List<Item> view = new ArrayList<>(s.items);
        adapter.clear();
        adapter.addAll(view);
        adapter.notifyDataSetChanged();
        listView.setSelection(s.pos > 0 && s.pos < view.size() ? s.pos : 0);
    }

    // ---------- Для PlusUi ----------

    String stateKey() { return st.key; }

    /** Який список зараз відкрито (щоб довга робота не змінила вже інший). */
    Object stateId() { return st; }

    List<Item> items() { return st.items; }

    void leaveFull() {
        if (full) toggleFull();
    }

    void pushItems(String title, String key, List<Item> items) {
        push(state(title, key, items, null));
    }

    /** Змінити рядки відкритого списку, лишивши місце. */
    void replaceItems(List<Item> items) {
        st.items.clear();
        st.items.addAll(items);
        st.pos = listView.getFirstVisiblePosition();
        show(st);
    }

    void playBudget(List<Item> l) {
        Engine.play(this, l, 0);
        Engine.listOnly = true;
    }

    @Override
    public void cue(String text) {
        androidx.media3.ui.SubtitleView v = playerView == null ? null : playerView.getSubtitleView();
        if (v == null) return;
        v.setCues(text.isEmpty() ? java.util.Collections.<androidx.media3.common.text.Cue>emptyList()
                : java.util.Collections.singletonList(new androidx.media3.common.text.Cue.Builder().setText(text).build()));
    }

    private void push(State s) {
        st.pos = listView.getFirstVisiblePosition();
        back.push(st);
        show(s);
    }

    private State state(String title, String key, List<Item> items, Yt.More more) {
        State s = new State();
        s.title = title;
        s.key = key;
        s.items.addAll(items);
        s.more = more;
        if (more != null) {
            Item m = new Item();
            m.kind = Item.MORE;
            m.title = L.t("Показати ще");
            s.items.add(m);
        }
        return s;
    }

    /** Завантажити список у фоні і показати (push — з можливістю повернутися кнопкою Назад). */
    void loadList(String title, String key, boolean pushIt, Loader l) {
        final int token = ++loadToken;
        State wait = state(title, key, java.util.Collections.singletonList(waitItem()), null);
        if (pushIt) push(wait);
        else show(wait);
        say(L.t("Завантажую ") + title);
        Engine.bg.execute(() -> {
            try {
                Yt.init(this);
                Yt.Result r = l.load();
                Feed.cleanIn(this, key, r.items);
                Feed.trueTitles(this, r.items);
                Translate.apply(this, r.items);
                main.post(() -> {
                    if (token != loadToken) return;
                    State s = state(title, key, r.items, r.more);
                    if (r.items.isEmpty()) s.items.add(Item.action(L.t("Нічого не знайдено"), "none"));
                    show(s);
                    say(title + ". " + L.count(r.items.size()));
                    // Версія 23: Shorts по одному — одразу грає перший на весь екран.
                    if (shortsStart && "shorts".equals(key)) startShorts(r.items);
                    shortsStart = false;
                });
            } catch (Throwable e) {
                Journal.add(this, "список " + title + ": " + e);
                main.post(() -> {
                    if (token != loadToken) return;
                    State s = state(title, key, java.util.Collections.singletonList(Item.action(Yt.why(e) + L.t(" Натисніть, щоб спробувати ще."), "retry")), null);
                    retry = () -> loadList(title, key, false, l);
                    show(s);
                    say(Yt.why(e));
                });
            }
        });
    }

    private Runnable retry;

    interface Loader {
        Yt.Result load() throws Exception;
    }

    private static Item waitItem() {
        return Item.action(L.t("Завантаження…"), "none");
    }


    private boolean loadingMore = false;

    private void loadMore() {
        Yt.More more = st.more;
        if (more == null || loadingMore) return;
        loadingMore = true;
        final State s = st;
        say(L.t("Завантажую ще"));
        Engine.bg.execute(() -> {
            try {
                Yt.Result r = more.load();
                Feed.cleanIn(this, s.key, r.items);
                Feed.trueTitles(this, r.items);
                Translate.apply(this, r.items);
                main.post(() -> {
                    loadingMore = false;
                    if (s != st) return;
                    int at = s.items.size() - 1;
                    if (at >= 0 && s.items.get(at).kind == Item.MORE) s.items.remove(at);
                    s.items.addAll(r.items);
                    s.more = r.more;
                    if (r.more != null) {
                        Item m = new Item();
                        m.kind = Item.MORE;
                        m.title = L.t("Показати ще");
                        s.items.add(m);
                    }
                    int keep = listView.getFirstVisiblePosition();
                    show(s);
                    listView.setSelection(Math.max(0, Math.min(at, keep)));
                    say(L.t("Додано ") + r.items.size());
                });
            } catch (Throwable e) {
                main.post(() -> {
                    loadingMore = false;
                    say(Yt.why(e));
                });
            }
        });
    }

    // --- Головна: свої рекомендації ---

    private void showHome(boolean refresh) {
        List<Item> cached = Library.list(this, Library.HOME);
        List<Item> items = new ArrayList<>();
        // Версія 51 / 27: один рядок; у меню — оновити і фільтр.
        items.add(Item.action(L.t("Рекомендації: оновити і фільтр") + " (" + L.t(HF_NAMES[homeFilter()]).toLowerCase() + ")", "home_menu"));
        cached = homeFiltered(cached);
        // Версія 44 / 20: спершу 25, далі список довантажується сам, коли доходите до кінця.
        homeSeen.clear();
        int n = Math.min(HOME_PAGE, cached.size());
        for (int k = 0; k < n; k++) {
            items.add(cached.get(k));
            homeSeen.add(homeKey(cached.get(k)));
        }
        boolean none = Library.list(this, Library.HOME).isEmpty();
        Yt.More more = none ? null : (n < cached.size() ? homeMore(cached, n) : homeGen(0));
        show(state(L.t("Головна"), "home", items, more));
        if (refresh || none) refreshHome();
    }

    private static final int HOME_PAGE = 25;

    // ---------- Версія 48 / 24: фільтр рекомендацій ----------
    private static final String[] HF_NAMES = {"Усі", "За останній день", "Цей тиждень", "Цей місяць", "Спершу найновіші"};
    private static final long[] HF_MAX = {0, 86_400_000L, 7 * 86_400_000L, 31 * 86_400_000L, 0};

    private int homeFilter() {
        int f = Cfg.p(this).getInt("home_filter", 0);
        return f < 0 || f >= HF_NAMES.length ? 0 : f;
    }

    /** Чи проходить ролик фільтр за датою (для «Усі» і «Спершу найновіші» — так). */
    private boolean homePass(Item x) {
        if (Feed.clean(this, "home", java.util.Collections.singletonList(x)).isEmpty()) return false;
        long max = HF_MAX[homeFilter()];
        if (max == 0 || x.kind != Item.VIDEO) return true;
        long a = x.ageMs();
        return a >= 0 && a <= max;
    }

    private List<Item> homeFiltered(List<Item> in) {
        int f = homeFilter();
        in = Feed.clean(this, "home", in);
        if (f == 0) return in;
        List<Item> out = new ArrayList<>();
        for (Item x : in) if (homePass(x)) out.add(x);
        if (f == 4) {
            java.util.Collections.sort(out, (p, q) -> {
                long a = p.ageMs(), b = q.ageMs();
                if (a < 0) a = Long.MAX_VALUE;
                if (b < 0) b = Long.MAX_VALUE;
                return Long.compare(a, b);
            });
        }
        return out;
    }

    // ---------- Версія 51 / 27: рекомендації — один рядок, у меню оновити і фільтр ----------
    private void homeMenu() {
        List<String> names = new ArrayList<>();
        List<Runnable> acts = new ArrayList<>();
        names.add(L.t("Оновити рекомендації"));
        acts.add(this::refreshHome);
        names.add(L.t("Добірка під ваш час"));
        acts.add(plus::budgetMenu);
        int cur = homeFilter();
        for (int k = 0; k < HF_NAMES.length; k++) {
            final int f = k;
            names.add(L.t("Фільтр: ") + L.t(HF_NAMES[k]).toLowerCase() + (k == cur ? L.t(", вибрано") : ""));
            acts.add(() -> {
                Cfg.p(this).edit().putInt("home_filter", f).apply();
                Journal.add(this, "фільтр рекомендацій: " + HF_NAMES[f]);
                showHome(false);
            });
        }
        dialog(L.t("Рекомендації"), names, acts);
    }

    // ---------- Версія 51 / 27: фільтр Shorts за датою (за замовчуванням — цей тиждень) ----------
    private static final String[] SH_NAMES = {"Усі", "За останній день", "Цей тиждень", "Цей місяць"};
    private static final long[] SH_MAX = {0, 86_400_000L, 7 * 86_400_000L, 31 * 86_400_000L};
    private Runnable lastShorts;

    private int shortsFilter() {
        int f = Cfg.p(this).getInt("shorts_filter", 2);
        return f < 0 || f >= SH_NAMES.length ? 2 : f;
    }

    /** Новіші вгорі; за датою відсіюються старі. Ролики без дати — у кінці, лише якщо свіжих мало. */
    private Yt.Result shortsFiltered(Yt.Result r) {
        long max = SH_MAX[shortsFilter()];
        // Версія 52 / 28: у Shorts з каналів YouTube не дає дати — беремо її зі стрічки підписок (там Shorts теж є).
        java.util.Map<String, Long> pubs = new java.util.HashMap<>();
        for (Item f : Library.list(this, Library.FEED)) {
            String id = videoId(f.url);
            if (id != null && f.pub > 0) pubs.put(id, f.pub);
        }
        int fromFeed = 0;
        for (Item x : r.items) {
            if (x.kind != Item.VIDEO || x.ageMs() >= 0) continue;
            Long t = pubs.get(videoId(x.url));
            if (t != null) {
                x.pub = t;
                fromFeed++;
            }
        }
        List<Item> dated = new ArrayList<>(), undated = new ArrayList<>();
        for (Item x : r.items) {
            if (x.kind != Item.VIDEO) continue;
            long a = x.ageMs();
            if (a < 0) undated.add(x);
            else if (max == 0 || a <= max) dated.add(x);
        }
        java.util.Collections.sort(dated, (p, q) -> Long.compare(p.ageMs(), q.ageMs()));
        List<Item> out = new ArrayList<>(dated);
        if (max == 0 || out.size() < 8) out.addAll(undated);
        Journal.add(this, "Shorts: фільтр " + SH_NAMES[shortsFilter()] + ", свіжих " + dated.size() + ", дат зі стрічки " + fromFeed + ", без дати " + undated.size()
                + ", з " + r.items.size());
        r.items.clear();
        r.items.add(Item.action(L.t("Shorts: фільтр") + " (" + L.t(SH_NAMES[shortsFilter()]).toLowerCase() + ")", "shfilter"));
        r.items.addAll(out);
        return r;
    }

    private static final java.util.regex.Pattern VID = java.util.regex.Pattern.compile("(?:v=|shorts/|youtu\\.be/|embed/)([A-Za-z0-9_-]{11})");

    private static String videoId(String url) {
        if (url == null) return null;
        java.util.regex.Matcher mm = VID.matcher(url);
        return mm.find() ? mm.group(1) : null;
    }

    private void shortsFilterDialog() {
        List<String> names = new ArrayList<>();
        List<Runnable> acts = new ArrayList<>();
        int cur = shortsFilter();
        for (int k = 0; k < SH_NAMES.length; k++) {
            final int f = k;
            names.add(L.t(SH_NAMES[k]) + (k == cur ? L.t(", вибрано") : ""));
            acts.add(() -> {
                Cfg.put(this, "shorts_filter", f);
                if (lastShorts != null) lastShorts.run();
            });
        }
        dialog(L.t("Фільтр Shorts"), names, acts);
    }

    // ---------- Версія 51 / 27: перекладач назв на телефоні ----------
    private static final String[] TRL_CODES = {"uk", "en", "pl", "de", "fr", "es", "it", "pt", "tr", "cs", "be", "ru"};
    private static final String[] TRL_NAMES = {"Українська", "Англійська", "Польська", "Німецька", "Французька", "Іспанська",
            "Італійська", "Португальська", "Турецька", "Чеська", "Білоруська", "Російська"};

    private String trLangName(String code) {
        int i = java.util.Arrays.asList(TRL_CODES).indexOf(code);
        return i < 0 ? code : L.t(TRL_NAMES[i]);
    }

    private String trModelText() {
        String tl = L.titleLang();
        if (Translate.mlLang(tl) == null) return trLangName(tl) + L.t(": не підтримується");
        return trLangName(tl) + (Cfg.p(this).getBoolean("trm_" + tl, false) ? L.t(": завантажено") : L.t(": не завантажено"));
    }

    /** Завантажити модель мови (з налаштувань — будь-яким інтернетом). */
    private void trDownload(String code) {
        say(L.t("Завантажую модель перекладу, близько 30 мегабайтів. ") + trLangName(code));
        new Thread(() -> {
            String err = Translate.download(this, code);
            if (err == null) {
                Cfg.put(this, "trm_" + code, true);
                Cfg.put(this, "trm_off_" + code, false);
            }
            main.post(() -> {
                say(err == null ? L.t("Модель перекладу завантажено: ") + trLangName(code) : err);
                refreshSettings();
            });
        }).start();
    }

    private void trModels() {
        say(L.t("Перевіряю моделі…"));
        new Thread(() -> {
            java.util.Set<String> have = Translate.models();
            for (String code : TRL_CODES) {
                String ml = Translate.mlLang(code);
                if (ml != null) Cfg.put(this, "trm_" + code, have.contains(ml));
            }
            main.post(() -> {
                List<String> names = new ArrayList<>();
                List<Runnable> acts = new ArrayList<>();
                for (int k = 0; k < TRL_CODES.length; k++) {
                    final String code = TRL_CODES[k];
                    String ml = Translate.mlLang(code);
                    if (ml == null) continue;
                    boolean yes = have.contains(ml);
                    boolean target = code.equals(L.titleLang());
                    names.add(L.t(TRL_NAMES[k]) + (yes ? L.t(": завантажено") : L.t(": не завантажено"))
                            + (target ? L.t(", мова назв") : ""));
                    acts.add(() -> {
                        if (!yes) trDownload(code);
                        else new AlertDialog.Builder(this).setTitle(L.t(TRL_NAMES[java.util.Arrays.asList(TRL_CODES).indexOf(code)]))
                                .setMessage(L.t("Видалити модель цієї мови з телефона?"))
                                .setPositiveButton(L.t("Видалити"), (d, w) -> new Thread(() -> {
                                    Translate.delete(this, code);
                                    Cfg.put(this, "trm_" + code, false);
                                    Cfg.put(this, "trm_off_" + code, true);
                                    main.post(() -> {
                                        say(L.t("Видалено"));
                                        refreshSettings();
                                    });
                                }).start())
                                .setNegativeButton(L.t("Скасувати"), null).show();
                    });
                }
                dialog(L.t("Мови перекладача на телефоні (кожна близько 30 МБ)"), names, acts);
            });
        }).start();
    }

    private void homeFilterDialog() {
        List<String> names = new ArrayList<>();
        List<Runnable> acts = new ArrayList<>();
        for (int k = 0; k < HF_NAMES.length; k++) {
            final int f = k;
            names.add(L.t(HF_NAMES[k]));
            acts.add(() -> {
                Cfg.p(this).edit().putInt("home_filter", f).apply();
                Journal.add(this, "фільтр рекомендацій: " + HF_NAMES[f]);
                showHome(false);
            });
        }
        dialog(L.t("Фільтр рекомендацій"), names, acts);
    }
    private final java.util.Set<String> homeSeen = java.util.Collections.synchronizedSet(new java.util.HashSet<>());

    private static String homeKey(Item x) {
        String id = Item.videoId(x.url);
        return id.isEmpty() ? x.kind + ":" + x.url + ":" + x.title : id;
    }

    /** Версія 44 / 20: що годиться на головну (Плей Мьюзік — тільки музика). */
    private static boolean homeKeep(Item x) {
        return x.kind == Item.VIDEO;
    }

    /** Версія 44 / 20: наступні 25 з уже підготовленого списку, далі — нові схожі. */
    private Yt.More homeMore(List<Item> pool, int from) {
        return () -> {
            Yt.Result r = new Yt.Result();
            int to = Math.min(pool.size(), from + HOME_PAGE);
            for (int k = from; k < to; k++) {
                Item x = pool.get(k);
                if (homeSeen.add(homeKey(x))) r.items.add(x);
            }
            r.more = to < pool.size() ? homeMore(pool, to) : homeGen(0);
            return r;
        };
    }

    /** Версія 44 / 20: нові ролики, схожі на історію й на показане, без повторів. */
    private Yt.More homeGen(int round) {
        if (round >= 30) return null;
        return () -> {
            Yt.Result r = new Yt.Result();
            List<Item> hist = Library.list(this, Library.HISTORY);
            java.util.Set<String> watched = new java.util.HashSet<>();
            for (int k = 0; k < Math.min(60, hist.size()); k++) watched.add(Item.videoId(hist.get(k).url));
            List<Item> src = new ArrayList<>();
            for (int k = 0; k < Math.min(30, hist.size()); k++) src.add(hist.get(k));
            List<Item> shown = Library.list(this, Library.HOME);
            for (int k = 0; k < Math.min(40, shown.size()); k++) src.add(shown.get(k));
            java.util.Collections.shuffle(src);
            int tried = 0;
            for (int k = 0; k < src.size() && tried < 8 && r.items.size() < HOME_PAGE; k++) {
                Item h = src.get(k);
                if (h.kind != Item.VIDEO || !Yt.isYoutube(h.url) || Tik.is(h.url) || !homeKeep(h)) continue;
                tried++;
                try {
                    for (Item x : Yt.related(Yt.stream(h.url))) {
                        if (r.items.size() >= HOME_PAGE) break;
                        String id = Item.videoId(x.url);
                        if (id.isEmpty() || watched.contains(id) || !homeKeep(x) || !homePass(x)) continue;
                        if (homeSeen.add(id)) r.items.add(x);
                    }
                } catch (Exception e) {
                    Journal.add(this, "головна, довантаження: " + e);
                }
            }
            r.more = r.items.isEmpty() ? null : homeGen(round + 1);
            return r;
        };
    }

    /**
     * Версія 44 / 20: рекомендації щоразу нові. До рекомендацій акаунта додаємо схоже на 10 останніх з історії,
     * прибираємо вже переглянуте, показане минулого разу ставимо в кінець, решту — в новому порядку.
     */
    private void homeMix(List<Item> out) {
        List<Item> hist = Library.list(this, Library.HISTORY);
        java.util.Set<String> watched = new java.util.HashSet<>();
        for (int k = 0; k < Math.min(60, hist.size()); k++) watched.add(Item.videoId(hist.get(k).url));
        java.util.Set<String> before = new java.util.HashSet<>();
        for (Item x : Library.list(this, Library.HOME)) before.add(homeKey(x));
        List<Item> srcs = new ArrayList<>();
        for (int k = 0; k < hist.size() && srcs.size() < 10; k++) {
            Item h = hist.get(k);
            if (h.kind == Item.VIDEO && Yt.isYoutube(h.url) && !Tik.is(h.url) && homeKeep(h)) srcs.add(h);
        }
        java.util.concurrent.ExecutorService pool = java.util.concurrent.Executors.newFixedThreadPool(4);
        List<java.util.concurrent.Future<List<Item>>> fs = new ArrayList<>();
        for (Item h : srcs) {
            final String u = h.url;
            fs.add(pool.submit(() -> Yt.related(Yt.stream(u))));
        }
        List<List<Item>> rel = new ArrayList<>();
        for (java.util.concurrent.Future<List<Item>> f : fs) {
            try {
                rel.add(f.get(40, java.util.concurrent.TimeUnit.SECONDS));
            } catch (Exception e) {
                Journal.add(this, "рекомендації, схожі: " + e);
            }
        }
        pool.shutdownNow();
        // по черзі: два з акаунта, потім по одному з кожного схожого списку
        List<Item> mixed = new ArrayList<>();
        java.util.Set<String> ids = new java.util.HashSet<>();
        int[] ri = new int[rel.size()];
        int ai = 0;
        boolean any = true;
        while (mixed.size() < 150 && any) {
            any = false;
            for (int t = 0; t < 2 && ai < out.size(); t++) {
                any = true;
                Item x = out.get(ai++);
                if (ids.add(homeKey(x))) mixed.add(x);
            }
            for (int q = 0; q < rel.size(); q++) {
                if (ri[q] < rel.get(q).size()) {
                    any = true;
                    Item x = rel.get(q).get(ri[q]++);
                    if (ids.add(homeKey(x))) mixed.add(x);
                }
            }
        }
        List<Item> fresh = new ArrayList<>();
        List<Item> old = new ArrayList<>();
        for (Item x : mixed) {
            if (x.kind == Item.VIDEO && watched.contains(Item.videoId(x.url))) continue;
            if (x.kind == Item.VIDEO && !homeKeep(x)) continue;
            if (before.contains(homeKey(x))) old.add(x);
            else fresh.add(x);
        }
        java.util.Collections.shuffle(fresh);
        java.util.Collections.shuffle(old);
        out.clear();
        out.addAll(fresh);
        out.addAll(old);
        Journal.add(this, "рекомендації: нових " + fresh.size() + ", уже показаних " + old.size()
                + ", схожих списків " + rel.size());
    }

    private void refreshHome() {
        say(L.t("Оновлюю рекомендації"));
        Engine.bg.execute(() -> {
            List<Item> out = new ArrayList<>();
            try {
                Yt.init(this);
                // Версія 13: коли ввійшли в акаунт — рекомендації з YouTube цього акаунта.
                if (Acct.on(this)) {
                    try {
                        out.addAll(Acct.recommendations());
                    } catch (Acct.NeedLogin e) {
                        main.post(() -> say(L.t("Вхід у YouTube закінчився. Рекомендації без акаунта. Увійдіть ще раз у налаштуваннях.")));
                    } catch (Throwable e) {
                        Journal.add(this, "рекомендації з акаунта: " + e);
                    }
                }
                if (out.isEmpty()) homeOwn(out);
                homeMix(out);
                Feed.trueTitles(this, out);
                Translate.apply(this, out);
                Library.save(this, Library.HOME, out);
            } catch (Throwable e) {
                Journal.add(this, "рекомендації: " + e);
                main.post(() -> say(Yt.why(e)));
                return;
            }
            main.post(() -> {
                if (tab == T_HOME && "home".equals(st.key) && back.isEmpty()) {
                    showHome(false);
                    say(L.t("Рекомендації оновлено, ") + out.size());
                }
            });
        });
    }

    /** Свої рекомендації (без акаунта): нові з підписок і схожі на нещодавно прослухані. */
    private void homeOwn(List<Item> out) throws Exception {
        if (!Subs.list(this).isEmpty()) {
            try {
                Subs.checkAll(this, false);
            } catch (Exception ignored) { }
        }
        List<Item> feed = Library.list(this, Library.FEED);
        List<Item> hist = Library.list(this, Library.HISTORY);
        List<List<Item>> rel = new ArrayList<>();
        for (int k = 0; k < Math.min(3, hist.size()); k++) {
            try {
                rel.add(Yt.related(Yt.stream(hist.get(k).url)));
            } catch (Exception e) {
                Journal.add(this, "рекомендації: " + e);
            }
        }
        java.util.Set<String> seen = new java.util.HashSet<>();
        for (int k = 0; k < Math.min(40, hist.size()); k++) seen.add(Item.videoId(hist.get(k).url));
        int fi = 0;
        int[] ri = new int[rel.size()];
        boolean any = true;
        while (out.size() < 60 && any) {
            any = false;
            if (fi < Math.min(20, feed.size())) {
                Item f = feed.get(fi++);
                any = true;
                if (seen.add(Item.videoId(f.url))) out.add(f);
            }
            for (int r = 0; r < rel.size(); r++) {
                if (ri[r] < rel.get(r).size()) {
                    any = true;
                    Item it = rel.get(r).get(ri[r]++);
                    if (seen.add(Item.videoId(it.url))) out.add(it);
                }
            }
        }
        if (out.isEmpty()) out.addAll(Yt.search(L.t("популярні відео українською")).items);
    }

    // --- Домашня сторінка: розділи ---

    private static final String[][] CATS = {
            {"Відео", "популярні відео"},
            {"Музика", "українська музика"},
            {"Фільми", "фільм українською повністю"},
            {"Серіали", "серіал українською всі серії"},
            {"Мультфільми", "мультфільм українською повністю"},
            {"Прямі трансляції", "live:пряма трансляція"},
            {"Аудіокниги", "аудіокнига українською"},
            {"Новини", "новини України"},
            {"Подкасти", "подкаст українською"},
            {"Для дітей", "мультфільми українською"},
            {"Навчання", "уроки українською"},
            {"Спорт", "спорт огляд"},
            {"Ігри", "ігри проходження українською"},
    };

    private void showDiscover() {
        List<Item> items = new ArrayList<>();
        // Версія 22: пошук, нові відео з підписок і Shorts — одразу вгорі.
        items.add(Item.action(L.t("Пошук"), "search_open"));
        items.add(Item.folder(L.t("Нові відео з підписок"), "feed"));
        for (String[] c : CATS) {
            if (c[1].startsWith("live:")) items.add(Item.folder(L.t(c[0]), "live:" + L.t(c[1].substring(5))));
            else items.add(Item.folder(L.t(c[0]), "q:" + L.t(c[1])));
        }
        show(state(L.t("Домашня сторінка"), "discover", items, null));
    }

    /** Версія 27: окремий ярлик Shorts: нові Shorts з каналів, на які ви підписані. */
    private void showShortsTab() {
        shortsStart = Cfg.shortsOne(this);
        lastShorts = this::showShortsTab;
        loadList(L.t("Shorts"), "shorts", false, () -> shortsFiltered(Yt.shortsMix(this, "")));
    }

    // --- Підписки ---

    private void showSubs() {
        List<Item> items = new ArrayList<>();
        List<Item> feed = Feed.clean(this, "feed", Library.list(this, Library.FEED));
        // Версія 14: нові — ще не переглянуті відео з підписок; рахуємо для кожного каналу.
        java.util.Set<String> watched = new java.util.HashSet<>();
        for (Item h : Library.list(this, Library.HISTORY)) watched.add(Item.videoId(h.url));
        java.util.Map<String, Integer> fresh = new java.util.HashMap<>();
        int total = 0;
        for (Item v : feed) {
            if (watched.contains(Item.videoId(v.url))) continue;
            total++;
            String id = Item.channelId(v.channelUrl);
            fresh.put(id, fresh.getOrDefault(id, 0) + 1);
        }
        items.add(Item.folder(L.t("Нові відео з усіх підписок, ") + feed.size()
                + (total > 0 ? L.t(", не переглянуто ") + total : ""), "feed"));
        items.add(Item.action(L.t("Перевірити нові відео зараз"), "subs_check"));
        List<Item> subs = Subs.list(this);
        boolean acctOn = Acct.on(this);
        for (Item ch : subs) {
            ch.localMark = acctOn && !ch.acct;
            Integer f = fresh.get(ch.extra);
            ch.fresh = f == null ? 0 : f;
        }
        // Канали з новими відео — угорі (порядок за назвою зберігається).
        subs.sort((a, b) -> Boolean.compare(b.fresh > 0, a.fresh > 0));
        if (subs.isEmpty()) {
            items.add(Item.action(L.t("Підписок ще немає. Затисніть ролик у списку і виберіть «Підписатися»."), "none"));
            items.add(Item.action(L.t("Або увійдіть в акаунт YouTube: Налаштування, Акаунт YouTube."), "none"));
        }
        plus.groupRows(items);
        plus.findRow(items, subs.size());
        items.addAll(subs);
        show(state(L.t("Підписки, каналів ") + subs.size(), "subs", items, null));
    }

    // --- Версія 13: Сповіщення ---

    private void showNotif() {
        List<Item> items = new ArrayList<>();
        items.add(Item.action(L.t("Перевірити нові відео зараз"), "subs_check"));
        List<Item> feed = Feed.clean(this, "feed", Library.list(this, Library.FEED));
        if (!feed.isEmpty()) items.add(Item.action(L.t("Очистити сповіщення"), "notif_clear"));
        if (Subs.list(this).isEmpty()) {
            items.add(Item.action(L.t("Підписок ще немає, тому й сповіщень немає."), "none"));
        } else if (feed.isEmpty()) {
            items.add(Item.action(L.t("Нових відео поки немає"), "none"));
        }
        items.addAll(feed);
        State s = state(L.t("Сповіщення, ") + feed.size(), "notif", items, null);
        if ("notif".equals(st.key)) s.pos = listView.getFirstVisiblePosition();
        show(s);
    }

    /** Після змін у підписках оновити відкритий список підписок або сповіщень. */
    /** Версія 17: підпис ярлика з лічильником: «Сповіщення, 5», «Підписки, нових 3». */
    private String tabLabel(int k) {
        String name = L.t(TABS[k]);
        if (k != T_SUBS && k != T_NOTIF) return name;
        java.util.Set<String> watched = new java.util.HashSet<>();
        for (Item h : Library.list(this, Library.HISTORY)) watched.add(Item.videoId(h.url));
        // Версія 25: у ярлика «Підписки» лічильника немає (є в «Сповіщеннях»); у списку непрочитані відео мають слово «Нове».
        java.util.Set<String> unseen = new java.util.HashSet<>();
        for (Item v : Feed.clean(this, "feed", Library.list(this, Library.FEED))) {
            String id = Item.videoId(v.url);
            if (!watched.contains(id)) unseen.add(id);
        }
        Item.unseen = unseen;
        if (unseen.isEmpty() || k == T_SUBS) return name;
        return name + ", " + unseen.size();
    }

    private void updateTabLabels() {
        for (int k = 0; k < tabBtn.length; k++) {
            if (k != T_SUBS && k != T_NOTIF) continue;
            tabBtn[k].setText(tabLabel(k));
            tabBtn[k].setContentDescription(tabLabel(k));
        }
    }

    void refreshSubsViews() {
        updateTabLabels();
        if (!back.isEmpty()) return;
        if (tab == T_SUBS) showSubs();
        else if (tab == T_NOTIF) showNotif();
    }

    // --- Бібліотека ---

    void showLibrary() {
        List<Item> items = new ArrayList<>();
        if (Acct.on(this)) items.add(Item.folder(L.t("З акаунта YouTube"), "acct"));
        items.add(Item.folder(L.t("Нещодавно прослухані, ") + Library.list(this, Library.HISTORY).size(), "lib:" + Library.HISTORY));
        items.add(Item.folder(L.t("Збережені, ") + Library.list(this, Library.SAVED).size(), "lib:" + Library.SAVED));
        int active;
        synchronized (DownloadService.active) {
            active = DownloadService.active.size();
        }
        items.add(Item.folder(L.t("Завантажене, ") + Library.list(this, Library.DOWNLOADS).size()
                + (active > 0 ? L.t(", ще завантажується ") + active : ""), "lib:" + Library.DOWNLOADS));
        plus.libraryRows(items);
        State s = state(L.t("Бібліотека"), "lib", items, null);
        if ("lib".equals(st.key)) showSame(s);
        else show(s);
    }

    private void openLib(String name, boolean pushIt) {
        List<Item> items = new ArrayList<>();
        if (Library.DOWNLOADS.equals(name)) {
            String p = DownloadService.progress;
            synchronized (DownloadService.active) {
                for (Item d : DownloadService.active) {
                    String t = d.title.isEmpty() ? d.url : d.title;
                    items.add(Item.action(L.t("Завантажується: ") + (!d.title.isEmpty() && p.startsWith(d.title) ? p : t), "none"));
                }
            }
        }
        List<Item> libItems = Library.list(this, name);
        if (Library.HISTORY.equals(name) && !libItems.isEmpty()) items.add(Item.action(L.t("Очистити всю історію"), "hist_clear"));
        if (Library.SAVED.equals(name)) {
            // Версія 41 / 17: плейлисти окремими папками угорі «Збережених».
            items.add(Item.action(L.t("Створити плейлист"), "newpl"));
            for (Item p : Library.playlists(this)) {
                int cnt = Library.list(this, Library.plFile(p.extra.substring(3))).size();
                Item f = Item.folder(L.t("Плейлист: ") + p.title + ", " + L.t("треків") + " " + cnt, p.extra);
                f.url = p.url;
                items.add(f);
            }
        }
        plus.findRow(items, libItems.size());
        items.addAll(libItems);
        String title = Library.HISTORY.equals(name) ? L.t("Нещодавно прослухані")
                : Library.SAVED.equals(name) ? L.t("Збережені") : L.t("Завантажене");
        if (items.isEmpty()) items.add(Item.action(L.t("Тут поки порожньо"), "none"));
        State s = state(title, "lib:" + name, items, null);
        if (pushIt) push(s);
        else show(s);
    }

    // ---------- Натискання ----------

    private void click(int pos) {
        if (pos < 0 || pos >= st.items.size()) return;
        Item it = st.items.get(pos);
        if (it.act != null) {
            it.act.run();
            return;
        }
        switch (it.kind) {
            case Item.VIDEO:
            case Item.FILE:
                Engine.play(this, st.items, pos);
                if ("budget".equals(st.key)) Engine.listOnly = true;
                break;
            case Item.CHANNEL:
                openChannel(it.url, it.title);
                break;
            case Item.MORE:
                loadMore();
                break;
            case Item.FOLDER:
                openFolder(it);
                break;
            default:
                if (itemAction(it, pos)) break;
                action(it.extra);
        }
    }

    /** Версія 13: дії, яким потрібен сам рядок (підписка на сторінці каналу, «Про канал»). */
    private boolean itemAction(Item it, int pos) {
        if (it.kind != Item.ACTION) return false;
        if (it.extra.startsWith("about:")) {
            new AlertDialog.Builder(this)
                    .setTitle(L.t("Про канал"))
                    .setMessage(it.extra.substring(6))
                    .setPositiveButton(L.t("Закрити"), null)
                    .show();
            return true;
        }
        if ("chsub".equals(it.extra)) {
            String url = it.channelUrl, name = it.channel;
            if (Subs.subscribed(this, url)) {
                unsubscribeChannel(url);
                say(L.t("Відписано від ") + name);
                it.title = L.t("Підписатися на канал");
            } else {
                subscribe(url, name);
                it.title = L.t("Відписатися від каналу");
            }
            adapter.notifyDataSetChanged();
            return true;
        }
        return false;
    }

    private void unsubscribeChannel(String channelUrl) {
        String id = Item.channelId(channelUrl);
        for (Item s : Subs.list(this)) {
            if (s.url.equals(channelUrl) || (!id.isEmpty() && s.extra.equals(id))) Subs.unsubscribe(this, s);
        }
    }

    private void openChannel(String url, String name) {
        if (url == null || url.isEmpty()) {
            say(L.t("Адреса каналу невідома"));
            return;
        }
        loadList(name == null || name.isEmpty() ? L.t("Канал") : name, "channel", true, () -> Yt.channelPage(this, url));
    }

    private void openFolder(Item it) {
        String k = it.extra;
        if (k.startsWith("q:")) {
            String q = k.substring(2);
            // Версія 46 / 22: тема — спершу найновіші ролики, далі старіші (фільтр угорі можна змінити).
            // Версія 51 / 27: тема — ролики за цей тиждень (сортування «спершу найновіші» YouTube тепер часто не виконує).
            runSearch(q, 3, true, it.title);
        } else if ("acct".equals(k)) {
            // Версія 15: розділи акаунта YouTube.
            List<Item> a = new ArrayList<>();
            a.add(Item.action(L.t("Мій канал"), "acct_me"));
            a.add(Item.folder(L.t("Історія YouTube"), "ab:FEhistory"));
            a.add(Item.folder(L.t("Переглянути пізніше"), "ab:VLWL"));
            a.add(Item.folder(L.t("Відео, які сподобалися"), "ab:VLLL"));
            a.add(Item.folder(L.t("Мої плейлисти"), "ab:FEplaylist_aggregation"));
            push(state(L.t("З акаунта YouTube"), "acct", a, null));
        } else if (k.startsWith("ab:")) {
            String id = k.substring(3);
            loadList(it.title, "acctlist", true, () -> Acct.page(id));
        } else if (k.startsWith("shorts:")) {
            String q = k.substring(7);
            shortsStart = Cfg.shortsOne(this);
            final String tt = it.title;
            lastShorts = () -> {
                shortsStart = Cfg.shortsOne(this);
                loadList(tt, "shorts", false, () -> shortsFiltered(Yt.shorts(q)));
            };
            loadList(it.title, "shorts", true, () -> shortsFiltered(Yt.shorts(q)));
        } else if (k.startsWith("live:")) {
            String q = k.substring(5);
            loadList(it.title, "search", true, () -> Yt.live(q));
        } else if (k.startsWith("ctab:")) {
            String rest = k.substring(5);
            int bar = rest.indexOf('|');
            if (bar > 0) {
                String filter = rest.substring(0, bar), url = rest.substring(bar + 1);
                // Версія 25: Shorts каналу теж можна дивитись по одному на весь екран.
                final boolean sh = "shorts".equals(filter);
                if (sh) shortsStart = Cfg.shortsOne(this);
                loadList(it.title, sh ? "shorts" : "channel", true, () -> Yt.channelTab(url, filter));
            }
        } else if (k.startsWith("up:")) {
            openUserPlaylist(k.substring(3), true);
        } else if (k.startsWith("scp:")) {
            String q = k.substring(4);
            loadList(it.title, "search", true, () -> Yt.searchSoundCloud(q, "playlists"));
        } else if (k.startsWith("pl:")) {
            String url = k.substring(3);
            openedPlaylistUrl = url;
            loadList(it.title, "playlist", true, () -> withSaveAll(Yt.playlist(url)));
        } else if (k.startsWith("lib:")) {
            openLib(k.substring(4), true);
        } else if ("feed".equals(k)) {
            List<Item> feed = new ArrayList<>(Feed.clean(this, "feed", Library.list(this, Library.FEED)));
            if (feed.isEmpty()) feed.add(Item.action(L.t("Нових відео поки немає"), "none"));
            push(state(L.t("Нові відео з підписок"), "feed", feed, null));
        }
    }

    private void action(String code) {
        switch (code) {
            case "home_refresh": refreshHome(); break;
            case "saveall": saveAll(); break;
            case "newpl":
                askName(L.t("Назва нового плейлиста"), "", nm -> {
                    Library.createPlaylist(this, nm, "");
                    say(L.t("Плейлист створено: ") + nm);
                    refreshLibSaved();
                });
                break;
            case "subs_check":
                say(L.t("Перевіряю підписки"));
                Engine.bg.execute(() -> {
                    int n = Subs.checkAll(this, false);
                    main.post(() -> {
                        say(n == 0 ? L.t("Нових відео немає") : L.t("Нових відео: ") + n);
                        refreshSubsViews();
                    });
                });
                break;
            case "acct_me":
                say(L.t("Відкриваю ваш канал"));
                Engine.bg.execute(() -> {
                    try {
                        String url = Acct.myChannel();
                        main.post(() -> {
                            if (url.isEmpty()) say(L.t("Не знайшов ваш канал. Можливо, у акаунта його немає."));
                            else openChannel(url, L.t("Мій канал"));
                        });
                    } catch (Throwable e) {
                        main.post(() -> say(Yt.why(e)));
                    }
                });
                break;
            case "search_open":
                openSearch();
                break;
            case "notif_clear":
                confirm(L.t("Очистити всі сповіщення?"), () -> {
                    Library.clearFeed(this);
                    say(L.t("Сповіщення очищено"));
                    refreshSubsViews();
                });
                break;
            case "hist_clear":
                confirm(L.t("Очистити всю історію? Збережені й завантажені не зміняться."), () -> {
                    Library.save(this, Library.HISTORY, new ArrayList<>());
                    say(L.t("Історію очищено"));
                    openLib(Library.HISTORY, false);
                });
                break;
            case "retry":
                if (retry != null) retry.run();
                break;
            case "whatsnew":
                whatsNew();
                break;
            case "sfilter":
                searchFilter();
                break;
            case "hfilter":
                homeFilterDialog();
                break;
            case "home_menu":
                homeMenu();
                break;
            case "shfilter":
                shortsFilterDialog();
                break;
            case "none": break;
            case "link_play": linkAct(0); break;
            default:
                if (code.startsWith("set:")) {
                    setCode = code;
                    setAt = android.os.SystemClock.uptimeMillis();
                    setting(code.substring(4));
                }
                else if (code.startsWith("grp:")) toggleGroup(code.substring(4));
        }
    }

    // ---------- Меню ролика (довге натискання) ----------

    private void menu(int pos) {
        if (pos < 0 || pos >= st.items.size()) return;
        Item it = st.items.get(pos);
        if (it.hold != null) {
            it.hold.run();
            return;
        }
        List<String> names = new ArrayList<>();
        List<Runnable> acts = new ArrayList<>();
        if (it.kind == Item.CHANNEL) {
            boolean sub = Subs.subscribed(this, it.url) || "subs".equals(st.key);
            names.add(L.t("Відкрити канал"));
            acts.add(() -> openChannel(it.url, it.title));
            if (sub) {
                boolean muted = Subs.isMuted(this, it.url);
                names.add(muted ? L.t("Сповіщення від каналу: вимкнені. Увімкнути") : L.t("Сповіщення від каналу: увімкнені. Вимкнути"));
                acts.add(() -> say(Subs.toggleMute(this, it.url) ? L.t("Сповіщення від каналу вимкнено") : L.t("Сповіщення від каналу увімкнено")));
            }
            if (sub) {
                names.add(L.t("Відписатися"));
                acts.add(() -> {
                    Subs.unsubscribe(this, it);
                    say(L.t("Відписано від ") + it.title);
                    if ("subs".equals(st.key)) showSubs();
                });
            } else {
                names.add(L.t("Підписатися"));
                acts.add(() -> subscribe(it.url, it.title));
            }
            plus.channelMenu(it, sub, names, acts);
        } else if (it.kind == Item.VIDEO || it.kind == Item.FILE) {
            names.add(L.t("Грати"));
            acts.add(() -> click(pos));
            if (PosMem.has(this, it)) {
                names.add(L.t("Почати спочатку"));
                acts.add(() -> {
                    PosMem.clear(this, it);
                    click(pos);
                });
            }
            if (!it.orig.isEmpty()) {
                names.add(L.t("Оригінальна назва: ") + it.orig);
                acts.add(() -> say(it.orig));
            }
            boolean saved = Library.contains(this, Library.SAVED, it);
            names.add(saved ? L.t("Прибрати зі збережених") : L.t("Зберегти"));
            acts.add(() -> {
                if (saved) {
                    Library.remove(this, Library.SAVED, it);
                    say(L.t("Прибрано зі збережених"));
                } else {
                    Item copy = Item.of(it.json());
                    if (copy.kind == Item.FILE) copy.kind = Item.VIDEO;
                    Library.addFirst(this, Library.SAVED, copy, 0);
                    say(L.t("Збережено"));
                }
                if (st.key.startsWith("lib:")) openLib(st.key.substring(4), false);
            });
            names.add(L.t("Додати в плейлист"));
            acts.add(() -> addToPlaylistDialog(it));
            boolean web = !it.url.isEmpty() && it.url.startsWith("http");
            if (web) {
                names.add(L.t("Завантажити"));
                acts.add(() -> dialog(L.t("Завантажити"),
                        java.util.Arrays.asList(L.t("Завантажити відео"), L.t("Завантажити аудіо")),
                        java.util.Arrays.asList(() -> download(it, true), () -> download(it, false))));
            }
            // Версія 45 / 21: «Перейти до каналу …» одразу відкриває канал того, хто опублікував (у самому каналі — не треба).
            if ("channel".equals(st.key)) {
                // уже в каналі
            } else if (!it.channelUrl.isEmpty()) {
                names.add(L.t("Перейти до каналу") + (it.channel.isEmpty() ? "" : " " + it.channel));
                acts.add(() -> openChannel(it.channelUrl, it.channel));
            } else if (web && Yt.isYoutube(it.url)) {
                // Версія 44 / 20: адреси каналу в списку нема (головна, рекомендації) — дізнаємось у момент натискання.
                names.add(L.t("Перейти до каналу") + (it.channel.isEmpty() ? "" : " " + it.channel));
                acts.add(() -> findChannel(it));
            }
            if (web && Yt.isYoutube(it.url)) {
                names.add(L.t("Лайки"));
                acts.add(() -> likes(it));
            }
            names.add(L.t("Поділитися"));
            acts.add(() -> share(it));
            plus.itemMenu(it, names, acts);
            if ("notif".equals(st.key)) {
                names.add(L.t("Прибрати зі сповіщень"));
                acts.add(() -> {
                    Library.hideFromFeed(this, it);
                    say(L.t("Прибрано зі сповіщень"));
                    showNotif();
                });
            }
            if (st.key.startsWith("upl:")) {
                final String uid = st.key.substring(4);
                names.add(L.t("Прибрати з плейлиста"));
                acts.add(() -> {
                    Library.remove(this, Library.plFile(uid), it);
                    say(L.t("Прибрано з плейлиста"));
                    openUserPlaylist(uid, false);
                });
            }
            if (st.key.startsWith("lib:")) {
                String lib = st.key.substring(4);
                names.add(L.t("Видалити зі списку"));
                acts.add(() -> {
                    Library.remove(this, lib, it);
                    say(L.t("Видалено зі списку"));
                    openLib(lib, false);
                });
                if (it.kind == Item.FILE) {
                    names.add(L.t("Видалити файл з телефона"));
                    acts.add(() -> deleteFile(it));
                }
            }
        } else if (it.kind == Item.FOLDER && it.extra != null && it.extra.startsWith("up:")) {
            // Версія 41 / 17: плейлист у програмі (власний чи збережений з YouTube).
            final String uid = it.extra.substring(3);
            final String src = it.url;
            names.add(L.t("Відкрити"));
            acts.add(() -> click(pos));
            names.add(L.t("Перейменувати"));
            acts.add(() -> askName(L.t("Нова назва плейлиста"), Library.playlistName(this, uid), nm -> {
                Library.renamePlaylist(this, uid, nm);
                refreshLibSaved();
            }));
            if (!src.isEmpty()) {
                names.add(L.t("Оновити з YouTube"));
                acts.add(() -> refreshPlaylist(uid, src));
            }
            names.add(L.t("Видалити плейлист"));
            acts.add(() -> confirm(L.t("Видалити плейлист разом зі списком його треків?"), () -> {
                Library.deletePlaylist(this, uid);
                say(L.t("Плейлист видалено"));
                refreshLibSaved();
            }));
        } else if (it.kind == Item.FOLDER && it.extra != null && it.extra.startsWith("pl:")) {
            // Версія 40 / 16: альбом чи плейлист зі списку: відкрити або зберегти всі треки.
            names.add(L.t("Відкрити"));
            acts.add(() -> click(pos));
            names.add(L.t("Зберегти плейлист окремою папкою"));
            acts.add(() -> savePlaylist(it.extra.substring(3), it.title));
        } else {
            click(pos);
            return;
        }
        dialog(it.title, names, acts);
    }

    // ---------- Версія 40 / 16: «Зберегти все» для альбому чи плейлиста ----------

    /** Угорі відкритого альбому чи плейлиста — пункт «Зберегти все». */
    private Yt.Result withSaveAll(Yt.Result r) {
        for (Item i : r.items) {
            if (i.kind == Item.VIDEO) {
                r.items.add(0, Item.action(L.t("Зберегти плейлист окремою папкою"), "saveall"));
                break;
            }
        }
        return r;
    }

    private String openedPlaylistUrl = "";

    /** Назва плейлиста зі заголовка списку: без «Плейлист: » і без «, роликів N». */
    private String cleanName(String title) {
        String t = title == null ? "" : title.trim();
        String pre = L.t("Плейлист: ");
        if (t.startsWith(pre)) t = t.substring(pre.length());
        t = t.replaceAll(",\\s*[^,]*\\s\\d+$", "").trim();
        return t.equals(L.t("Плейлист")) ? "" : t;
    }

    interface NameCb {
        void name(String n);
    }

    private void askName(String title, String prefill, NameCb cb) {
        EditText et = new EditText(this);
        et.setText(prefill);
        et.setSelection(et.getText().length());
        et.setSingleLine(true);
        et.setContentDescription(L.t("Назва плейлиста"));
        new AlertDialog.Builder(this)
                .setTitle(title)
                .setView(et)
                .setPositiveButton(L.t("Зберегти"), (d, w) -> {
                    String n = et.getText().toString().trim();
                    if (n.isEmpty()) n = L.t("Новий плейлист");
                    cb.name(n);
                })
                .setNegativeButton(L.t("Скасувати"), null)
                .show();
    }

    private void refreshLibSaved() {
        if (("lib:" + Library.SAVED).equals(st.key)) openLib(Library.SAVED, false);
    }

    /** Зберегти все з відкритого альбому чи плейлиста окремою папкою. */
    private void saveAll() {
        final List<Item> now = new ArrayList<>();
        for (Item i : st.items) if (i.kind == Item.VIDEO) now.add(i);
        final Yt.More more = st.more;
        final String url = "playlist".equals(st.key) ? openedPlaylistUrl : "";
        Item ex = Library.playlistBySource(this, url);
        String pre = ex != null ? ex.title : cleanName(st.title);
        askName(L.t("Назва плейлиста"), pre, nm -> saveToFolder(nm, url, now, more));
    }

    /** Альбом чи плейлист зі списку (довге натискання): назва, потім зберегти окремою папкою. */
    private void savePlaylist(String url, String title) {
        Item ex = Library.playlistBySource(this, url);
        String pre = ex != null ? ex.title : cleanName(title);
        askName(L.t("Назва плейлиста"), pre, nm -> {
            say(L.t("Зберігаю плейлист, зачекайте…"));
            Engine.bg.execute(() -> {
                try {
                    Yt.init(this);
                    Yt.Result r = Yt.playlist(url);
                    List<Item> first = new ArrayList<>();
                    for (Item i : r.items) if (i.kind == Item.VIDEO) first.add(i);
                    saveToFolder(nm, url, first, r.more);
                } catch (Throwable e) {
                    Journal.add(this, "зберегти плейлист: " + e);
                    main.post(() -> say(Yt.why(e)));
                }
            });
        });
    }

    /** Оновити збережений плейлист з YouTube (нові треки). */
    private void refreshPlaylist(String id, String url) {
        final String name = Library.playlistName(this, id);
        say(L.t("Оновлюю плейлист, зачекайте…"));
        Engine.bg.execute(() -> {
            try {
                Yt.init(this);
                Yt.Result r = Yt.playlist(url);
                List<Item> first = new ArrayList<>();
                for (Item i : r.items) if (i.kind == Item.VIDEO) first.add(i);
                saveToFolder(name, url, first, r.more);
            } catch (Throwable e) {
                Journal.add(this, "оновити плейлист: " + e);
                main.post(() -> say(Yt.why(e)));
            }
        });
    }

    /** Зберегти треки окремою папкою (усі сторінки, до 1500). Той самий плейлист YouTube оновлює ту саму папку. */
    private void saveToFolder(String name, String url, List<Item> first, Yt.More more) {
        say(L.t("Зберігаю плейлист, зачекайте…"));
        Engine.bg.execute(() -> {
            List<Item> all = new ArrayList<>(first);
            try {
                Yt.More m = more;
                int pages = 0;
                while (m != null && pages++ < 60 && all.size() < 1500) {
                    Yt.Result r = m.load();
                    for (Item i : r.items) if (i.kind == Item.VIDEO) all.add(i);
                    m = r.more;
                }
            } catch (Throwable e) {
                Journal.add(this, "зберегти плейлист, наступні сторінки: " + e);
            }
            Item ex = Library.playlistBySource(this, url);
            String id;
            if (ex != null) {
                id = ex.extra.substring(3);
                Library.renamePlaylist(this, id, name);
            } else {
                id = Library.createPlaylist(this, name, url);
            }
            Library.addTracks(this, id, all, true);
            Journal.add(this, "плейлист «" + name + "»: треків " + all.size());
            main.post(() -> {
                say(all.isEmpty() ? L.t("Треків не знайдено")
                        : L.t("Збережено плейлист «") + name + L.t("», треків: ") + all.size());
                refreshLibSaved();
            });
        });
    }

    /** Відкрити плейлист з програми (власний чи збережений). */
    private void openUserPlaylist(String id, boolean pushIt) {
        List<Item> items = new ArrayList<>(Library.list(this, Library.plFile(id)));
        if (items.isEmpty()) items.add(Item.action(L.t("У плейлисті поки порожньо. Додайте треки через меню трека: «Додати в плейлист»."), "none"));
        State s = state(L.t("Плейлист: ") + Library.playlistName(this, id), "upl:" + id, items, null);
        if (pushIt) push(s);
        else show(s);
    }

    /** «Додати в плейлист» з меню трека. */
    private void addToPlaylistDialog(Item it) {
        List<String> names = new ArrayList<>();
        List<Runnable> acts = new ArrayList<>();
        for (Item p : Library.playlists(this)) {
            final String id = p.extra.substring(3), nm = p.title;
            names.add(nm);
            acts.add(() -> addTrackTo(id, nm, it));
        }
        names.add(L.t("Новий плейлист…"));
        acts.add(() -> askName(L.t("Назва нового плейлиста"), "", nm -> {
            String id = Library.createPlaylist(this, nm, "");
            addTrackTo(id, nm, it);
        }));
        dialog(L.t("Додати в плейлист"), names, acts);
    }

    private void addTrackTo(String id, String name, Item it) {
        int n = Library.addTracks(this, id, java.util.Collections.singletonList(it), false);
        say(n > 0 ? L.t("Додано в плейлист «") + name + "»" : L.t("Цей трек уже є в плейлисті"));
        refreshLibSaved();
    }

    /** Список дій у вікні. */
    // ---------- Версія 46 / 22: «Що нового» ----------

    private String whatsNewText() {
        String lg = L.lang();
        String file = "uk".equals(lg) ? "whatsnew.txt" : "ru".equals(lg) ? "whatsnew-ru.txt" : "whatsnew-en.txt";
        try (java.io.InputStream in = getAssets().open(file)) {
            return NpDownloader.read(in).trim();
        } catch (Exception e) {
            return "";
        }
    }

    /** Після оновлення один раз показати, що змінилося. Після першого встановлення — не показувати. */
    private void whatsNewOnce() {
        if (isFinishing()) return;
        int seen = Cfg.p(this).getInt("whatsnew_seen", 0);
        int now = BuildConfig.VERSION_CODE;
        if (seen == now) return;
        Cfg.p(this).edit().putInt("whatsnew_seen", now).apply();
        if (seen == 0 && Library.list(this, Library.HISTORY).isEmpty()) return;
        whatsNew();
    }

    private void whatsNew() {
        String t = whatsNewText();
        if (t.isEmpty()) t = L.t("Опису змін немає.");
        new AlertDialog.Builder(this)
                .setTitle(L.t("Що нового у збірці ") + BuildConfig.VERSION_CODE)
                .setMessage(t)
                .setPositiveButton(L.t("Закрити"), null)
                .show();
    }

    void dialog(String title, List<String> names, List<Runnable> acts) {
        new AlertDialog.Builder(this)
                .setTitle(title)
                .setItems(names.toArray(new String[0]), (d, w) -> acts.get(w).run())
                .setNegativeButton(L.t("Закрити"), null)
                .show();
    }

    void confirm(String question, Runnable yes) {
        new AlertDialog.Builder(this)
                .setMessage(question)
                .setPositiveButton(L.t("Так"), (d, w) -> yes.run())
                .setNegativeButton(L.t("Ні"), null)
                .show();
    }

    /** Версія 44 / 20: канал ролика, якого нема в списку: питаємо YouTube і відкриваємо меню каналу. */
    private void findChannel(Item it) {
        say(L.t("Шукаю канал"));
        Engine.bg.execute(() -> {
            try {
                org.schabi.newpipe.extractor.stream.StreamInfo s = Yt.stream(it.url);
                String url = s.getUploaderUrl();
                String name = s.getUploaderName();
                main.post(() -> {
                    if (url == null || url.isEmpty()) {
                        say(L.t("Канал не знайдено"));
                        return;
                    }
                    it.channelUrl = url;
                    if (it.channel.isEmpty() && name != null) it.channel = name;
                    openChannel(url, name == null || name.isEmpty() ? it.channel : name);
                });
            } catch (Throwable e) {
                Journal.add(this, "канал ролика: " + e);
                main.post(() -> say(Yt.why(e)));
            }
        });
    }

    /** Версія 13: підменю «Канал»: перейти, підписатися або відписатися, сповіщення. */
    private void channelMenu(String url, String name) {
        List<String> names = new ArrayList<>();
        List<Runnable> acts = new ArrayList<>();
        names.add(L.t("Перейти до каналу"));
        acts.add(() -> openChannel(url, name));
        if (Subs.subscribed(this, url)) {
            names.add(L.t("Відписатися від каналу"));
            acts.add(() -> {
                unsubscribeChannel(url);
                say(L.t("Відписано"));
                refreshSubsViews();
            });
            boolean muted = Subs.isMuted(this, url);
            names.add(muted ? L.t("Сповіщення від каналу: вимкнені. Увімкнути") : L.t("Сповіщення від каналу: увімкнені. Вимкнути"));
            acts.add(() -> say(Subs.toggleMute(this, url) ? L.t("Сповіщення від каналу вимкнено") : L.t("Сповіщення від каналу увімкнено")));
        } else {
            names.add(L.t("Підписатися на канал"));
            acts.add(() -> subscribe(url, name));
        }
        dialog(name == null || name.isEmpty() ? L.t("Канал") : name, names, acts);
    }

    /** Версія 13: скільки лайків. Дизлайки YouTube не показує нікому. */
    private void likes(Item it) {
        say(L.t("Дізнаюся"));
        Engine.bg.execute(() -> {
            String msg;
            try {
                Yt.init(this);
                long n = Yt.stream(it.url).getLikeCount();
                long bad = Web.dislikes(Item.videoId(it.url));
                msg = (n >= 0 ? L.t("Лайків: ") + n : L.t("Автор сховав кількість лайків"))
                        + (bad >= 0 ? L.t(". Дизлайків приблизно ") + bad + "." : L.t(". Кількість дизлайків невідома."));
            } catch (Throwable e) {
                msg = Yt.why(e);
            }
            String m = msg;
            main.post(() -> say(m));
        });
    }

    // ---------- Версія 54: ролик 18+ на сторінці YouTube ----------

    @Override
    public boolean needPage(Item it, long startMs) {
        if (isFinishing() || isDestroyed() || !hasWindowFocus()) return false;
        if (Acct.on(this)) {
            openPage(it, startMs);
            return true;
        }
        new AlertDialog.Builder(this).setTitle(L.t("Потрібен вхід у YouTube"))
                .setMessage(L.t("YouTube показує цей ролик лише після входу. Увійдіть у свій акаунт, і ролик відкриється на сторінці YouTube в Плейстрімі. Для відео 18+ в акаунті має бути вік від 18 років. Google може обмежити акаунт за вхід у сторонній програмі, тому краще взяти не основний акаунт."))
                .setPositiveButton(L.t("Увійти в YouTube"), (d, w) -> {
                    pageItem = it;
                    pageStart = startMs;
                    login();
                })
                .setNegativeButton(L.t("Скасувати"), null).show();
        return true;
    }

    private void openPage(Item it, long startMs) {
        Engine.quiet();
        startActivity(new Intent(this, PageActivity.class).putExtra("id", YtPage.id(it.url))
                .putExtra("url", it.url).putExtra("title", it.title).putExtra("start", startMs));
        Library.addHistory(this, it);
    }

    // ---------- Версія 13: акаунт YouTube ----------

    private void login() {
        startActivityForResult(new Intent(this, LoginActivity.class), REQ_LOGIN);
    }

    private void syncSubs() {
        if (!Acct.on(this)) {
            login();
            return;
        }
        say(L.t("Оновлюю підписки з акаунта"));
        Engine.bg.execute(() -> {
            try {
                String r = Acct.syncSubs(this);
                main.post(() -> {
                    say(r);
                    refreshSubsViews();
                    refreshSettings();
                });
            } catch (Acct.NeedLogin e) {
                main.post(() -> {
                    say(L.t("Вхід у YouTube закінчився. Увійдіть ще раз."));
                    login();
                });
            } catch (Throwable e) {
                Journal.add(this, "акаунт: підписки " + e);
                main.post(() -> say(L.t("Не вдалося оновити підписки. ") + Yt.why(e)));
            }
        });
    }

    private void importSubs() {
        Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("*/*");
        try {
            startActivityForResult(i, REQ_IMPORT);
            say(L.t("Виберіть файл підписок: Google Takeout, NewPipe, FreeTube або OPML"));
        } catch (Exception e) {
            say(L.t("Не вдалося відкрити вибір файла"));
        }
    }

    private void subscribe(String url, String name) {
        say(L.t("Підписуюсь"));
        Engine.bg.execute(() -> {
            String r = Subs.subscribe(this, url, name);
            main.post(() -> {
                say(r);
                refreshSubsViews();
            });
        });
    }

    private void share(Item it) {
        String url = it.url.startsWith("http") ? it.url : "";
        Intent s = new Intent(Intent.ACTION_SEND).setType("text/plain")
                .putExtra(Intent.EXTRA_TEXT, it.title + (url.isEmpty() ? "" : "\n" + url));
        startActivity(Intent.createChooser(s, L.t("Поділитися")));
    }

    private void deleteFile(Item it) {
        try {
            android.net.Uri u = android.net.Uri.parse(it.extra);
            if ("file".equals(u.getScheme())) {
                new java.io.File(u.getPath()).delete();
            } else {
                getContentResolver().delete(u, null, null);
            }
            Library.remove(this, Library.DOWNLOADS, it);
            say(L.t("Файл видалено"));
        } catch (Exception e) {
            Journal.add(this, "видалення файлу: " + e);
            say(L.t("Не вдалося видалити файл"));
        }
        openLib(Library.DOWNLOADS, false);
    }

    private Item pendingDownload;
    private boolean pendingVideo;

    private void download(Item it, boolean video) {
        if (Build.VERSION.SDK_INT < 29 && checkSelfPermission(Manifest.permission.WRITE_EXTERNAL_STORAGE) != PackageManager.PERMISSION_GRANTED) {
            pendingDownload = it;
            pendingVideo = video;
            requestPermissions(new String[]{Manifest.permission.WRITE_EXTERNAL_STORAGE}, 2);
            return;
        }
        DownloadService.start(this, it, video);
    }

    @Override
    public void onRequestPermissionsResult(int req, String[] perms, int[] res) {
        super.onRequestPermissionsResult(req, perms, res);
        if (req == 2 && pendingDownload != null) {
            if (res.length > 0 && res[0] == PackageManager.PERMISSION_GRANTED) DownloadService.start(this, pendingDownload, pendingVideo);
            else say(L.t("Без дозволу на пам'ять завантажити не можна"));
            pendingDownload = null;
        }
    }

    // ---------- Посилання: «Поділитися» з інших програм і «Вставити посилання» ----------

    static String findUrl(String text) {
        if (text == null) return null;
        java.util.regex.Matcher m = java.util.regex.Pattern.compile("https?://[^\\s<>\"']+").matcher(text);
        return m.find() ? m.group().replaceAll("[).,!?»]+$", "") : null;
    }

    private void pasteLink() {
        String text = null;
        try {
            android.content.ClipboardManager cm = (android.content.ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
            if (cm != null && cm.hasPrimaryClip() && cm.getPrimaryClip().getItemCount() > 0) {
                CharSequence cs = cm.getPrimaryClip().getItemAt(0).coerceToText(this);
                text = cs == null ? null : cs.toString();
            }
        } catch (Exception ignored) { }
        openLink(text);
    }

    private Item linkItem;

    private void openLink(String text) {
        String url = findUrl(text);
        if (url == null) {
            say(L.t("Посилання не знайдено. Скопіюйте посилання на ролик і натисніть «Вставити посилання»."));
            return;
        }
        Journal.add(this, "посилання: " + url);
        if (!Tik.is(url)) {
            String type = Yt.linkType(url);
            if ("channel".equals(type)) {
                openChannel(url, "");
                return;
            }
            if ("playlist".equals(type)) {
                openedPlaylistUrl = url;
                loadList(L.t("Плейлист"), "playlist", true, () -> withSaveAll(Yt.playlist(url)));
                return;
            }
            if (!"stream".equals(type)) {
                say(L.t("Цей сайт поки не підтримується."));
                return;
            }
        }
        linkItem = Item.video(url, "", "", "", -1);
        String site = DownloadService.sourceOf(url);
        String[] names = {L.t("Грати"), L.t("Завантажити відео"), L.t("Завантажити аудіо")};
        new AlertDialog.Builder(this)
                .setTitle(L.t("Посилання") + ": " + site)
                .setItems(names, (d, w) -> linkAct(w))
                .setNegativeButton(L.t("Закрити"), null)
                .show();
    }

    private void linkAct(int w) {
        Item it = linkItem;
        if (it == null) return;
        if (w == 0) Engine.playOne(this, it);
        else download(it, w == 1);
    }

    // ---------- Пошук ----------

    private void openSearch() {
        if (full) toggleFull();
        allowZoneChange();
        searchRow.setVisibility(View.VISIBLE);
        searchEdit.requestFocus();
        searchEdit.selectAll();
        main.postDelayed(() -> {
            InputMethodManager imm = (InputMethodManager) getSystemService(Context.INPUT_METHOD_SERVICE);
            if (imm != null) imm.showSoftInput(searchEdit, InputMethodManager.SHOW_IMPLICIT);
        }, 200);
    }

    private void closeSearch() {
        searchRow.setVisibility(View.GONE);
        InputMethodManager imm = (InputMethodManager) getSystemService(Context.INPUT_METHOD_SERVICE);
        if (imm != null) imm.hideSoftInputFromWindow(searchEdit.getWindowToken(), 0);
    }

    private void doSearch(String q) {
        q = q == null ? "" : q.trim();
        if (q.isEmpty()) {
            say(L.t("Введіть, що шукати"));
            return;
        }
        final String query = q;
        InputMethodManager imm = (InputMethodManager) getSystemService(Context.INPUT_METHOD_SERVICE);
        if (imm != null) imm.hideSoftInputFromWindow(searchEdit.getWindowToken(), 0);
        Journal.add(this, "пошук: " + query);
        runSearch(query, 0, true, null);
        main.postDelayed(() -> {
            allowZoneChange();
            listView.requestFocus();
        }, 300);
    }

    // ---------- Версія 46 / 22: фільтр пошуку ----------

    private static final String[] SF_NAMES = {"За весь час", "За останню годину", "Сьогодні", "Цей тиждень",
            "Цей місяць", "Цей рік", "Спершу найновіші"};
    private static final String[] SF_SP = {"", "EgIIAQ==", "EgIIAg==", "EgIIAw==", "EgIIBA==", "EgIIBQ==", "CAI="};
    private String sfQuery = "";
    private String sfTitle = null;

    /** Пошук; f — номер фільтра (0 — без фільтра); title — назва теми (null — звичайний пошук). Угорі — «Фільтр: …». */
    private void runSearch(String query, int f, boolean pushIt, String title) {
        sfQuery = query;
        sfTitle = title;
        final int fi = f;
        loadList(title != null ? title : L.t("Пошук: ") + query, "search", pushIt, () -> {
            boolean sc = Yt.soundCloudOn();
            Yt.Result r = fi == 0 || sc ? Yt.search(query) : Acct.searchFiltered(query, SF_SP[fi], null);
            if (!sc) r.items.add(0, Item.action(L.t("Пошук: фільтр") + " (" + L.t(SF_NAMES[fi]).toLowerCase() + ")", "sfilter"));
            return r;
        });
    }

    private void searchFilter() {
        if (sfQuery.isEmpty()) return;
        List<String> names = new ArrayList<>();
        List<Runnable> acts = new ArrayList<>();
        for (int k = 0; k < SF_NAMES.length; k++) {
            final int f = k;
            names.add(L.t(SF_NAMES[k]));
            acts.add(() -> {
                Journal.add(this, "пошук з фільтром: " + sfQuery + " — " + SF_NAMES[f]);
                runSearch(sfQuery, f, false, sfTitle);
            });
        }
        dialog(L.t("Фільтр пошуку"), names, acts);
    }

    private void voice() {
        if (full) toggleFull();
        try {
            Intent i = new Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
                    .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                    .putExtra(RecognizerIntent.EXTRA_LANGUAGE, L.speech())
                    .putExtra(RecognizerIntent.EXTRA_PROMPT, L.t("Скажіть, що шукати"));
            startActivityForResult(i, REQ_VOICE);
        } catch (Exception e) {
            say(L.t("Голосовий пошук недоступний на цьому телефоні. Відкриваю звичайний пошук."));
            openSearch();
        }
    }

    @Override
    protected void onActivityResult(int req, int res, Intent data) {
        super.onActivityResult(req, res, data);
        if (req == REQ_LOGIN) {
            refreshSettings();
            final Item want = pageItem;
            pageItem = null;
            if (res == RESULT_OK) {
                say(L.t("Ви ввійшли в YouTube."));
                if (want != null) openPage(want, pageStart);
                else main.postDelayed(this::syncSubs, 1500);
            } else if (!Acct.on(this)) {
                say(L.t("Вхід скасовано"));
            }
            return;
        }
        if (req == PlusUi.REQ_RESTORE) {
            if (res == RESULT_OK && data != null && data.getData() != null) plus.restore(data.getData());
            return;
        }
        if (req == REQ_IMPORT) {
            if (res == RESULT_OK && data != null && data.getData() != null) {
                Uri uri = data.getData();
                say(L.t("Імпортую підписки"));
                Engine.bg.execute(() -> {
                    String r;
                    try {
                        r = Acct.importFile(this, uri);
                    } catch (Throwable e) {
                        Journal.add(this, "імпорт підписок: " + e);
                        r = L.t("Не вдалося прочитати файл. ") + e.getClass().getSimpleName();
                    }
                    String m = r;
                    main.post(() -> {
                        say(m);
                        refreshSubsViews();
                    });
                });
            }
            return;
        }
        if (req == REQ_VOICE && res == RESULT_OK && data != null) {
            ArrayList<String> r = data.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS);
            if (r != null && !r.isEmpty()) {
                searchEdit.setText(r.get(0));
                searchRow.setVisibility(View.VISIBLE);
                doSearch(r.get(0));
            }
        }
    }

    // ---------- Повний екран і маленьке вікно ----------

    private boolean screenReader() {
        AccessibilityManager am = (AccessibilityManager) getSystemService(Context.ACCESSIBILITY_SERVICE);
        return am != null && am.isEnabled();
    }

    // ---------- Версія 23: Shorts по одному на весь екран ----------

    private boolean shortsStart = false, shortsMode = false;
    private long lastShortsBack = 0;
    private int shortsNext = View.NO_ID, shortsPrev = View.NO_ID;

    private void startShorts(List<Item> list) {
        int first = -1;
        for (int k = 0; k < list.size(); k++) if (list.get(k).kind == Item.VIDEO) { first = k; break; }
        if (first < 0) return;
        Engine.play(this, list, first);
        shortsMode = true;
        Engine.shortsMode = true;
        if (Cfg.audio(this)) {
            say(L.t("Shorts по одному. Наступний — кнопкою «Наступний» або жестом «наступний трек»."));
            return;
        }
        setFull(true, true);
        shortsAccess(true);
        if (screenReader()) setControlsVisible(true);
        // Версія 25: фокус скрінрідера на вікні відео, щоб жест двома пальцями вгору/вниз працював одразу.
        main.postDelayed(() -> {
            if (shortsMode) playerBox.performAccessibilityAction(AccessibilityNodeInfo.ACTION_ACCESSIBILITY_FOCUS, null);
        }, 700);
        say(L.t("Shorts по одному. Проведіть двома пальцями вгору — наступний, вниз — попередній."));
    }

    /** Двома пальцями вгору чи вниз (прокрутка) — наступний чи попередній Shorts. */
    private void shortsAccess(boolean on) {
        View v = playerBox;
        if (on) {
            // Версія 25: вікно відео для скрінрідера — прокручуваний елемент, тоді двопальцеві жести доходять до нього.
            final androidx.core.view.AccessibilityDelegateCompat scrollDelegate = new androidx.core.view.AccessibilityDelegateCompat() {
                @Override
                public void onInitializeAccessibilityNodeInfo(View host, androidx.core.view.accessibility.AccessibilityNodeInfoCompat info) {
                    super.onInitializeAccessibilityNodeInfo(host, info);
                    info.setScrollable(true);
                    info.setClassName("android.widget.ScrollView");
                    info.addAction(androidx.core.view.accessibility.AccessibilityNodeInfoCompat.AccessibilityActionCompat.ACTION_SCROLL_FORWARD);
                    info.addAction(androidx.core.view.accessibility.AccessibilityNodeInfoCompat.AccessibilityActionCompat.ACTION_SCROLL_BACKWARD);
                    info.addAction(androidx.core.view.accessibility.AccessibilityNodeInfoCompat.AccessibilityActionCompat.ACTION_SCROLL_DOWN);
                    info.addAction(androidx.core.view.accessibility.AccessibilityNodeInfoCompat.AccessibilityActionCompat.ACTION_SCROLL_UP);
                }

                // Версія 26: усі дії прокрутки — прямо тут; кожну записуємо в журнал.
                @Override
                public boolean performAccessibilityAction(View host, int action, Bundle args) {
                    boolean fwd = action == AccessibilityNodeInfo.ACTION_SCROLL_FORWARD
                            || action == androidx.core.view.accessibility.AccessibilityNodeInfoCompat.AccessibilityActionCompat.ACTION_SCROLL_DOWN.getId()
                            || action == androidx.core.view.accessibility.AccessibilityNodeInfoCompat.AccessibilityActionCompat.ACTION_PAGE_DOWN.getId();
                    boolean bwd = action == AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD
                            || action == androidx.core.view.accessibility.AccessibilityNodeInfoCompat.AccessibilityActionCompat.ACTION_SCROLL_UP.getId()
                            || action == androidx.core.view.accessibility.AccessibilityNodeInfoCompat.AccessibilityActionCompat.ACTION_PAGE_UP.getId();
                    if (fwd || bwd) {
                        Journal.add(MainActivity.this, "Shorts: жест прокрутки дійшов (" + (fwd ? "наступний" : "попередній") + ", дія " + action + ")");
                        if (fwd) Engine.next(); else if (!Engine.prevShort()) say(L.t("Це перший Short"));
                        return true;
                    }
                    if (action != 64 && action != 128) Journal.add(MainActivity.this, "Shorts: інша дія " + action);
                    return super.performAccessibilityAction(host, action, args);
                }
            };
            androidx.core.view.ViewCompat.setAccessibilityDelegate(v, scrollDelegate);
            // Версія 28: той самий делегат і на всьому екрані — жест працює, де б не стояв фокус.
            androidx.core.view.ViewCompat.setAccessibilityDelegate(content, scrollDelegate);
            v.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_YES);
            v.setFocusable(true);
            v.setContentDescription(L.t("Shorts"));
            shortsNext = androidx.core.view.ViewCompat.addAccessibilityAction(v, L.t("Наступний"), (x, a) -> {
                Engine.next();
                return true;
            });
            shortsPrev = androidx.core.view.ViewCompat.addAccessibilityAction(v, L.t("Попередній"), (x, a) -> {
                if (!Engine.prevShort()) say(L.t("Це перший Short"));
                return true;
            });
            androidx.core.view.ViewCompat.replaceAccessibilityAction(v,
                    androidx.core.view.accessibility.AccessibilityNodeInfoCompat.AccessibilityActionCompat.ACTION_SCROLL_FORWARD,
                    L.t("Наступний"), (x, a) -> {
                        Engine.next();
                        return true;
                    });
            androidx.core.view.ViewCompat.replaceAccessibilityAction(v,
                    androidx.core.view.accessibility.AccessibilityNodeInfoCompat.AccessibilityActionCompat.ACTION_SCROLL_BACKWARD,
                    L.t("Попередній"), (x, a) -> {
                        if (!Engine.prevShort()) say(L.t("Це перший Short"));
                        return true;
                    });
        } else {
            if (shortsNext != View.NO_ID) androidx.core.view.ViewCompat.removeAccessibilityAction(playerBox, shortsNext);
            if (shortsPrev != View.NO_ID) androidx.core.view.ViewCompat.removeAccessibilityAction(playerBox, shortsPrev);
            androidx.core.view.ViewCompat.replaceAccessibilityAction(playerBox,
                    androidx.core.view.accessibility.AccessibilityNodeInfoCompat.AccessibilityActionCompat.ACTION_SCROLL_FORWARD, null, null);
            androidx.core.view.ViewCompat.replaceAccessibilityAction(playerBox,
                    androidx.core.view.accessibility.AccessibilityNodeInfoCompat.AccessibilityActionCompat.ACTION_SCROLL_BACKWARD, null, null);
            androidx.core.view.ViewCompat.setAccessibilityDelegate(playerBox, null);
            androidx.core.view.ViewCompat.setAccessibilityDelegate(content, null);
            playerBox.setContentDescription(null);
            shortsNext = shortsPrev = View.NO_ID;
            updateVideoNode();
        }
    }

    private void toggleFull() {
        setFull(!full, false);
    }

    /** Версія 8: on — на весь екран; byRotation — через поворот телефона (тоді екран не закріплюється боком). */
    private void setFull(boolean on, boolean byRotation) {
        if (on == full) return;
        if (!on && shortsMode) {
            shortsMode = false;
            Engine.shortsMode = false;
            shortsAccess(false);
        }
        if (Cfg.audio(this)) {
            if (!byRotation) say(L.t("Повний екран є в режимі відео. Режим можна змінити в налаштуваннях."));
            return;
        }
        if (on && tab != T_HOME && !shortsMode) selectTab(T_HOME, false);
        full = on;
        fullByRotation = on && byRotation;
        int g = full ? View.GONE : View.VISIBLE;
        // Версія 31: у Shorts ярлики вгорі лишаються видимими.
        zTabs.setVisibility(shortsMode ? View.VISIBLE : g);
        zList.setVisibility(g);
        if (full) searchRow.setVisibility(View.GONE);
        bFull.setText(full ? L.t("Згорнути") : L.t("На весь екран"));
        bFullIcon.setImageResource(full ? R.drawable.ic_fullscreen_exit : R.drawable.ic_fullscreen);
        bFullIcon.setContentDescription(full ? L.t("Згорнути") : L.t("На весь екран"));
        if (!byRotation) {
            setRequestedOrientation(full ? ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE : ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED);
        }
        View decor = getWindow().getDecorView();
        decor.setSystemUiVisibility(full ? (View.SYSTEM_UI_FLAG_FULLSCREEN | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                | View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY) : 0);
        applyLayer();
        say(full ? L.t("На весь екран") : L.t("Згорнуто"));
        if (full) showControlsTemporarily();
        else setControlsVisible(true);
    }

    private final Runnable hideControls = () -> {
        if (full && Cfg.hideDelay(this) > 0 && !(shortsMode && screenReader())) setControlsVisible(false);
    };

    /** Версія 8: кнопки й панелі видно, поки торкаєтесь чи натискаєте клавіші; потім ховаються (час — у налаштуваннях). */
    private void showControlsTemporarily() {
        setControlsVisible(true);
        main.removeCallbacks(hideControls);
        int sec = Cfg.hideDelay(this);
        if (full && sec > 0) main.postDelayed(hideControls, sec * 1000L);
    }

    @Override
    public boolean dispatchTouchEvent(MotionEvent ev) {
        if (full && ev.getActionMasked() == MotionEvent.ACTION_DOWN) {
            boolean wasHidden = !controlsShown;
            showControlsTemporarily();
            // Перше торкання лише показує кнопки, щоб випадково нічого не натиснути.
            if (wasHidden) return true;
        }
        return super.dispatchTouchEvent(ev);
    }

    @Override
    public boolean dispatchGenericMotionEvent(MotionEvent ev) {
        // Дотик із читачем екрана (наведення) теж показує кнопки.
        if (full && ev.getActionMasked() == MotionEvent.ACTION_HOVER_ENTER) showControlsTemporarily();
        return super.dispatchGenericMotionEvent(ev);
    }

    @Override
    public void onConfigurationChanged(Configuration cfg) {
        super.onConfigurationChanged(cfg);
        int o = cfg.orientation;
        if (o == lastOrientation) return;
        lastOrientation = o;
        if (inPip || !Cfg.autoRotate(this) || Cfg.audio(this)) return;
        if (o == Configuration.ORIENTATION_LANDSCAPE && !full && Engine.hasMedia()) setFull(true, true);
        else if (o == Configuration.ORIENTATION_PORTRAIT && full && fullByRotation) setFull(false, true);
        else layoutPlayer();
    }

    private void setControlsVisible(boolean on) {
        controlsShown = on;
        int v = on ? View.VISIBLE : View.GONE;
        if (bFullIcon != null) bFullIcon.setVisibility(on && !Cfg.audio(this) ? View.VISIBLE : View.GONE);
        hdrCtl.setVisibility(v);
        nowText.setVisibility(v);
        ctlRow1.setVisibility(v);
        // Версія 25: у Shorts зі скрінрідером кнопки внизу видно завжди, без пошуку й вставки посилання.
        // Версія 39 / 15: «На весь екран» і «Маленьке вікно» тепер у другому ряду разом із пошуком.
        boolean video = !Cfg.audio(this);
        boolean noSearch = shortsMode && screenReader();
        bSearch.setVisibility(noSearch ? View.GONE : View.VISIBLE);
        bPaste.setVisibility(noSearch ? View.GONE : View.VISIBLE);
        bFull.setVisibility(video ? View.VISIBLE : View.GONE);
        bPip.setVisibility(video ? View.VISIBLE : View.GONE);
        ctlRow2.setVisibility(on && (!noSearch || video) ? View.VISIBLE : View.GONE);
    }

    private void enterPip() {
        if (!Engine.hasMedia()) {
            say(L.t("Спочатку виберіть ролик"));
            return;
        }
        if (tab != T_HOME) selectTab(T_HOME, false);
        pipDiagnose();
        try {
            enterPictureInPictureMode(pipParams());
            // Версія 24: якщо система не відкрила вікно, це видно в журналі.
            main.postDelayed(() -> {
                if (!isInPictureInPictureMode() && !isFinishing()) {
                    Journal.add(this, "маленьке вікно: система не відкрила його (дозвіл у налаштуваннях телефона?)");
                }
            }, 1200);
        } catch (Exception e) {
            Journal.add(this, "маленьке вікно: " + e);
            say(L.t("Маленьке вікно недоступне на цьому телефоні"));
        }
    }

    /** Версія 24: що телефон каже про дозвіл на маленьке вікно (для журналу). */
    private void pipDiagnose() {
        try {
            String st = "?";
            try {
                android.app.AppOpsManager ops = (android.app.AppOpsManager) getSystemService(Context.APP_OPS_SERVICE);
                int mode = ops.checkOpNoThrow("android:picture_in_picture", android.os.Process.myUid(), getPackageName());
                st = mode == android.app.AppOpsManager.MODE_ALLOWED ? "дозволено" : "режим " + mode;
            } catch (Exception e) {
                st = "не вдалося дізнатись: " + e;
            }
            boolean feat = getPackageManager().hasSystemFeature(android.content.pm.PackageManager.FEATURE_PICTURE_IN_PICTURE);
            Journal.add(this, "маленьке вікно: запит; дозвіл телефона: " + st + "; підтримка: " + (feat ? "є" : "немає")
                    + "; Android " + Build.VERSION.SDK_INT + "; " + Build.MANUFACTURER + " " + Build.MODEL);
        } catch (Exception ignored) { }
    }

    // Версія 17: кнопки в маленькому вікні: «Пауза/Грати» і «Закрити програвач».
    private static final String PIP_ACTION = "ua.nika.playstream.PIP";

    private PictureInPictureParams pipParams() {
        List<android.app.RemoteAction> acts = new ArrayList<>();
        boolean playing = Engine.playing();
        String t = playing ? L.t("Пауза") : L.t("Грати");
        acts.add(new android.app.RemoteAction(android.graphics.drawable.Icon.createWithResource(this,
                playing ? android.R.drawable.ic_media_pause : android.R.drawable.ic_media_play), t, t, pipIntent("play", 1)));
        String c = L.t("Закрити програвач");
        acts.add(new android.app.RemoteAction(android.graphics.drawable.Icon.createWithResource(this,
                android.R.drawable.ic_menu_close_clear_cancel), c, c, pipIntent("close", 2)));
        return new PictureInPictureParams.Builder().setAspectRatio(new Rational(16, 9)).setActions(acts).build();
    }

    private android.app.PendingIntent pipIntent(String a, int req) {
        Intent i = new Intent(PIP_ACTION).setPackage(getPackageName()).putExtra("a", a);
        return android.app.PendingIntent.getBroadcast(this, req, i,
                android.app.PendingIntent.FLAG_IMMUTABLE | android.app.PendingIntent.FLAG_UPDATE_CURRENT);
    }

    private boolean pipReg = false;
    private final android.content.BroadcastReceiver pipReceiver = new android.content.BroadcastReceiver() {
        @Override
        public void onReceive(Context c, Intent i) {
            if ("close".equals(i.getStringExtra("a"))) {
                if (Engine.playing()) Engine.toggle(MainActivity.this);
                finish();
                return;
            }
            Engine.toggle(MainActivity.this);
            main.postDelayed(() -> {
                try {
                    if (inPip) setPictureInPictureParams(pipParams());
                } catch (Exception ignored) { }
            }, 300);
        }
    };

    @Override
    protected void onUserLeaveHint() {
        super.onUserLeaveHint();
        if (Cfg.pipAuto(this) && Engine.playing()) enterPip();
    }

    @Override
    public void onPictureInPictureModeChanged(boolean pip, Configuration cfg) {
        super.onPictureInPictureModeChanged(pip, cfg);
        inPip = pip;
        boolean aud = Cfg.audio(this);
        Item curIt = Engine.current();
        pipTitle.setText(curIt == null ? L.t("Ніка Плейстрім") : curIt.title);
        pipTitle.setVisibility(pip && aud ? View.VISIBLE : View.GONE);
        // Версія 20: у маленькому вікні скрінрідер бачить один елемент (назву), а не всі кнопки програми.
        // Подвійний дотик на вікні відкриває системне меню з кнопками «Пауза/Грати» і «Закрити програвач».
        // Версія 24: коли скрінрідер увімкнений, у вікні лишаються назва і дві кнопки внизу (вони в playerBox).
        boolean strip = pip && screenReader();
        for (int k = 0; k < content.getChildCount(); k++) {
            View ch = content.getChildAt(k);
            ch.setImportantForAccessibility(pip && !(strip && ch == playerBox)
                    ? View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS : View.IMPORTANT_FOR_ACCESSIBILITY_AUTO);
        }
        pipRefreshButtons();
        if (pipStrip != null) pipStrip.setVisibility(strip ? View.VISIBLE : View.GONE);
        if (pip) Journal.add(this, "маленьке вікно: відкрито, скрінрідер " + (strip ? "так, кнопки внизу" : "ні"));
        else Journal.add(this, "маленьке вікно: закрито");
        content.setImportantForAccessibility(pip ? View.IMPORTANT_FOR_ACCESSIBILITY_YES : View.IMPORTANT_FOR_ACCESSIBILITY_AUTO);
        content.setFocusable(pip);
        content.setContentDescription(pip ? L.t("Ніка Плейстрім: ") + (curIt == null ? "" : curIt.title) : null);
        // Версія 21: дії прямо на вікні — подвійний дотик ставить на паузу або грає;
        // у меню дій Ніки: «Пауза/Грати», «Закрити програвач», «На весь екран».
        content.setClickable(pip);
        content.setOnClickListener(pip ? v -> {
            Engine.toggle(this);
            main.postDelayed(() -> {
                try {
                    if (inPip) setPictureInPictureParams(pipParams());
                } catch (Exception ignored) { }
            }, 300);
        } : null);
        if (pip) {
            pipActs[0] = androidx.core.view.ViewCompat.addAccessibilityAction(content, L.t("Пауза або грати"), (v, a) -> {
                Engine.toggle(this);
                return true;
            });
            pipActs[1] = androidx.core.view.ViewCompat.addAccessibilityAction(content, L.t("Закрити програвач"), (v, a) -> {
                if (Engine.playing()) Engine.toggle(this);
                finish();
                return true;
            });
            pipActs[2] = androidx.core.view.ViewCompat.addAccessibilityAction(content, L.t("На весь екран"), (v, a) -> {
                startActivity(new Intent(this, MainActivity.class).addFlags(Intent.FLAG_ACTIVITY_REORDER_TO_FRONT));
                return true;
            });
        } else {
            for (int k = 0; k < pipActs.length; k++) {
                if (pipActs[k] != android.view.View.NO_ID) androidx.core.view.ViewCompat.removeAccessibilityAction(content, pipActs[k]);
                pipActs[k] = android.view.View.NO_ID;
            }
        }
        try {
            if (pip && !pipReg) {
                if (Build.VERSION.SDK_INT >= 33) registerReceiver(pipReceiver, new IntentFilter(PIP_ACTION), Context.RECEIVER_NOT_EXPORTED);
                else registerReceiver(pipReceiver, new IntentFilter(PIP_ACTION));
                pipReg = true;
            } else if (!pip && pipReg) {
                unregisterReceiver(pipReceiver);
                pipReg = false;
            }
        } catch (Exception e) {
            Journal.add(this, "маленьке вікно, кнопки: " + e);
        }
        int g = pip ? View.GONE : View.VISIBLE;
        zTabs.setVisibility(full ? View.GONE : g);
        zList.setVisibility(full ? View.GONE : g);
        setControlsVisible(!pip);
        applyLayer();
    }

    // ---------- Життя вікна ----------

    @Override
    protected void onStart() {
        super.onStart();
        started = true;
        Engine.ui = this;
        main.removeCallbacks(timeTick);
        main.post(timeTick);
        guardFails = 0;
        main.removeCallbacks(guardRun);
        guardCheck();
        if (Activation.pending(this)) pollKey();
        Announce.view = listView;
        Engine.setVideoDisabled(false);
        changed();
        Updater.resumeIfAllowed(this, this::say);
        if (!keyReceiverOn) {
            android.content.IntentFilter f = new android.content.IntentFilter("ua.nika.playstream.KEY");
            if (Build.VERSION.SDK_INT >= 33) registerReceiver(keyFromSmartKey, f, Context.RECEIVER_EXPORTED);
            else registerReceiver(keyFromSmartKey, f);
            keyReceiverOn = true;
        }
    }

    /**
     * Ніка SmartKey (з версії 103): якщо на клавіші в SmartKey є утримання чи подвійне, одинарне натискання
     * вона надсилає сюди повідомленням ua.nika.playstream.KEY (key — код клавіші, hold — утримання).
     */
    private final android.content.BroadcastReceiver keyFromSmartKey = new android.content.BroadcastReceiver() {
        @Override
        public void onReceive(Context c, Intent i) {
            int code = i.getIntExtra("key", 0);
            boolean hold = i.getBooleanExtra("hold", false);
            String a = Keys.action(MainActivity.this, code);
            Journal.add(MainActivity.this, "клавіша від SmartKey: " + KeyEvent.keyCodeToString(code) + (hold ? ", утримання" : "") + " → " + a);
            keyAt = android.os.SystemClock.uptimeMillis();
            if (a == null) return;
            if (hold) {
                if (Keys.hasHold(a)) hold(a);
                else say(Keys.name(a));
            } else {
                perform(a);
            }
        }
    };
    private boolean keyReceiverOn = false;

    @Override
    protected void onStop() {
        main.removeCallbacks(timeTick);
        main.removeCallbacks(guardRun);
        main.removeCallbacks(keyPollRun);
        if (keyReceiverOn) {
            try {
                unregisterReceiver(keyFromSmartKey);
            } catch (Exception ignored) { }
            keyReceiverOn = false;
        }
        super.onStop();
        Engine.saveNow();
        started = false;
        if (Engine.ui == this) Engine.ui = null;
        Announce.view = null;
        if (!isInPictureInPictureMode()) Engine.setVideoDisabled(true);
    }

    @Override
    public void onBackPressed() {
        if (searchRow.getVisibility() == View.VISIBLE) {
            closeSearch();
            listView.requestFocus();
            return;
        }
        if (shortsMode && full) {
            long now = android.os.SystemClock.uptimeMillis();
            if (now - lastShortsBack < 1800) {
                // Версія 30: друге «Назад» закриває Shorts: вихід і пауза.
                lastShortsBack = 0;
                toggleFull();
                Engine.pauseNow(this);
                return;
            }
            lastShortsBack = now;
            // Версія 30: перше «Назад» — наступний Short.
            Engine.next();
            say(L.t("Натисніть ще раз, щоб вийти"));
            return;
        }
        if (full) {
            toggleFull();
            backPause(false);
            return;
        }
        if (!back.isEmpty()) {
            State prev = back.pop();
            ++loadToken;
            show(prev);
            say(prev.title);
            backPause(true);
            return;
        }
        if (tab != T_HOME) {
            selectTab(T_HOME, true);
            backPause(true);
            return;
        }
        // Версія 32: вихід із програми на головний екран телефона музику не зупиняє (крім режиму «завжди»).
        backPause(true);
        moveTaskToBack(true);
    }

    /** Версія 30: «Назад» ставить на паузу (список — тільки коли в налаштуваннях «завжди»). */
    private void backPause(boolean listLevel) {
        if (listLevel && !"always".equals(Cfg.backPause(this))) return;
        Engine.pauseNow(this);
    }

    // ---------- Engine.Ui ----------

    @Override
    public void say(String text) {
        if (text == null || text.isEmpty()) return;
        if (screenReader()) listView.announceForAccessibility(text);
        else Toast.makeText(this, text, Toast.LENGTH_SHORT).show();
    }

    @Override
    public void changed() {
        boolean playing = Engine.playing();
        bPlay.setText(playing ? L.t("Пауза") : L.t("Грати"));
        bMute.setText(Engine.muted() ? L.t("Увімкнути звук") : L.t("Без звуку"));
        Item c = Engine.current();
        nowText.setText(c == null ? L.t("Нічого не грає") : (playing ? L.t("Грає: ") : L.t("Вибрано: ")) + c.title);
        // Версія 28: кнопки керування видно на всіх вкладках, поки щось грає.
        zCtl.setVisibility((layer() && !Engine.hasMedia()) || inPip ? View.GONE : View.VISIBLE);
        updateTime();
        layoutPlayer();
    }

    // ---------- Клавіші ----------

    private String downAction;
    /** Утримання вже спрацювало (підказка, перемотка, завантаження) — відпускання нічого не робить. */
    private boolean held;
    private long lastSeekAt;

    @Override
    public boolean dispatchKeyEvent(KeyEvent e) {
        keyAt = android.os.SystemClock.uptimeMillis();
        if (full && e.getAction() == KeyEvent.ACTION_DOWN) showControlsTemporarily();
        int code = e.getKeyCode();
        boolean typing = getCurrentFocus() == searchEdit && searchRow.getVisibility() == View.VISIBLE
                && (e.isPrintingKey() || code == KeyEvent.KEYCODE_DEL);
        String a = typing ? null : Keys.action(this, code);
        if (a == null) return super.dispatchKeyEvent(e);
        if (e.getAction() == KeyEvent.ACTION_DOWN) {
            if (e.getRepeatCount() == 0) {
                downAction = a;
                held = false;
                lastSeekAt = 0;
                return true;
            }
            long dt = e.getEventTime() - e.getDownTime();
            if (dt < 600 || !a.equals(downAction)) return true;
            if (Keys.PREV.equals(a) || Keys.NEXT.equals(a)) {
                // Перемотка, поки клавішу тримають: крок кожні півсекунди.
                long now = e.getEventTime();
                if (now - lastSeekAt >= 500) {
                    lastSeekAt = now;
                    Engine.step(this, Keys.NEXT.equals(a) ? 1 : -1);
                }
                held = true;
            } else if (!held) {
                held = true;
                if (Keys.hasHold(a)) hold(a);
                else say(Keys.name(a));
            }
            return true;
        }
        if (e.getAction() == KeyEvent.ACTION_UP) {
            if (a.equals(downAction)) {
                if (!held) perform(a);
                else if (Keys.PREV.equals(a) || Keys.NEXT.equals(a)) say(Engine.position());
            }
            downAction = null;
            return true;
        }
        return true;
    }

    private void seekStep(int dir) {
        Engine.step(this, dir);
        say((dir > 0 ? L.t("Вперед") : L.t("Назад")) + " " + Cfg.seek(this) + " " + L.t("с") + ". " + Engine.position());
    }

    /** Дія утримання клавіші. */
    private void hold(String a) {
        switch (a) {
            case Keys.PLAY: toggleMode(); break;
            case Keys.PREV: seekStep(-1); break;
            case Keys.NEXT: seekStep(1); break;
            case Keys.DL_AUDIO:
            case Keys.ZONE_UP: downloadTarget(false); break;
            case Keys.DL_VIDEO:
            case Keys.ZONE_DOWN: downloadTarget(true); break;
            case Keys.TAB_PREV: openSearch(); break;
            case Keys.TAB_NEXT: toggleFull(); break;
            case Keys.MUTE: voice(); break;
            case Keys.FULL: plus.menu(); break;
            case Keys.INFO: say(Engine.toggleRepeat(this) ? L.t("Повтор увімкнено") : L.t("Повтор вимкнено")); break;
            default: say(Keys.name(a));
        }
    }

    private void perform(String a) {
        switch (a) {
            case Keys.TAB_PREV: moveCursor(-1); break;
            case Keys.TAB_NEXT: moveCursor(1); break;
            case Keys.SEARCH: openSearch(); break;
            case Keys.PREV: Engine.prev(); break;
            case Keys.PLAY: Engine.toggle(this); break;
            case Keys.NEXT: Engine.next(); break;
            case Keys.BACK10: seekStep(-1); break;
            case Keys.FWD10: seekStep(1); break;
            case Keys.FULL: toggleFull(); break;
            case Keys.VOICE: voice(); break;
            case Keys.REPEAT: say(Engine.toggleRepeat(this) ? L.t("Повтор увімкнено") : L.t("Повтор вимкнено")); break;
            case Keys.INFO: say(Engine.info()); break;
            case Keys.PIP: enterPip(); break;
            case Keys.MENU: plus.menu(); break;
            case Keys.SLEEP: plus.sleepMenu(); break;
            case Keys.CH_NEXT: Plus.chapterStep(1); break;
            case Keys.CH_PREV: Plus.chapterStep(-1); break;
            case Keys.MODE: toggleMode(); break;
            case Keys.MUTE: say(Engine.toggleMute(this) ? L.t("Звук вимкнено") : L.t("Звук увімкнено")); break;
            case Keys.ZONE_UP: moveZone(-1); break;
            case Keys.ZONE_DOWN: moveZone(1); break;
            case Keys.DL_AUDIO: say(L.t("Утримайте клавішу, щоб завантажити аудіо")); break;
            case Keys.DL_VIDEO: say(L.t("Утримайте клавішу, щоб завантажити відео")); break;
            default: break;
        }
    }

    private boolean inside(View v, View parent) {
        while (v != null) {
            if (v == parent) return true;
            v = v.getParent() instanceof View ? (View) v.getParent() : null;
        }
        return false;
    }

    /** Видимі кнопки керування по порядку. */
    private List<View> controls() {
        List<View> out = new ArrayList<>();
        for (LinearLayout row : new LinearLayout[]{ctlRow1, ctlRow2}) {
            if (row.getVisibility() != View.VISIBLE) continue;
            for (int k = 0; k < row.getChildCount(); k++) {
                if (row.getChildAt(k).getVisibility() == View.VISIBLE) out.add(row.getChildAt(k));
            }
        }
        return out;
    }

    private void focusView(View v) {
        allowZoneChange();
        v.requestFocus();
        v.performAccessibilityAction(AccessibilityNodeInfo.ACTION_ACCESSIBILITY_FOCUS, null);
        if (!screenReader() && v instanceof TextView) say(((TextView) v).getText().toString());
    }

    /** 1 і 3: якщо фокус на кнопках керування — ходити по них, інакше — по вкладках (утримання 5 відкриває). */
    private void moveCursor(int dir) {
        View f = getCurrentFocus();
        if (f != null && inside(f, zCtl) && !ctlHidden()) {
            List<View> c = controls();
            int i = c.indexOf(f);
            int n = Math.max(0, Math.min(c.size() - 1, (i < 0 ? 0 : i + dir)));
            if (!c.isEmpty()) focusView(c.get(n));
            return;
        }
        int cur = tab;
        for (int k = 0; k < tabBtn.length; k++) if (tabBtn[k] == f) cur = k;
        int n = Math.max(1, Math.min(tabBtn.length - 1, cur + dir));
        tabCursor = true;
        focusView(tabBtn[n]);
        tabCursor = false;
    }

    private String zoneName(int z) {
        return z == Z_TABS ? L.t("Ярлики") : z == Z_LIST ? L.t("Ролики") : L.t("Керування");
    }

    /** 7 / 9: перейти в зону вище або нижче (вкладки — ролики — керування). */
    private void moveZone(int dir) {
        View f = getCurrentFocus();
        int cur = curZone;
        if (f != null) cur = inside(f, zTabs) ? Z_TABS : inside(f, zList) ? Z_LIST : inside(f, zCtl) ? Z_CTL : cur;
        if (cur < 0) cur = Z_LIST;
        List<Integer> zs = new ArrayList<>();
        if (zTabs.getVisibility() == View.VISIBLE) zs.add(Z_TABS);
        if (zList.getVisibility() == View.VISIBLE) zs.add(Z_LIST);
        if (zCtl.getVisibility() == View.VISIBLE && !ctlHidden()) zs.add(Z_CTL);
        int i = zs.indexOf(cur);
        int n = Math.max(0, Math.min(zs.size() - 1, (i < 0 ? 0 : i + dir)));
        if (zs.isEmpty()) return;
        int z = zs.get(n);
        View target;
        if (z == Z_TABS) target = tabTarget();
        else if (z == Z_CTL) target = bPlay;
        else {
            int pos = Math.max(0, listView.getFirstVisiblePosition());
            View row = listView.getChildAt(0);
            if (row != null) {
                listView.setSelection(pos);
                listView.requestFocus();
                target = row;
            } else target = listView;
        }
        curZone = z;
        focusView(target);
        if (!screenReader()) say(zoneName(z));
    }

    /** Аудіо ↔ відео; ролик продовжується з того самого місця. */
    private void toggleMode() {
        Cfg.put(this, Cfg.MODE, Cfg.audio(this) ? "video" : "audio");
        applyMode();
        say(Cfg.audio(this) ? L.t("Режим аудіо") : L.t("Режим відео"));
        refreshSettings();
    }

    /** Натиснути кнопку, вкладку чи пункт списку, на якому фокус. */
    private void pressFocused() {
        View f = getCurrentFocus();
        if (f == null) return;
        if (f == listView) {
            int pos = listView.getSelectedItemPosition();
            if (pos >= 0) click(pos);
            return;
        }
        for (int k = 0; k < tabBtn.length; k++) {
            if (tabBtn[k] == f) {
                selectTab(k, true);
                return;
            }
        }
        f.performClick();
    }

    /** Утримання 7 / 9: завантажити ролик, вибраний у списку, або той, що грає. */
    private void downloadTarget(boolean video) {
        Item it = null;
        if (getCurrentFocus() == listView) {
            int pos = listView.getSelectedItemPosition();
            if (pos >= 0 && pos < st.items.size() && st.items.get(pos).kind == Item.VIDEO) it = st.items.get(pos);
        }
        if (it == null) it = Engine.current();
        if (it == null || it.kind != Item.VIDEO || !it.url.startsWith("http")) {
            say(L.t("Спочатку виберіть ролик"));
            return;
        }
        download(it, video);
    }

    // ---------- Налаштування ----------

    private static final String[] VQ_KEYS = {"auto", "144", "240", "360", "480", "720", "1080", "save"};
    private static final String[] VQ_NAMES = {"Авто", "144p", "240p", "360p", "480p", "720p", "1080p", "Економія трафіку"};
    private static final String[] AQ_NAMES = {"Низька", "Середня", "Висока"};
    static final float[] SPEEDS = {0.5f, 0.75f, 1f, 1.25f, 1.5f, 1.75f, 2f};
    /** Версія 17: сповіщення зі звуком, без звуку або вимкнені. */
    private static final String[] NOTIF_NAMES = {"зі звуком", "без звуку", "вимкнені"};
    private static final int[] SUB_M = {15, 30, 60, 180, 360, 720, 1440, 0};
    private static final String[] SUB_NAMES = {"Кожні 15 хвилин", "Кожні 30 хвилин", "Щогодини", "Кожні 3 години", "Кожні 6 годин", "Кожні 12 годин", "Раз на добу", "Не перевіряти"};
    private static final String[] END_KEYS = {"next", "repeat", "stop"};
    private static final String[] END_NAMES = {"Грати наступний", "Повторити цей", "Зупинитися"};
    private static final String[] FMT_KEYS = {"m4a", "opus", "mp3"};
    private static final String[] FMT_NAMES = {"M4A", "Opus", "MP3"};
    private static final String[] VFMT_KEYS = {"mp4", "webm"};
    private static final String[] VFMT_NAMES = {"MP4", "WebM"};
    private static final String[] DLVQ_KEYS = {"play", "144", "240", "360", "480", "720", "1080", "best"};
    private static final String[] DLVQ_NAMES = {"Як для перегляду", "144p", "240p", "360p", "480p", "720p", "1080p", "Найкраща"};
    private static final String[] DLAQ_NAMES = {"Низька (MP3 128 кбіт/с)", "Середня (MP3 192 кбіт/с)", "Висока (MP3 320 кбіт/с)"};
    private static final int[] SEEKS = {5, 10, 15, 20, 30, 60};

    private static int indexOf(String[] a, String v) {
        for (int k = 0; k < a.length; k++) if (a[k].equals(v)) return k;
        return 0;
    }

    private String yesNo(boolean b) {
        return b ? L.t("так") : L.t("ні");
    }

    private String speedName(float s) {
        return String.format(Locale.US, "%s", s).replaceAll("\\.0$", "").replace('.', ',');
    }

    /** Розгорнуті розділи налаштувань (при переході на іншу вкладку все згортається). */
    private final java.util.Set<String> openGroups = new java.util.HashSet<>();

    private void group(List<Item> l, String key, String name, List<Item> children) {
        boolean open = openGroups.contains(key);
        l.add(Item.action(L.t(name) + (open ? L.t(", розгорнуто") : L.t(", згорнуто")) + ", " + L.count(children.size()), "grp:" + key));
        if (open) {
            for (Item c : children) {
                c.time = -2;
                l.add(c);
            }
        }
    }

    Item opt(String name, String value, String code) {
        return Item.action(L.t(name) + ": " + value, code);
    }

    private void showSettings() {
        List<Item> l = new ArrayList<>();
        String mode = Cfg.mode(this);

        List<Item> play = new ArrayList<>();
        play.add(opt(L.t("Режим"), ("video".equals(mode) ? L.t("відео") : L.t("аудіо"))
                + (Cfg.modeAlways(this) ? "" : L.t(", питати при запуску")), "set:mode"));
        play.add(opt(L.t("Якість відео"), L.t(VQ_NAMES[indexOf(VQ_KEYS, Cfg.vq(this))]), "set:vq"));
        play.add(opt(L.t("Якість звуку"), L.t(AQ_NAMES[Math.max(0, Math.min(2, Cfg.aq(this)))]), "set:aq"));
        play.add(opt(L.t("Швидкість"), speedName(Cfg.speed(this)), "set:speed"));
        play.add(opt(L.t("Крок перемотки"), Cfg.seek(this) + " " + L.t("с"), "set:seek"));
        play.add(opt(L.t("Після кінця ролика"), L.t(END_NAMES[indexOf(END_KEYS, Cfg.end(this))]), "set:end"));
        play.add(opt(L.t("Повтор ролика"), yesNo(Cfg.repeat(this)), "set:repeat"));
        play.add(opt(L.t("Продовжувати останній ролик при запуску"), yesNo(Cfg.resume(this)), "set:resume"));
        play.add(opt(L.t("Де шукати"), Yt.soundCloudOn() ? "SoundCloud" : "YouTube", "set:searchsrc"));
        play.add(opt("Пам'ятати, де зупинились", yesNo(PosMem.on(this)), "set:posmem"));
        play.add(opt(L.t("Маленьке вікно, коли виходите на головний екран"), yesNo(Cfg.pipAuto(this)), "set:pip"));
        play.add(opt(L.t("На весь екран, коли телефон повернули боком"), yesNo(Cfg.autoRotate(this)), "set:autorot"));
        int hd = Cfg.hideDelay(this);
        play.add(opt(L.t("Ховати кнопки на весь екран через"), hd == 0 ? L.t("не ховати") : hd + " " + L.t("с"), "set:hide"));
        play.add(opt(L.t("Перегляд Shorts"), Cfg.shortsOne(this) ? L.t("по одному на весь екран") : L.t("списком"), "set:shortsmode"));
        play.add(opt(L.t("Коли Short закінчився"), "next".equals(Cfg.shortsEnd(this)) ? L.t("грати наступний") : L.t("повторити той самий"), "set:shortsend"));
        play.add(opt(L.t("Кнопка «Назад» ставить на паузу"), "always".equals(Cfg.backPause(this)) ? L.t("завжди") : L.t("тільки при виході"), "set:backpause"));
        play.add(opt(L.t("Тема Shorts"), Cfg.shortsQuery(this), "set:shortsq"));
        play.add(opt(L.t("Звідки Shorts"), Cfg.shortsFromSubs(this) ? L.t("з моїх підписок") : L.t("з пошуку за темою"), "set:shortssrc"));
        play.add(opt(L.t("Положення відео"), Cfg.videoBottom(this) ? L.t("знизу") : L.t("зверху"), "set:vpos"));
        group(l, "play", L.t("Відтворення"), play);

        List<Item> skip = new ArrayList<>();
        plus.skipGroup(skip);
        group(l, "skip", "Пропуски, швидкість і звук", skip);

        List<Item> hide = new ArrayList<>();
        plus.feedGroup(hide);
        group(l, "hide", "Стрічка: що ховати", hide);

        List<Item> look = new ArrayList<>();
        look.add(opt(L.t("Фон"), L.t(BG_NAMES[Math.max(0, indexOf(BG_KEYS, Cfg.p(this).getString(BG_PREF, "wheat")))]), "set:bg"));
        look.add(opt(L.t("Кольори кнопок і значків"), L.t(PAL_NAMES[Math.max(0, indexOf(PAL_KEYS, Cfg.p(this).getString(PAL_PREF, "ua")))]), "set:pal"));
        look.add(opt(L.t("Значок програми"), L.t(Icons.NAMES[Icons.index(this)]), "set:icon"));
        look.add(opt(L.t("Показувати канал"), yesNo(Item.showCh), "set:show_ch"));
        look.add(opt(L.t("Показувати тривалість"), yesNo(Item.showDur), "set:show_dur"));
        look.add(opt(L.t("Показувати, коли опубліковано"), yesNo(Item.showDate), "set:show_date"));
        look.add(opt(L.t("Показувати кількість переглядів"), yesNo(Item.showViews), "set:show_views"));
        group(l, "look", L.t("Вигляд і підписи до роликів"), look);

        List<Item> lang = new ArrayList<>();
        String lc = Cfg.p(this).getString(L.PREF, "");
        lang.add(opt(L.t("Мова програми"), L.t(L.NAMES[Math.max(0, java.util.Arrays.asList(L.CODES).indexOf(lc))]), "set:lang"));
        lang.add(opt(L.t("Перекладати назви роликів"), yesNo(Translate.on(this)), "set:translate"));
        lang.add(opt(L.t("Перекладач назв"), L.t(Translate.MODE_NAMES[Translate.mode(this)]), "set:trmode"));
        lang.add(opt(L.t("Перекладач на телефоні: мови"), trModelText(), "set:trmodels"));
        group(l, "lang", L.t("Мова і переклад"), lang);

        // Версія 13: акаунт YouTube і підписки.
        List<Item> sub = new ArrayList<>();
        boolean on = Acct.on(this);
        sub.add(Item.action(on ? L.t("Вийти з акаунта YouTube") : L.t("Увійти в YouTube"), on ? "set:logout" : "set:login"));
        long synced = Cfg.p(this).getLong(Acct.PREF_SYNC, 0);
        sub.add(Item.action(L.t("Оновити підписки з акаунта") + (synced > 0 ? L.t(". Востаннє: ") + L.ago(synced) : ""), "set:acctsync"));
        sub.add(Item.action(L.t("Імпорт підписок з файла: Google Takeout, NewPipe, FreeTube, OPML"), "set:import"));
        sub.add(opt(L.t("Перевіряти нові відео з підписок"), L.t(SUB_NAMES[indexOfInt(SUB_M, Cfg.subMinutes(this))]), "set:subs"));
        sub.add(opt(L.t("Сповіщення"), L.t(NOTIF_NAMES[Math.max(0, Math.min(2, Cfg.notifMode(this)))]), "set:notifmode"));
        sub.add(opt(L.t("Тихі години сповіщень"), plus.quietText(), "set:p_quiet"));
        group(l, "subs", L.t("Акаунт YouTube"), sub);

        List<Item> dl = new ArrayList<>();
        dl.add(opt(L.t("Відео: формат"), VFMT_NAMES[indexOf(VFMT_KEYS, Cfg.dlVfmt(this))], "set:dlvfmt"));
        dl.add(opt(L.t("Відео: якість"), L.t(DLVQ_NAMES[indexOf(DLVQ_KEYS, Cfg.dlVq(this))]), "set:dlvq"));
        dl.add(opt(L.t("Аудіо: формат"), FMT_NAMES[indexOf(FMT_KEYS, Cfg.dlFmt(this))], "set:fmt"));
        dl.add(opt(L.t("Аудіо: якість"), L.t(DLAQ_NAMES[Math.max(0, Math.min(2, Cfg.dlAq(this)))]), "set:dlaq"));
        dl.add(opt(L.t("Робота у фоні без обмежень батареї"), yesNo(Cfg.batteryFree(this)), "set:battery"));
        plus.downloadGroup(dl);
        group(l, "dl", L.t("Завантаження"), dl);

        List<Item> bk = new ArrayList<>();
        plus.backupGroup(bk);
        group(l, "bk", "Резервна копія і мережа", bk);

        List<Item> keys = new ArrayList<>();
        keys.add(opt(L.t("Призначити клавішу голосового пошуку"), Keys.keyName(Keys.get(this, Keys.VOICE)), "set:key:" + Keys.VOICE));
        keys.add(Item.action(L.t("Клавіші: призначення всіх дій"), "set:keys"));
        keys.add(opt(L.t("Гортання жестами не виходить за межі зони"), yesNo(Cfg.p(this).getBoolean(ZONE_LOCK, true)), "set:zone"));
        keys.add(opt(L.t("Кнопки керування для скрінрідера"), L.t(CTL_NAMES[Math.max(0, Math.min(2, Cfg.ctlReader(this)))]), "set:ctlsr"));
        group(l, "keys", L.t("Клавіші і жести"), keys);

        List<Item> upd = new ArrayList<>();
        upd.add(opt(L.t("Автооновлення"), yesNo(Updater.autoOn(this)), "set:auto"));
        upd.add(Item.action(L.t("Перевірити оновлення зараз. Збірка ") + BuildConfig.VERSION_CODE, "set:update"));
        upd.add(Item.action(L.t("Що нового у збірці ") + BuildConfig.VERSION_CODE, "whatsnew"));
        upd.add(opt(L.t("Журнал роботи"), Journal.isOn(this) ? L.t("увімкнено") : L.t("вимкнено"), "set:journal"));
        upd.add(Item.action(L.t("Надіслати журнал розробнику"), "set:send"));
        upd.add(Item.action(L.t("Очистити журнал"), "set:clear"));
        group(l, "upd", L.t("Оновлення і журнал"), upd);

        List<Item> lic = new ArrayList<>();
        lic.add(Item.action(L.t("Стан: ") + Activation.status(this) + (Activation.active(this) ? ""
                : NikaGuard.nikaOn(this) ? L.t(". Ніка ввімкнена, відео й звук грають") : L.t(". Без Ніки відео й звук не грають")), "set:keystate"));
        if (Activation.pending(this)) lic.add(Item.action(L.t("Запит на ключ надіслано, чекаємо підтвердження розробника"), "set:keyask"));
        lic.add(Item.action(L.t("Код телефона: ") + Activation.code(this) + L.t(". Натисніть, щоб скопіювати"), "set:keycopy"));
        lic.add(Item.action(L.t("Попросити ключ через інтернет"), "set:keyask"));
        lic.add(Item.action(L.t("Ввести ключ"), "set:keyenter"));
        group(l, "licence", "Ключ без Ніки", lic);

        Engine.player(this);
        List<Item> fx = new ArrayList<>();
        if (!SoundFx.available()) {
            fx.add(Item.action(L.t("Підсилення й еквалайзер на цьому телефоні недоступні"), "set:fxnone"));
        } else {
            fx.add(opt("Підсилення тихого звуку", L.t(SoundFx.GAINS[SoundFx.gainIndex(this)] == 0 ? "Вимкнено"
                    : "+" + SoundFx.GAINS[SoundFx.gainIndex(this)] + " дБ"), "set:fxgain"));
            fx.add(opt("Режим звуку", L.t(SoundFx.PRESETS[Math.max(0, Math.min(SoundFx.MANUAL, Cfg.p(this).getInt(SoundFx.K_PRESET, 0)))]), "set:fxpreset"));
            fx.add(opt("Баси", SoundFx.BASS[SoundFx.bassIndex(this)] == 0 ? L.t("Вимкнено") : (SoundFx.BASS[SoundFx.bassIndex(this)] / 10) + "%", "set:fxbass"));
            if (SoundFx.bandCount() > 0) fx.add(Item.action(L.t("Ручне налаштування смуг"), "set:fxbands"));
            fx.add(Item.action(L.t("Скинути звук"), "set:fxreset"));
        }
        group(l, "sound", "Звук: підсилення й еквалайзер", fx);

        if (Cfg.p(this).getBoolean(NikaGuard.DEV, false)) {
            l.add(opt(L.t("Перевіряти, що ввімкнена Ніка"), yesNo(NikaGuard.enabled(this)), "set:needNika"));
        }
        l.add(Item.action(L.t("Про програму"), "set:about"));
        State s = state(L.t("Налаштування"), "settings", l, null);
        if ("settings".equals(st.key)) showSame(s);
        else show(s);
    }

    /** Розгорнути або згорнути розділ; фокус лишається на заголовку розділу. */
    private void toggleGroup(String key) {
        int pos = -1;
        for (int k = 0; k < st.items.size(); k++) if (("grp:" + key).equals(st.items.get(k).extra)) pos = k;
        if (!openGroups.remove(key)) openGroups.add(key);
        if ("keys".equals(st.key)) showKeys();
        else showSettings();
        say(openGroups.contains(key) ? L.t("Розгорнуто") : L.t("Згорнуто"));
        final int p = pos;
        if (p >= 0) main.postDelayed(() -> {
            View v = listView.getChildAt(p - listView.getFirstVisiblePosition());
            if (v != null) {
                allowZoneChange();
                v.performAccessibilityAction(AccessibilityNodeInfo.ACTION_ACCESSIBILITY_FOCUS, null);
            }
        }, 150);
    }

    private static int indexOfInt(int[] a, int v) {
        for (int k = 0; k < a.length; k++) if (a[k] == v) return k;
        return 1;
    }

    interface Pick {
        void pick(int which);
    }

    void choose(String title, String[] names, int checked, Pick p) {
        new AlertDialog.Builder(this)
                .setTitle(title)
                .setSingleChoiceItems(names, checked, (d, w) -> {
                    d.dismiss();
                    setAt = android.os.SystemClock.uptimeMillis();
                    p.pick(w);
                    refreshSettings();
                })
                .setNegativeButton(L.t("Скасувати"), null)
                .show();
    }

    void refreshSettings() {
        if (tab == T_SET && "settings".equals(st.key)) {
            int pos = listView.getSelectedItemPosition();
            showSettings();
            if (pos >= 0 && !screenReader()) listView.setSelection(pos);
            backToSetting(false);
        }
    }

    /** Версія 53 / 29: пункт, який людина щойно змінила, і коли. */
    private String setCode = "";
    private long setAt = 0;

    /**
     * Версія 53 / 29: після зміни фокус лишається на тому самому пункті, і читається його нове значення.
     * Коли список оновився сам (наприклад, щось дозавантажилось), фокус не чіпаємо.
     */
    private void backToSetting(boolean again) {
        final String code = setCode;
        final State was = st;
        if (code.isEmpty() || !screenReader() || android.os.SystemClock.uptimeMillis() - setAt > 1500) return;
        main.removeCallbacks(setFocus);
        setFocus = () -> {
            if (st.items.isEmpty() || !was.key.equals(st.key)) return;
            int at = -1;
            for (int k = 0; k < st.items.size(); k++) if (code.equals(st.items.get(k).extra)) at = k;
            if (at < 0) return;
            View v = listView.getChildAt(at - listView.getFirstVisiblePosition());
            if (v == null) {
                if (again) return;
                listView.setSelection(at);
                setAt = android.os.SystemClock.uptimeMillis();
                backToSetting(true);
                return;
            }
            allowZoneChange();
            if (v.isAccessibilityFocused()) v.performAccessibilityAction(AccessibilityNodeInfo.ACTION_CLEAR_ACCESSIBILITY_FOCUS, null);
            v.performAccessibilityAction(AccessibilityNodeInfo.ACTION_ACCESSIBILITY_FOCUS, null);
        };
        main.postDelayed(setFocus, 350);
    }

    private Runnable setFocus = () -> { };

    private void setting(String k) {
        if (plus.setting(k)) return;
        switch (k) {
            case "mode":
                choose(L.t("Режим"), new String[]{L.t("Аудіо, завжди"), L.t("Відео, завжди"), L.t("Питати при кожному запуску")},
                        Cfg.modeAlways(this) ? ("video".equals(Cfg.mode(this)) ? 1 : 0) : 2, w -> {
                            if (w == 2) {
                                Cfg.put(this, Cfg.MODE_ALWAYS, false);
                            } else {
                                Cfg.put(this, Cfg.MODE, w == 1 ? "video" : "audio");
                                Cfg.put(this, Cfg.MODE_ALWAYS, true);
                                applyMode();
                            }
                        });
                break;
            case "vq":
                choose(L.t("Якість відео"), L.all(VQ_NAMES), indexOf(VQ_KEYS, Cfg.vq(this)), w -> Cfg.put(this, Cfg.VQ, VQ_KEYS[w]));
                break;
            case "aq":
                choose(L.t("Якість звуку"), L.all(AQ_NAMES), Cfg.aq(this), w -> Cfg.put(this, Cfg.AQ, w));
                break;
            case "speed": {
                String[] n = new String[SPEEDS.length];
                int cur = 2;
                for (int i = 0; i < SPEEDS.length; i++) {
                    n[i] = speedName(SPEEDS[i]) + (SPEEDS[i] == 1f ? L.t(", звичайна") : "");
                    if (Math.abs(SPEEDS[i] - Cfg.speed(this)) < 0.01) cur = i;
                }
                choose(L.t("Швидкість"), n, cur, w -> {
                    Cfg.put(this, Cfg.SPEED, SPEEDS[w]);
                    plus.speedSaid();
                });
                break;
            }
            case "end":
                choose(L.t("Після кінця ролика"), L.all(END_NAMES), indexOf(END_KEYS, Cfg.end(this)), w -> Cfg.put(this, Cfg.END, END_KEYS[w]));
                break;
            case "repeat":
                Engine.toggleRepeat(this);
                refreshSettings();
                say(L.t("Повтор ") + (Cfg.repeat(this) ? L.t("увімкнено") : L.t("вимкнено")));
                break;
            case "resume":
                Cfg.put(this, Cfg.RESUME, !Cfg.resume(this));
                refreshSettings();
                break;
            case "pip":
                Cfg.put(this, Cfg.PIP_AUTO, !Cfg.pipAuto(this));
                refreshSettings();
                break;
            case "ctlsr":
                choose(L.t("Кнопки керування для скрінрідера"), L.all(CTL_NAMES), Math.max(0, Math.min(2, Cfg.ctlReader(this))), w -> {
                    Cfg.put(this, Cfg.CTL_READER, w);
                    applyCtlForReader();
                    refreshSettings();
                });
                break;
            case "autorot":
                Cfg.p(this).edit().putBoolean(Cfg.AUTO_ROTATE, !Cfg.autoRotate(this)).apply();
                refreshSettings();
                break;
            case "hide": {
                String[] n = new String[HIDE_DELAYS.length];
                int cur = 2;
                for (int i = 0; i < HIDE_DELAYS.length; i++) {
                    n[i] = HIDE_DELAYS[i] == 0 ? L.t("не ховати") : HIDE_DELAYS[i] + " " + L.t("с");
                    if (HIDE_DELAYS[i] == Cfg.hideDelay(this)) cur = i;
                }
                choose(L.t("Ховати кнопки на весь екран через"), n, cur, w -> Cfg.put(this, Cfg.HIDE_DELAY, HIDE_DELAYS[w]));
                break;
            }
            case "subs":
                choose(L.t("Перевіряти нові відео"), L.all(SUB_NAMES), indexOfInt(SUB_M, Cfg.subMinutes(this)), w -> {
                    Cfg.put(this, Cfg.SUB_MIN, SUB_M[w]);
                    Subs.schedule(this);
                });
                break;
            case "vpos":
                choose(L.t("Положення відео"), new String[]{L.t("зверху"), L.t("знизу")},
                        Cfg.videoBottom(this) ? 1 : 0, w -> {
                            Cfg.put(this, Cfg.VIDEO_BOTTOM, w == 1);
                            layoutPlayer();
                        });
                break;
            case "shortssrc":
                choose(L.t("Звідки Shorts"), new String[]{L.t("з моїх підписок"), L.t("з пошуку за темою")},
                        Cfg.shortsFromSubs(this) ? 0 : 1, w -> Cfg.put(this, Cfg.SHORTS_SUBS, w == 0));
                break;
            case "backpause":
                choose(L.t("Кнопка «Назад» ставить на паузу"), new String[]{L.t("тільки при виході"), L.t("завжди")},
                        "always".equals(Cfg.backPause(this)) ? 1 : 0, w -> Cfg.put(this, Cfg.BACK_PAUSE, w == 1 ? "always" : "exit"));
                break;
            case "shortsend":
                choose(L.t("Коли Short закінчився"), new String[]{L.t("повторити той самий"), L.t("грати наступний")},
                        "next".equals(Cfg.shortsEnd(this)) ? 1 : 0, w -> Cfg.put(this, Cfg.SHORTS_END, w == 1 ? "next" : "repeat"));
                break;
            case "shortsq": {
                final android.widget.EditText et = new android.widget.EditText(this);
                et.setText(Cfg.shortsQuery(this));
                et.setSingleLine(true);
                new android.app.AlertDialog.Builder(this).setTitle(L.t("Тема Shorts")).setView(et)
                        .setPositiveButton(L.t("Зберегти"), (d, w) -> { Cfg.put(this, Cfg.SHORTS_Q, et.getText().toString().trim()); refreshSettings(); })
                        .setNegativeButton(L.t("Скасувати"), null).show();
                break;
            }
            case "shortsmode":
                choose(L.t("Перегляд Shorts"), new String[]{L.t("списком"), L.t("по одному на весь екран")},
                        Cfg.shortsOne(this) ? 1 : 0, w -> Cfg.put(this, Cfg.SHORTS_ONE, w == 1));
                break;
            case "notifmode":
                choose(L.t("Сповіщення"), L.all(NOTIF_NAMES), Math.max(0, Math.min(2, Cfg.notifMode(this))),
                        w -> Cfg.put(this, Cfg.NOTIF_MODE, w));
                break;
            case "login":
                login();
                break;
            case "logout":
                confirm(L.t("Вийти з акаунта YouTube? Підписки залишаться в Плейстрімі."), () -> {
                    Acct.logout(this);
                    say(L.t("Ви вийшли з акаунта"));
                    refreshSettings();
                });
                break;
            case "acctsync":
                syncSubs();
                break;
            case "import":
                importSubs();
                break;
            case "fmt":
                choose(L.t("Формат звуку для завантаження"), FMT_NAMES, indexOf(FMT_KEYS, Cfg.dlFmt(this)), w -> Cfg.put(this, Cfg.DL_FMT, FMT_KEYS[w]));
                break;
            case "keys":
                showKeys();
                break;
            case "seek": {
                String[] n = new String[SEEKS.length];
                int cur = 1;
                for (int i = 0; i < SEEKS.length; i++) {
                    n[i] = SEEKS[i] + " " + L.t("с");
                    if (SEEKS[i] == Cfg.seek(this)) cur = i;
                }
                choose(L.t("Крок перемотки"), n, cur, w -> Cfg.put(this, Cfg.SEEK, SEEKS[w]));
                break;
            }
            case "bg":
                choose(L.t("Фон"), L.all(BG_NAMES), indexOf(BG_KEYS, Cfg.p(this).getString(BG_PREF, "wheat")), w -> {
                    Cfg.put(this, BG_PREF, BG_KEYS[w]);
                    applyBackground();
                });
                break;
            case "pal":
                choose(L.t("Кольори кнопок і значків"), L.all(PAL_NAMES), Math.max(0, indexOf(PAL_KEYS, Cfg.p(this).getString(PAL_PREF, "ua"))), w -> {
                    Cfg.put(this, PAL_PREF, PAL_KEYS[w]);
                    loadPalette(this);
                    Journal.add(this, "кольори: " + PAL_KEYS[w]);
                    say(L.t("Кольори змінено"));
                    main.postDelayed(this::recreate, 600);
                });
                break;
            case "icon":
                choose(L.t("Значок програми"), L.all(Icons.NAMES), Icons.index(this), w -> {
                    Icons.set(this, w);
                    say(L.t("Значок програми змінено. Телефону може знадобитися кілька секунд, щоб оновити робочий стіл."));
                    refreshSettings();
                });
                break;
            case "show_ch":
            case "show_dur":
            case "show_date":
            case "show_views":
                Cfg.put(this, k, !Cfg.p(this).getBoolean(k, true));
                Item.loadFlags(this);
                refreshSettings();
                break;
            case "battery":
                Cfg.askBatteryFree(this);
                break;
            case "dlvfmt":
                choose(L.t("Відео: формат"), VFMT_NAMES, indexOf(VFMT_KEYS, Cfg.dlVfmt(this)), w -> Cfg.put(this, Cfg.DL_VFMT, VFMT_KEYS[w]));
                break;
            case "dlvq":
                choose(L.t("Відео: якість"), L.all(DLVQ_NAMES), indexOf(DLVQ_KEYS, Cfg.dlVq(this)), w -> Cfg.put(this, Cfg.DL_VQ, DLVQ_KEYS[w]));
                break;
            case "dlaq":
                choose(L.t("Аудіо: якість"), L.all(DLAQ_NAMES), Math.max(0, Math.min(2, Cfg.dlAq(this))), w -> Cfg.put(this, Cfg.DL_AQ, w));
                break;
            case "lang": {
                String cur = Cfg.p(this).getString(L.PREF, "");
                choose(L.t("Мова програми"), L.all(L.NAMES), Math.max(0, java.util.Arrays.asList(L.CODES).indexOf(cur)), w -> {
                    Cfg.put(this, L.PREF, L.CODES[w]);
                    L.init(this);
                    Translate.autoModel(this);
                    Engine.bg.execute(Yt::relocalize);
                    Library.save(this, Library.HOME, new ArrayList<>());
                    recreate();
                });
                break;
            }
            case "trmode":
                choose(L.t("Перекладач назв"), L.all(Translate.MODE_NAMES), Translate.mode(this), w -> {
                    Cfg.put(this, Translate.MODE, w);
                    refreshSettings();
                    if (w == 1) {
                        say(L.t("Тільки онлайн"));
                    } else if (!Cfg.p(this).getBoolean("trm_" + L.titleLang(), false)) {
                        trDownload(L.titleLang());
                    } else {
                        say(L.t(Translate.MODE_NAMES[w]));
                    }
                });
                break;
            case "trmodels":
                trModels();
                break;
            case "translate":
                Cfg.put(this, Translate.PREF, !Translate.on(this));
                refreshSettings();
                say(Translate.on(this) ? L.t("Переклад назв увімкнено") : L.t("Переклад назв вимкнено"));
                break;
            case "keystate":
                say(Activation.status(this));
                break;
            case "keycopy": {
                android.content.ClipboardManager cm = (android.content.ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
                cm.setPrimaryClip(android.content.ClipData.newPlainText("code", Activation.code(this)));
                say(L.t("Код скопійовано"));
                break;
            }
            case "keyask":
                askKey();
                break;
            case "keyenter":
                enterKey();
                break;
            case "fxnone":
                say(L.t("Підсилення й еквалайзер на цьому телефоні недоступні"));
                break;
            case "fxgain": {
                String[] names = new String[SoundFx.GAINS.length];
                for (int i = 0; i < names.length; i++) names[i] = L.t(SoundFx.GAINS[i] == 0 ? "Вимкнено" : "+" + SoundFx.GAINS[i] + " дБ");
                choose(L.t("Підсилення тихого звуку"), names, SoundFx.gainIndex(this), idx -> {
                    Cfg.put(this, SoundFx.K_GAIN, SoundFx.GAINS[idx]);
                    SoundFx.apply(this);
                });
                break;
            }
            case "fxpreset": {
                String[] names = new String[SoundFx.PRESETS.length - 1];
                for (int i = 0; i < names.length; i++) names[i] = L.t(SoundFx.PRESETS[i]);
                choose(L.t("Режим звуку"), names, Math.min(names.length - 1, Cfg.p(this).getInt(SoundFx.K_PRESET, 0)), idx -> {
                    Cfg.put(this, SoundFx.K_PRESET, idx);
                    if (idx == 3 && Cfg.p(this).getInt(SoundFx.K_BASS, 0) == 0) Cfg.put(this, SoundFx.K_BASS, 500);
                    SoundFx.apply(this);
                });
                break;
            }
            case "fxbass": {
                String[] names = new String[SoundFx.BASS.length];
                for (int i = 0; i < names.length; i++) names[i] = SoundFx.BASS[i] == 0 ? L.t("Вимкнено") : (SoundFx.BASS[i] / 10) + "%";
                choose(L.t("Баси"), names, SoundFx.bassIndex(this), idx -> {
                    Cfg.put(this, SoundFx.K_BASS, SoundFx.BASS[idx]);
                    SoundFx.apply(this);
                });
                break;
            }
            case "searchsrc":
                choose(L.t("Де шукати"), new String[]{"YouTube", "SoundCloud"}, Yt.soundCloudOn() ? 1 : 0,
                        w -> Cfg.put(this, "search_src", w == 1 ? "soundcloud" : "youtube"));
                break;
            case "fxbands":
                fxFromPanel = false;
                fxBands();
                break;
            case "fxreset":
                SoundFx.reset(this);
                say(L.t("Звук скинуто"));
                refreshSettings();
                break;
            case "posmem":
                Cfg.put(this, PosMem.PREF, !PosMem.on(this));
                refreshSettings();
                break;
            case "needNika":
                Cfg.put(this, NikaGuard.NEED, !NikaGuard.enabled(this));
                guardShown = false;
                guardFails = 0;
                refreshSettings();
                break;
            case "zone":
                Cfg.put(this, ZONE_LOCK, !Cfg.p(this).getBoolean(ZONE_LOCK, true));
                refreshSettings();
                break;
            case "auto":
                Cfg.put(this, Updater.PREF_AUTO, !Updater.autoOn(this));
                refreshSettings();
                break;
            case "update":
                Updater.check(this, true, this::say);
                break;
            case "journal":
                Cfg.put(this, "journal", !Journal.isOn(this));
                refreshSettings();
                break;
            case "send":
                sendJournal();
                break;
            case "clear":
                Journal.clear(this);
                say(L.t("Журнал очищено"));
                break;
            case "about":
                AlertDialog aboutDlg = new AlertDialog.Builder(this)
                        .setTitle(L.t("Ніка Плейстрім") + ", " + L.t("збірка") + " " + BuildConfig.VERSION_CODE)
                        .setMessage(L.t("Безкоштовна програма для перегляду і прослуховування YouTube без входу і без реклами, зручна з Нікою і кнопковим телефоном.")
                                + "\n\n" + L.t("Розробник: Володимир Шубинець") + "\n" + L.t("Спонсор проєкту: Анатолій Соломаха")
                                + "\n\n" + L.t("Якщо вам подобається цей застосунок, допоможіть, будь ласка, донатом для подальшого розвитку цього проєкту.")
                                + "\n" + L.t("Картка для донату: 5355 2800 3680 8622, Володимир Шубинець")
                                + "\n" + L.t("Зв'язок: Telegram t.me/Volodymyr0412sh, пошта volodymyrsh0412@gmail.com")
                                + "\n\n" + L.t("Відкритий код, ліцензія GNU GPL 3. Використано бібліотеку NewPipeExtractor")
                                + " " + BuildConfig.NPE_VERSION + " (TeamNewPipe, GPL 3), Media3 ExoPlayer (Apache 2.0). "
                                + L.t("Програма не пов'язана з YouTube, TikTok чи Google.")
                                + "\n\n" + L.t("Пропуск реклами й справжні назви: дані SponsorBlock і DeArrow, sponsor.ajay.app, ліцензія CC BY-NC-SA 4.0. Дизлайки: returnyoutubedislike.com. Тексти пісень: lrclib.net."))
                        .setNeutralButton(L.t("Копіювати картку"), (d, w) -> {
                            android.content.ClipboardManager cm = (android.content.ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
                            cm.setPrimaryClip(android.content.ClipData.newPlainText("card", "5355280036808622"));
                            say(L.t("Номер картки скопійовано"));
                        })
                        .setNegativeButton(L.t("Написати розробнику"), (d, w) -> new AlertDialog.Builder(this)
                                .setItems(new String[]{"Telegram", L.t("Пошта")}, (d2, k2) -> {
                                    try {
                                        if (k2 == 0) startActivity(new Intent(Intent.ACTION_VIEW, android.net.Uri.parse("https://t.me/Volodymyr0412sh")));
                                        else startActivity(new Intent(Intent.ACTION_SENDTO, android.net.Uri.parse("mailto:volodymyrsh0412@gmail.com")));
                                    } catch (Exception ignored) { }
                                }).show())
                        .setPositiveButton(L.t("Закрити"), null)
                        .create();
                aboutDlg.show();
                devTap(aboutDlg);
                break;
            default:
                if (k.startsWith("key:")) assignKey(k.substring(4));
                else if ("keys_reset".equals(k)) {
                    Keys.reset(this);
                    say(L.t("Клавіші як спочатку"));
                    showKeys();
                }
        }
    }

    private void showKeys() {
        List<Item> l = new ArrayList<>();
        for (int g = 0; g < Keys.GROUPS.length; g++) {
            List<Item> ch = new ArrayList<>();
            for (int k = 1; k < Keys.GROUPS[g].length; k++) {
                String a = Keys.GROUPS[g][k];
                ch.add(Item.action(Keys.name(a) + ": " + Keys.keyName(Keys.get(this, a)), "set:key:" + a));
            }
            group(l, "k" + g, L.t(Keys.GROUPS[g][0]), ch);
        }
        l.add(Item.action(L.t("Повернути клавіші як спочатку"), "set:keys_reset"));
        State s = state(L.t("Клавіші"), "keys", l, null);
        if ("keys".equals(st.key)) showSame(s);
        else push(s);
    }

    private void assignKey(String a) {
        AlertDialog d = new AlertDialog.Builder(this)
                .setTitle(Keys.name(a))
                .setMessage(L.t("Натисніть клавішу, яку призначити. Зараз: ") + Keys.keyName(Keys.get(this, a))
                        + L.t(". Кнопка «Прибрати» знімає клавішу."))
                .setNeutralButton(L.t("Прибрати"), (x, w) -> {
                    Cfg.put(this, "key_" + a, 0);
                    afterKeys();
                })
                .setNegativeButton(L.t("Скасувати"), null)
                .create();
        d.setOnKeyListener((x, code, ev) -> {
            if (code == KeyEvent.KEYCODE_BACK || code == KeyEvent.KEYCODE_DPAD_CENTER || code == KeyEvent.KEYCODE_ENTER
                    || code == KeyEvent.KEYCODE_DPAD_UP || code == KeyEvent.KEYCODE_DPAD_DOWN
                    || code == KeyEvent.KEYCODE_DPAD_LEFT || code == KeyEvent.KEYCODE_DPAD_RIGHT) {
                return false;
            }
            if (ev.getAction() == KeyEvent.ACTION_UP) {
                Keys.set(this, a, code);
                d.dismiss();
                say(Keys.name(a) + L.t(": клавіша ") + Keys.keyName(code));
                afterKeys();
            }
            return true;
        });
        d.show();
    }

    private void afterKeys() {
        if ("keys".equals(st.key)) {
            showKeys();
            backToSetting(false);
        } else refreshSettings();
    }

    private void sendJournal() {
        EditText note = new EditText(this);
        note.setHint(L.t("Що сталося (можна не писати)"));
        note.setContentDescription(L.t("Що сталося"));
        // Версія 40 / 16: як з людиною зв'язатись (розробник побачить це в повідомленні від бота).
        EditText contact = new EditText(this);
        contact.setHint(L.t("Як з вами зв'язатись: Telegram чи телефон (можна не писати)"));
        contact.setContentDescription(L.t("Як з вами зв'язатись"));
        contact.setText(Cfg.p(this).getString("log_contact", ""));
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.addView(note);
        box.addView(contact);
        new AlertDialog.Builder(this)
                .setTitle(L.t("Надіслати журнал розробнику"))
                .setView(box)
                .setPositiveButton(L.t("Надіслати"), (x, w) -> {
                    String ct = contact.getText().toString().trim();
                    Cfg.put(this, "log_contact", ct);
                    String n = note.getText().toString() + (ct.isEmpty() ? "" : " | " + L.t("Зв'язок") + ": " + ct);
                    say(L.t("Надсилаю журнал"));
                    Engine.bg.execute(() -> {
                        String r = LogSend.send(this, n);
                        main.post(() -> say(r == null ? L.t("Журнал надіслано. Дякуємо!") : L.t("Не вдалося надіслати: ") + r));
                    });
                })
                .setNegativeButton(L.t("Скасувати"), null)
                .show();
    }
}
