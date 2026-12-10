package ua.nika.playstream;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.app.PictureInPictureParams;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ActivityInfo;
import android.content.pm.PackageManager;
import android.content.res.Configuration;
import android.graphics.Color;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.speech.RecognizerIntent;
import android.text.InputType;
import android.util.Rational;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.view.accessibility.AccessibilityManager;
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
    private static final int T_HOME = 0, T_DISCOVER = 1, T_SUBS = 2, T_LIB = 3, T_SET = 4;
    private static final String[] TABS = {"Головна", "Домашня сторінка", "Підписки", "Бібліотека", "Налаштування"};
    private static final int REQ_VOICE = 11;

    private final Handler main = new Handler(Looper.getMainLooper());

    private LinearLayout content;
    private FrameLayout playerBox;
    private PlayerView playerView;
    private TextView hdrTabs, hdrList, hdrCtl, nowText;
    private HorizontalScrollView tabsScroll;
    private final Button[] tabBtn = new Button[TABS.length];
    private LinearLayout searchRow, ctlRow1, ctlRow2;
    private EditText searchEdit;
    private ListView listView;
    private Button bPlay, bFull, bPip;

    private int tab = T_HOME;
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
        buildUi();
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
        if (Build.VERSION.SDK_INT >= 33 && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS}, 1);
        }
        Updater.autoCheck(this, this::say);
        selectTab(T_HOME, false);
        askModeThen(() -> {
            applyMode();
            if (!handleIntent(getIntent()) && !Engine.hasMedia() && Cfg.resume(this)) {
                if (Engine.resumeLast(this, true)) say("Продовжую: " + Cfg.p(this).getString(Cfg.LAST_TITLE, ""));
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
            default: return false;
        }
    }

    private int dp(int v) {
        return (int) TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v, getResources().getDisplayMetrics());
    }

    private TextView heading(String text) {
        TextView t = new TextView(this);
        t.setText(text);
        t.setTextSize(13);
        t.setTextColor(Color.rgb(170, 170, 170));
        t.setPadding(dp(8), dp(2), dp(8), dp(2));
        ViewCompat.setAccessibilityHeading(t, true);
        return t;
    }

    private Button button(String text, View.OnClickListener l) {
        Button b = new Button(this);
        b.setText(text);
        b.setAllCaps(false);
        b.setTextSize(15);
        b.setOnClickListener(l);
        return b;
    }

    private void buildUi() {
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        FrameLayout root = new FrameLayout(this);
        root.setBackgroundColor(Color.rgb(18, 18, 18));
        content = new LinearLayout(this);
        content.setOrientation(LinearLayout.VERTICAL);
        root.addView(content, new FrameLayout.LayoutParams(-1, -1));

        playerBox = new FrameLayout(this);
        playerBox.setBackgroundColor(Color.BLACK);
        playerView = new PlayerView(this);
        playerView.setUseController(false);
        playerView.setResizeMode(AspectRatioFrameLayout.RESIZE_MODE_FIT);
        playerView.setFocusable(false);
        playerView.setContentDescription("Відео");
        playerView.setOnClickListener(v -> showControlsTemporarily());
        playerBox.addView(playerView, new FrameLayout.LayoutParams(-1, -1));
        content.addView(playerBox, new LinearLayout.LayoutParams(-1, 0));

        hdrTabs = heading("Вкладки");
        content.addView(hdrTabs);
        tabsScroll = new HorizontalScrollView(this);
        tabsScroll.setHorizontalScrollBarEnabled(false);
        LinearLayout tabsRow = new LinearLayout(this);
        for (int k = 0; k < TABS.length; k++) {
            final int idx = k;
            Button t = button(TABS[k], v -> selectTab(idx, true));
            t.setOnFocusChangeListener((v, has) -> {
                if (has && idx != tab && !v.isInTouchMode()) selectTab(idx, false);
            });
            tabBtn[k] = t;
            tabsRow.addView(t);
        }
        tabsScroll.addView(tabsRow);
        content.addView(tabsScroll);

        searchRow = new LinearLayout(this);
        searchEdit = new EditText(this);
        searchEdit.setHint("Що шукати");
        searchEdit.setContentDescription("Поле пошуку");
        searchEdit.setSingleLine(true);
        searchEdit.setInputType(InputType.TYPE_CLASS_TEXT);
        searchEdit.setImeOptions(EditorInfo.IME_ACTION_SEARCH);
        searchEdit.setTextColor(Color.WHITE);
        searchEdit.setOnEditorActionListener((v, id, ev) -> {
            doSearch(searchEdit.getText().toString());
            return true;
        });
        searchRow.addView(searchEdit, new LinearLayout.LayoutParams(0, -2, 1));
        searchRow.addView(button("Шукати", v -> doSearch(searchEdit.getText().toString())));
        searchRow.setVisibility(View.GONE);
        content.addView(searchRow);

        hdrList = heading("Ролики");
        content.addView(hdrList);
        listView = new ListView(this);
        listView.setDivider(null);
        adapter = new ArrayAdapter<Item>(this, 0, new ArrayList<>()) {
            @Override
            public View getView(int position, View convert, ViewGroup parent) {
                TextView t = convert instanceof TextView ? (TextView) convert : new TextView(MainActivity.this);
                Item it = getItem(position);
                t.setText(it == null ? "" : it.line());
                t.setTextSize(18);
                t.setTextColor(Color.WHITE);
                t.setPadding(dp(12), dp(10), dp(12), dp(10));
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
                if (total > 0 && first + visible >= total && st.more != null && !loadingMore
                        && !st.items.isEmpty() && st.items.get(st.items.size() - 1).kind == Item.MORE) {
                    loadMore();
                }
            }
        });
        content.addView(listView, new LinearLayout.LayoutParams(-1, 0, 1));

        hdrCtl = heading("Керування");
        content.addView(hdrCtl);
        nowText = new TextView(this);
        nowText.setTextColor(Color.rgb(220, 220, 220));
        nowText.setTextSize(14);
        nowText.setPadding(dp(8), 0, dp(8), 0);
        nowText.setSingleLine(true);
        content.addView(nowText);

        ctlRow1 = new LinearLayout(this);
        ctlRow1.addView(button("Назад 10 с", v -> Engine.seekBy(this, -10000)), weight());
        ctlRow1.addView(button("Попередній", v -> Engine.prev()), weight());
        bPlay = button("Грати", v -> Engine.toggle(this));
        ctlRow1.addView(bPlay, weight());
        ctlRow1.addView(button("Наступний", v -> Engine.next()), weight());
        ctlRow1.addView(button("Вперед 10 с", v -> Engine.seekBy(this, 10000)), weight());
        content.addView(ctlRow1);

        ctlRow2 = new LinearLayout(this);
        ctlRow2.addView(button("Пошук", v -> openSearch()), weight());
        bFull = button("На весь екран", v -> toggleFull());
        ctlRow2.addView(bFull, weight());
        bPip = button("Маленьке вікно", v -> enterPip());
        ctlRow2.addView(bPip, weight());
        ctlRow2.addView(button("Голосовий пошук", v -> voice()), weight());
        content.addView(ctlRow2);

        setContentView(root);
        Announce.view = listView;
    }

    private LinearLayout.LayoutParams weight() {
        return new LinearLayout.LayoutParams(0, -2, 1);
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
        always.setText("Завжди так, більше не питати");
        always.setChecked(true);
        box.addView(always);
        AlertDialog d = new AlertDialog.Builder(this)
                .setTitle("Аудіо чи відео?")
                .setMessage("Аудіо — тільки звук, грає і з вимкненим екраном. Відео — з картинкою. "
                        + "Змінити можна в налаштуваннях.")
                .setView(box)
                .setPositiveButton("Аудіо", (x, w) -> {
                    Cfg.put(this, Cfg.MODE, "audio");
                    Cfg.put(this, Cfg.MODE_ALWAYS, always.isChecked());
                    then.run();
                })
                .setNegativeButton("Відео", (x, w) -> {
                    Cfg.put(this, Cfg.MODE, "video");
                    Cfg.put(this, Cfg.MODE_ALWAYS, always.isChecked());
                    then.run();
                })
                .setCancelable(false)
                .create();
        d.show();
    }

    private void applyMode() {
        boolean video = !Cfg.audio(this);
        bFull.setVisibility(video ? View.VISIBLE : View.GONE);
        bPip.setVisibility(video ? View.VISIBLE : View.GONE);
        layoutPlayer();
        Engine.reloadForMode(this);
    }

    private void layoutPlayer() {
        boolean video = !Cfg.audio(this);
        LinearLayout.LayoutParams lp = (LinearLayout.LayoutParams) playerBox.getLayoutParams();
        if (!video || (!Engine.hasMedia() && !full)) {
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
    }

    // ---------- Вкладки і списки ----------

    private void selectTab(int t, boolean speak) {
        tab = t;
        back.clear();
        for (int k = 0; k < tabBtn.length; k++) {
            tabBtn[k].setSelected(k == t);
            tabBtn[k].setTextColor(k == t ? Color.rgb(255, 200, 80) : Color.WHITE);
            tabBtn[k].setContentDescription(TABS[k] + (k == t ? ", вибрано" : ""));
        }
        if (speak) say("Вкладка " + TABS[t]);
        switch (t) {
            case T_HOME: showHome(false); break;
            case T_DISCOVER: showDiscover(); break;
            case T_SUBS: showSubs(); break;
            case T_LIB: showLibrary(); break;
            default: showSettings(); break;
        }
    }

    private void switchTab(int delta) {
        int t = (tab + delta + TABS.length) % TABS.length;
        selectTab(t, true);
    }

    private void show(State s) {
        st = s;
        hdrList.setText(s.title.isEmpty() ? "Ролики" : "Ролики: " + s.title);
        List<Item> view = new ArrayList<>(s.items);
        adapter.clear();
        adapter.addAll(view);
        adapter.notifyDataSetChanged();
        if (s.pos > 0 && s.pos < view.size()) listView.setSelection(s.pos);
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
            m.title = "Показати ще";
            s.items.add(m);
        }
        return s;
    }

    /** Завантажити список у фоні і показати (push — з можливістю повернутися кнопкою Назад). */
    private void loadList(String title, String key, boolean pushIt, Loader l) {
        final int token = ++loadToken;
        State wait = state(title, key, java.util.Collections.singletonList(waitItem()), null);
        if (pushIt) push(wait);
        else show(wait);
        say("Завантажую " + title);
        Engine.bg.execute(() -> {
            try {
                Yt.init(this);
                Yt.Result r = l.load();
                main.post(() -> {
                    if (token != loadToken) return;
                    State s = state(title, key, r.items, r.more);
                    if (r.items.isEmpty()) s.items.add(Item.action("Нічого не знайдено", "none"));
                    show(s);
                    say(title + ". " + r.items.size() + " " + plural(r.items.size()));
                });
            } catch (Throwable e) {
                Journal.add(this, "список " + title + ": " + e);
                main.post(() -> {
                    if (token != loadToken) return;
                    State s = state(title, key, java.util.Collections.singletonList(Item.action(Yt.why(e) + " Натисніть, щоб спробувати ще.", "retry")), null);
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
        return Item.action("Завантаження…", "none");
    }

    private static String plural(int n) {
        int a = n % 100, b = n % 10;
        if (a >= 11 && a <= 14) return "елементів";
        if (b == 1) return "елемент";
        if (b >= 2 && b <= 4) return "елементи";
        return "елементів";
    }

    private boolean loadingMore = false;

    private void loadMore() {
        Yt.More more = st.more;
        if (more == null || loadingMore) return;
        loadingMore = true;
        final State s = st;
        say("Завантажую ще");
        Engine.bg.execute(() -> {
            try {
                Yt.Result r = more.load();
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
                        m.title = "Показати ще";
                        s.items.add(m);
                    }
                    int keep = listView.getFirstVisiblePosition();
                    show(s);
                    listView.setSelection(Math.max(0, Math.min(at, keep)));
                    say("Додано " + r.items.size());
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
        items.add(Item.action("Оновити рекомендації", "home_refresh"));
        items.addAll(cached);
        show(state("Головна", "home", items, null));
        if (refresh || cached.isEmpty()) refreshHome();
    }

    private void refreshHome() {
        say("Оновлюю рекомендації");
        Engine.bg.execute(() -> {
            List<Item> out = new ArrayList<>();
            try {
                Yt.init(this);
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
                if (out.isEmpty()) out.addAll(Yt.search("популярні відео українською").items);
                Library.save(this, Library.HOME, out);
            } catch (Throwable e) {
                Journal.add(this, "рекомендації: " + e);
                main.post(() -> say(Yt.why(e)));
                return;
            }
            main.post(() -> {
                if (tab == T_HOME && "home".equals(st.key) && back.isEmpty()) {
                    showHome(false);
                    say("Рекомендації оновлено, " + out.size());
                }
            });
        });
    }

    // --- Домашня сторінка: розділи ---

    private static final String[][] CATS = {
            {"Відео", "популярні відео"},
            {"Музика", "українська музика"},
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
        for (String[] c : CATS) items.add(Item.folder(c[0], "q:" + c[1]));
        show(state("Домашня сторінка", "discover", items, null));
    }

    // --- Підписки ---

    private void showSubs() {
        List<Item> items = new ArrayList<>();
        List<Item> feed = Library.list(this, Library.FEED);
        items.add(Item.folder("Нові відео з усіх підписок, " + feed.size(), "feed"));
        items.add(Item.action("Перевірити нові відео зараз", "subs_check"));
        List<Item> subs = Subs.list(this);
        if (subs.isEmpty()) {
            items.add(Item.action("Підписок ще немає. Затисніть ролик у списку і виберіть «Підписатися».", "none"));
        }
        items.addAll(subs);
        show(state("Підписки, каналів " + subs.size(), "subs", items, null));
    }

    // --- Бібліотека ---

    private void showLibrary() {
        List<Item> items = new ArrayList<>();
        items.add(Item.folder("Нещодавно прослухані, " + Library.list(this, Library.HISTORY).size(), "lib:" + Library.HISTORY));
        items.add(Item.folder("Збережені, " + Library.list(this, Library.SAVED).size(), "lib:" + Library.SAVED));
        int active;
        synchronized (DownloadService.active) {
            active = DownloadService.active.size();
        }
        items.add(Item.folder("Завантажене, " + Library.list(this, Library.DOWNLOADS).size()
                + (active > 0 ? ", ще завантажується " + active : ""), "lib:" + Library.DOWNLOADS));
        show(state("Бібліотека", "lib", items, null));
    }

    private void openLib(String name, boolean pushIt) {
        List<Item> items = new ArrayList<>();
        if (Library.DOWNLOADS.equals(name)) {
            String p = DownloadService.progress;
            synchronized (DownloadService.active) {
                for (String t : DownloadService.active) {
                    items.add(Item.action("Завантажується: " + (p.startsWith(t) ? p : t), "none"));
                }
            }
        }
        items.addAll(Library.list(this, name));
        String title = Library.HISTORY.equals(name) ? "Нещодавно прослухані"
                : Library.SAVED.equals(name) ? "Збережені" : "Завантажене";
        if (items.isEmpty()) items.add(Item.action("Тут поки порожньо", "none"));
        State s = state(title, "lib:" + name, items, null);
        if (pushIt) push(s);
        else show(s);
    }

    // ---------- Натискання ----------

    private void click(int pos) {
        if (pos < 0 || pos >= st.items.size()) return;
        Item it = st.items.get(pos);
        switch (it.kind) {
            case Item.VIDEO:
            case Item.FILE:
                Engine.play(this, st.items, pos);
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
                action(it.extra);
        }
    }

    private void openChannel(String url, String name) {
        if (url == null || url.isEmpty()) {
            say("Адреса каналу невідома");
            return;
        }
        loadList(name == null || name.isEmpty() ? "Канал" : name, "channel", true, () -> Yt.channel(url));
    }

    private void openFolder(Item it) {
        String k = it.extra;
        if (k.startsWith("q:")) {
            String q = k.substring(2);
            loadList(it.title, "search", true, () -> Yt.search(q));
        } else if (k.startsWith("pl:")) {
            String url = k.substring(3);
            loadList(it.title, "playlist", true, () -> Yt.playlist(url));
        } else if (k.startsWith("lib:")) {
            openLib(k.substring(4), true);
        } else if ("feed".equals(k)) {
            List<Item> feed = Library.list(this, Library.FEED);
            if (feed.isEmpty()) feed.add(Item.action("Нових відео поки немає", "none"));
            push(state("Нові відео з підписок", "feed", feed, null));
        }
    }

    private void action(String code) {
        switch (code) {
            case "home_refresh": refreshHome(); break;
            case "subs_check":
                say("Перевіряю підписки");
                Engine.bg.execute(() -> {
                    int n = Subs.checkAll(this, false);
                    main.post(() -> {
                        say(n == 0 ? "Нових відео немає" : "Нових відео: " + n);
                        if (tab == T_SUBS && back.isEmpty()) showSubs();
                    });
                });
                break;
            case "retry":
                if (retry != null) retry.run();
                break;
            case "none": break;
            default:
                if (code.startsWith("set:")) setting(code.substring(4));
        }
    }

    // ---------- Меню ролика (довге натискання) ----------

    private void menu(int pos) {
        if (pos < 0 || pos >= st.items.size()) return;
        Item it = st.items.get(pos);
        List<String> names = new ArrayList<>();
        List<Runnable> acts = new ArrayList<>();
        if (it.kind == Item.CHANNEL) {
            boolean sub = Subs.subscribed(this, it.url) || "subs".equals(st.key);
            names.add("Відкрити канал");
            acts.add(() -> openChannel(it.url, it.title));
            if (sub) {
                names.add("Відписатися");
                acts.add(() -> {
                    Subs.unsubscribe(this, it);
                    say("Відписано від " + it.title);
                    if ("subs".equals(st.key)) showSubs();
                });
            } else {
                names.add("Підписатися");
                acts.add(() -> subscribe(it.url, it.title));
            }
        } else if (it.kind == Item.VIDEO || it.kind == Item.FILE) {
            names.add("Грати");
            acts.add(() -> click(pos));
            boolean saved = Library.contains(this, Library.SAVED, it);
            names.add(saved ? "Прибрати зі збережених" : "Зберегти");
            acts.add(() -> {
                if (saved) {
                    Library.remove(this, Library.SAVED, it);
                    say("Прибрано зі збережених");
                } else {
                    Item copy = Item.of(it.json());
                    if (copy.kind == Item.FILE) copy.kind = Item.VIDEO;
                    Library.addFirst(this, Library.SAVED, copy, 0);
                    say("Збережено");
                }
                if (st.key.startsWith("lib:")) openLib(st.key.substring(4), false);
            });
            if (!it.url.isEmpty() && it.url.startsWith("http")) {
                names.add("Завантажити відео");
                acts.add(() -> download(it, true));
                names.add("Завантажити аудіо");
                acts.add(() -> download(it, false));
            }
            if (!it.channelUrl.isEmpty()) {
                names.add("Перейти до каналу");
                acts.add(() -> openChannel(it.channelUrl, it.channel));
                if (Subs.subscribed(this, it.channelUrl)) {
                    names.add("Відписатися від каналу");
                    acts.add(() -> {
                        for (Item s : Subs.list(this)) {
                            if (s.url.equals(it.channelUrl) || s.extra.equals(Item.channelId(it.channelUrl))) Subs.unsubscribe(this, s);
                        }
                        say("Відписано");
                    });
                } else {
                    names.add("Підписатися на канал");
                    acts.add(() -> subscribe(it.channelUrl, it.channel));
                }
            }
            names.add("Поділитися");
            acts.add(() -> share(it));
            if (st.key.startsWith("lib:")) {
                String lib = st.key.substring(4);
                names.add("Видалити зі списку");
                acts.add(() -> {
                    Library.remove(this, lib, it);
                    say("Видалено зі списку");
                    openLib(lib, false);
                });
                if (it.kind == Item.FILE) {
                    names.add("Видалити файл з телефона");
                    acts.add(() -> deleteFile(it));
                }
            }
        } else {
            click(pos);
            return;
        }
        new AlertDialog.Builder(this)
                .setTitle(it.title)
                .setItems(names.toArray(new String[0]), (d, w) -> acts.get(w).run())
                .setNegativeButton("Закрити", null)
                .show();
    }

    private void subscribe(String url, String name) {
        say("Підписуюсь");
        Engine.bg.execute(() -> {
            String r = Subs.subscribe(this, url, name);
            main.post(() -> {
                say(r);
                if (tab == T_SUBS && back.isEmpty()) showSubs();
            });
        });
    }

    private void share(Item it) {
        String url = it.url.startsWith("http") ? it.url : "";
        Intent s = new Intent(Intent.ACTION_SEND).setType("text/plain")
                .putExtra(Intent.EXTRA_TEXT, it.title + (url.isEmpty() ? "" : "\n" + url));
        startActivity(Intent.createChooser(s, "Поділитися"));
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
            say("Файл видалено");
        } catch (Exception e) {
            Journal.add(this, "видалення файлу: " + e);
            say("Не вдалося видалити файл");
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
            else say("Без дозволу на пам'ять завантажити не можна");
            pendingDownload = null;
        }
    }

    // ---------- Пошук ----------

    private void openSearch() {
        if (full) toggleFull();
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
            say("Введіть, що шукати");
            return;
        }
        final String query = q;
        InputMethodManager imm = (InputMethodManager) getSystemService(Context.INPUT_METHOD_SERVICE);
        if (imm != null) imm.hideSoftInputFromWindow(searchEdit.getWindowToken(), 0);
        Journal.add(this, "пошук: " + query);
        loadList("Пошук: " + query, "search", true, () -> Yt.search(query));
        main.postDelayed(() -> listView.requestFocus(), 300);
    }

    private void voice() {
        if (full) toggleFull();
        try {
            Intent i = new Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
                    .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                    .putExtra(RecognizerIntent.EXTRA_LANGUAGE, "uk-UA")
                    .putExtra(RecognizerIntent.EXTRA_PROMPT, "Скажіть, що шукати");
            startActivityForResult(i, REQ_VOICE);
        } catch (Exception e) {
            say("Голосовий пошук недоступний на цьому телефоні. Відкриваю звичайний пошук.");
            openSearch();
        }
    }

    @Override
    protected void onActivityResult(int req, int res, Intent data) {
        super.onActivityResult(req, res, data);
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

    private void toggleFull() {
        if (Cfg.audio(this)) {
            say("Повний екран є в режимі відео. Режим можна змінити в налаштуваннях.");
            return;
        }
        full = !full;
        int g = full ? View.GONE : View.VISIBLE;
        hdrTabs.setVisibility(g);
        tabsScroll.setVisibility(g);
        hdrList.setVisibility(g);
        listView.setVisibility(g);
        if (full) searchRow.setVisibility(View.GONE);
        bFull.setText(full ? "Згорнути" : "На весь екран");
        setRequestedOrientation(full ? ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE : ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED);
        View decor = getWindow().getDecorView();
        decor.setSystemUiVisibility(full ? (View.SYSTEM_UI_FLAG_FULLSCREEN | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                | View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY) : 0);
        layoutPlayer();
        say(full ? "На весь екран" : "Згорнуто");
        if (full) showControlsTemporarily();
        else setControlsVisible(true);
    }

    private final Runnable hideControls = () -> {
        if (full && !screenReader()) setControlsVisible(false);
    };

    private void showControlsTemporarily() {
        setControlsVisible(true);
        main.removeCallbacks(hideControls);
        if (full && !screenReader()) main.postDelayed(hideControls, 4000);
    }

    private void setControlsVisible(boolean on) {
        int v = on ? View.VISIBLE : View.GONE;
        hdrCtl.setVisibility(v);
        nowText.setVisibility(v);
        ctlRow1.setVisibility(v);
        ctlRow2.setVisibility(v);
    }

    private void enterPip() {
        if (Cfg.audio(this)) {
            say("Маленьке вікно є в режимі відео.");
            return;
        }
        if (!Engine.hasMedia()) {
            say("Спочатку виберіть ролик");
            return;
        }
        try {
            enterPictureInPictureMode(new PictureInPictureParams.Builder().setAspectRatio(new Rational(16, 9)).build());
        } catch (Exception e) {
            Journal.add(this, "маленьке вікно: " + e);
            say("Маленьке вікно недоступне на цьому телефоні");
        }
    }

    @Override
    protected void onUserLeaveHint() {
        super.onUserLeaveHint();
        if (Cfg.pipAuto(this) && !Cfg.audio(this) && Engine.playing()) enterPip();
    }

    @Override
    public void onPictureInPictureModeChanged(boolean pip, Configuration cfg) {
        super.onPictureInPictureModeChanged(pip, cfg);
        inPip = pip;
        int g = pip ? View.GONE : View.VISIBLE;
        hdrTabs.setVisibility(full ? View.GONE : g);
        tabsScroll.setVisibility(full ? View.GONE : g);
        hdrList.setVisibility(full ? View.GONE : g);
        listView.setVisibility(full ? View.GONE : g);
        setControlsVisible(!pip);
        layoutPlayer();
    }

    // ---------- Життя вікна ----------

    @Override
    protected void onStart() {
        super.onStart();
        started = true;
        Engine.ui = this;
        Announce.view = listView;
        Engine.setVideoDisabled(false);
        changed();
    }

    @Override
    protected void onStop() {
        super.onStop();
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
        if (full) {
            toggleFull();
            return;
        }
        if (!back.isEmpty()) {
            State prev = back.pop();
            ++loadToken;
            show(prev);
            say(prev.title);
            return;
        }
        if (tab != T_HOME) {
            selectTab(T_HOME, true);
            return;
        }
        moveTaskToBack(true);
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
        bPlay.setText(playing ? "Пауза" : "Грати");
        Item c = Engine.current();
        nowText.setText(c == null ? "Нічого не грає" : (playing ? "Грає: " : "Вибрано: ") + c.title);
        layoutPlayer();
    }

    // ---------- Клавіші ----------

    private String downAction;
    private boolean announced;

    @Override
    public boolean dispatchKeyEvent(KeyEvent e) {
        int code = e.getKeyCode();
        boolean typing = getCurrentFocus() == searchEdit && searchRow.getVisibility() == View.VISIBLE
                && (e.isPrintingKey() || code == KeyEvent.KEYCODE_DEL);
        String a = typing ? null : Keys.action(this, code);
        if (a == null) return super.dispatchKeyEvent(e);
        if (e.getAction() == KeyEvent.ACTION_DOWN) {
            if (e.getRepeatCount() == 0) {
                downAction = a;
                announced = false;
            } else if (!announced && e.getEventTime() - e.getDownTime() >= 700) {
                announced = true;
                say(Keys.name(a));
            }
            return true;
        }
        if (e.getAction() == KeyEvent.ACTION_UP) {
            if (a.equals(downAction) && !announced) perform(a);
            downAction = null;
            return true;
        }
        return true;
    }

    private void perform(String a) {
        switch (a) {
            case Keys.TAB_PREV: switchTab(-1); break;
            case Keys.TAB_NEXT: switchTab(1); break;
            case Keys.SEARCH: openSearch(); break;
            case Keys.PREV: Engine.prev(); break;
            case Keys.PLAY: Engine.toggle(this); break;
            case Keys.NEXT: Engine.next(); break;
            case Keys.BACK10: Engine.seekBy(this, -10000); say("Назад 10 секунд"); break;
            case Keys.FWD10: Engine.seekBy(this, 10000); say("Вперед 10 секунд"); break;
            case Keys.FULL: toggleFull(); break;
            case Keys.VOICE: voice(); break;
            case Keys.REPEAT: say(Engine.toggleRepeat(this) ? "Повтор увімкнено" : "Повтор вимкнено"); break;
            case Keys.INFO: say(Engine.info()); break;
            case Keys.PIP: enterPip(); break;
            default: break;
        }
    }

    // ---------- Налаштування ----------

    private static final String[] VQ_KEYS = {"auto", "144", "240", "360", "480", "720", "1080", "save"};
    private static final String[] VQ_NAMES = {"Авто", "144p", "240p", "360p", "480p", "720p", "1080p", "Економія трафіку"};
    private static final String[] AQ_NAMES = {"Низька", "Середня", "Висока"};
    private static final float[] SPEEDS = {0.5f, 0.75f, 1f, 1.25f, 1.5f, 1.75f, 2f};
    private static final int[] SUB_H = {1, 3, 6, 12, 24, 0};
    private static final String[] SUB_NAMES = {"Щогодини", "Кожні 3 години", "Кожні 6 годин", "Кожні 12 годин", "Раз на добу", "Не перевіряти"};
    private static final String[] END_KEYS = {"next", "repeat", "stop"};
    private static final String[] END_NAMES = {"Грати наступний", "Повторити цей", "Зупинитися"};
    private static final String[] FMT_KEYS = {"m4a", "opus", "mp3"};
    private static final String[] FMT_NAMES = {"M4A", "Opus", "MP3"};

    private static int indexOf(String[] a, String v) {
        for (int k = 0; k < a.length; k++) if (a[k].equals(v)) return k;
        return 0;
    }

    private String yesNo(boolean b) {
        return b ? "так" : "ні";
    }

    private String speedName(float s) {
        return String.format(Locale.US, "%s", s).replaceAll("\\.0$", "").replace('.', ',');
    }

    private void showSettings() {
        List<Item> l = new ArrayList<>();
        String mode = Cfg.mode(this);
        l.add(Item.action("Режим: " + ("video".equals(mode) ? "відео" : "аудіо")
                + (Cfg.modeAlways(this) ? "" : ", питати при запуску"), "set:mode"));
        l.add(Item.action("Якість відео: " + VQ_NAMES[indexOf(VQ_KEYS, Cfg.vq(this))], "set:vq"));
        l.add(Item.action("Якість звуку: " + AQ_NAMES[Math.max(0, Math.min(2, Cfg.aq(this)))], "set:aq"));
        l.add(Item.action("Швидкість: " + speedName(Cfg.speed(this)), "set:speed"));
        l.add(Item.action("Після кінця ролика: " + END_NAMES[indexOf(END_KEYS, Cfg.end(this))], "set:end"));
        l.add(Item.action("Повтор ролика: " + yesNo(Cfg.repeat(this)), "set:repeat"));
        l.add(Item.action("Продовжувати останній ролик при запуску: " + yesNo(Cfg.resume(this)), "set:resume"));
        l.add(Item.action("Маленьке вікно, коли виходите на головний екран: " + yesNo(Cfg.pipAuto(this)), "set:pip"));
        l.add(Item.action("Перевіряти нові відео з підписок: " + SUB_NAMES[indexOfInt(SUB_H, Cfg.subHours(this))], "set:subs"));
        l.add(Item.action("Формат звуку для завантаження: " + FMT_NAMES[indexOf(FMT_KEYS, Cfg.dlFmt(this))], "set:fmt"));
        l.add(Item.action("Призначити клавішу голосового пошуку: " + Keys.keyName(Keys.get(this, Keys.VOICE)), "set:key:" + Keys.VOICE));
        l.add(Item.action("Клавіші: призначення всіх дій", "set:keys"));
        l.add(Item.action("Автооновлення: " + yesNo(Updater.autoOn(this)), "set:auto"));
        l.add(Item.action("Перевірити оновлення зараз. Збірка " + BuildConfig.VERSION_CODE, "set:update"));
        l.add(Item.action("Журнал роботи: " + (Journal.isOn(this) ? "увімкнено" : "вимкнено"), "set:journal"));
        l.add(Item.action("Надіслати журнал розробнику", "set:send"));
        l.add(Item.action("Очистити журнал", "set:clear"));
        l.add(Item.action("Про програму", "set:about"));
        State s = state("Налаштування", "settings", l, null);
        if ("settings".equals(st.key)) s.pos = listView.getFirstVisiblePosition();
        show(s);
    }

    private static int indexOfInt(int[] a, int v) {
        for (int k = 0; k < a.length; k++) if (a[k] == v) return k;
        return 1;
    }

    private interface Pick {
        void pick(int which);
    }

    private void choose(String title, String[] names, int checked, Pick p) {
        new AlertDialog.Builder(this)
                .setTitle(title)
                .setSingleChoiceItems(names, checked, (d, w) -> {
                    d.dismiss();
                    p.pick(w);
                    refreshSettings();
                })
                .setNegativeButton("Скасувати", null)
                .show();
    }

    private void refreshSettings() {
        if (tab == T_SET && "settings".equals(st.key)) {
            int pos = listView.getSelectedItemPosition();
            showSettings();
            if (pos >= 0) listView.setSelection(pos);
        }
    }

    private void setting(String k) {
        switch (k) {
            case "mode":
                choose("Режим", new String[]{"Аудіо, завжди", "Відео, завжди", "Питати при кожному запуску"},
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
                choose("Якість відео", VQ_NAMES, indexOf(VQ_KEYS, Cfg.vq(this)), w -> Cfg.put(this, Cfg.VQ, VQ_KEYS[w]));
                break;
            case "aq":
                choose("Якість звуку", AQ_NAMES, Cfg.aq(this), w -> Cfg.put(this, Cfg.AQ, w));
                break;
            case "speed": {
                String[] n = new String[SPEEDS.length];
                int cur = 2;
                for (int i = 0; i < SPEEDS.length; i++) {
                    n[i] = speedName(SPEEDS[i]) + (SPEEDS[i] == 1f ? ", звичайна" : "");
                    if (Math.abs(SPEEDS[i] - Cfg.speed(this)) < 0.01) cur = i;
                }
                choose("Швидкість", n, cur, w -> {
                    Cfg.put(this, Cfg.SPEED, SPEEDS[w]);
                    Engine.applySettings(this);
                });
                break;
            }
            case "end":
                choose("Після кінця ролика", END_NAMES, indexOf(END_KEYS, Cfg.end(this)), w -> Cfg.put(this, Cfg.END, END_KEYS[w]));
                break;
            case "repeat":
                Engine.toggleRepeat(this);
                refreshSettings();
                say("Повтор " + (Cfg.repeat(this) ? "увімкнено" : "вимкнено"));
                break;
            case "resume":
                Cfg.put(this, Cfg.RESUME, !Cfg.resume(this));
                refreshSettings();
                break;
            case "pip":
                Cfg.put(this, Cfg.PIP_AUTO, !Cfg.pipAuto(this));
                refreshSettings();
                break;
            case "subs":
                choose("Перевіряти нові відео", SUB_NAMES, indexOfInt(SUB_H, Cfg.subHours(this)), w -> {
                    Cfg.put(this, Cfg.SUB_HOURS, SUB_H[w]);
                    Subs.schedule(this);
                });
                break;
            case "fmt":
                choose("Формат звуку для завантаження", FMT_NAMES, indexOf(FMT_KEYS, Cfg.dlFmt(this)), w -> Cfg.put(this, Cfg.DL_FMT, FMT_KEYS[w]));
                break;
            case "keys":
                showKeys();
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
                say("Журнал очищено");
                break;
            case "about":
                new AlertDialog.Builder(this)
                        .setTitle("Ніка Плейстрім, збірка " + BuildConfig.VERSION_CODE)
                        .setMessage("Безкоштовна програма для перегляду і прослуховування YouTube без входу і без реклами, "
                                + "зручна з Нікою і кнопковим телефоном.\n\nАвтор: Володимир з Івано-Франківщини, теж незрячий.\n\n"
                                + "Відкритий код, ліцензія GNU GPL 3. Використано бібліотеку NewPipeExtractor "
                                + BuildConfig.NPE_VERSION + " (TeamNewPipe, GPL 3) і Media3 ExoPlayer (Apache 2.0). "
                                + "Програма не пов'язана з YouTube чи Google.")
                        .setPositiveButton("Закрити", null)
                        .show();
                break;
            default:
                if (k.startsWith("key:")) assignKey(k.substring(4));
                else if ("keys_reset".equals(k)) {
                    Keys.reset(this);
                    say("Клавіші як спочатку");
                    showKeys();
                }
        }
    }

    private void showKeys() {
        List<Item> l = new ArrayList<>();
        for (String a : Keys.ACTIONS) {
            l.add(Item.action(Keys.name(a) + ": " + Keys.keyName(Keys.get(this, a)), "set:key:" + a));
        }
        l.add(Item.action("Повернути клавіші як спочатку", "set:keys_reset"));
        State s = state("Клавіші", "keys", l, null);
        if ("keys".equals(st.key)) show(s);
        else push(s);
    }

    private void assignKey(String a) {
        AlertDialog d = new AlertDialog.Builder(this)
                .setTitle(Keys.name(a))
                .setMessage("Натисніть клавішу, яку призначити. Зараз: " + Keys.keyName(Keys.get(this, a))
                        + ". Кнопка «Прибрати» знімає клавішу.")
                .setNeutralButton("Прибрати", (x, w) -> {
                    Cfg.put(this, "key_" + a, 0);
                    afterKeys();
                })
                .setNegativeButton("Скасувати", null)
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
                say(Keys.name(a) + ": клавіша " + Keys.keyName(code));
                afterKeys();
            }
            return true;
        });
        d.show();
    }

    private void afterKeys() {
        if ("keys".equals(st.key)) showKeys();
        else refreshSettings();
    }

    private void sendJournal() {
        EditText note = new EditText(this);
        note.setHint("Що сталося (можна не писати)");
        note.setContentDescription("Що сталося");
        new AlertDialog.Builder(this)
                .setTitle("Надіслати журнал розробнику")
                .setView(note)
                .setPositiveButton("Надіслати", (x, w) -> {
                    String n = note.getText().toString();
                    say("Надсилаю журнал");
                    Engine.bg.execute(() -> {
                        String r = LogSend.send(this, n);
                        main.post(() -> say(r == null ? "Журнал надіслано. Дякуємо!" : "Не вдалося надіслати: " + r));
                    });
                })
                .setNegativeButton("Скасувати", null)
                .show();
    }
}
