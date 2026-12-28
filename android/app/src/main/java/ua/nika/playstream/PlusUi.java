package ua.nika.playstream;

import android.app.AlertDialog;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.text.Html;
import android.text.InputType;
import android.widget.EditText;

import org.schabi.newpipe.extractor.ListExtractor;
import org.schabi.newpipe.extractor.Page;
import org.schabi.newpipe.extractor.comments.CommentsInfo;
import org.schabi.newpipe.extractor.comments.CommentsInfoItem;
import org.schabi.newpipe.extractor.stream.StreamInfo;

import java.util.ArrayList;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Меню програвача, екрани тексту, коментарів, черги, добірки і нові налаштування. */
final class PlusUi {
    static final int REQ_RESTORE = 21;
    private final MainActivity m;

    PlusUi(MainActivity a) {
        m = a;
    }

    /** Список пунктів для діалогу. */
    private static final class Menu {
        final List<String> names = new ArrayList<>();
        final List<Runnable> acts = new ArrayList<>();

        void add(String n, Runnable r) {
            names.add(n);
            acts.add(r);
        }
    }

    private void show(String title, Menu x) {
        m.dialog(title, x.names, x.acts);
    }

    private void ui(Runnable r) {
        m.runOnUiThread(() -> {
            if (!m.isFinishing() && !m.isDestroyed()) r.run();
        });
    }

    private void ask(String title, String hint, String prefill, boolean number, MainActivity.NameCb cb) {
        EditText e = new EditText(m);
        e.setText(prefill);
        e.setSelection(e.getText().length());
        e.setSingleLine(true);
        e.setHint(hint);
        e.setContentDescription(hint);
        if (number) e.setInputType(InputType.TYPE_CLASS_DATETIME | InputType.TYPE_DATETIME_VARIATION_TIME);
        new AlertDialog.Builder(m).setTitle(title).setView(e)
                .setPositiveButton(L.t("Гаразд"), (d, w) -> cb.name(e.getText().toString().trim()))
                .setNegativeButton(L.t("Скасувати"), null).show();
    }

    private void text(String title, String msg) {
        new AlertDialog.Builder(m).setTitle(title).setMessage(msg).setPositiveButton(L.t("Закрити"), null)
                .setNeutralButton(L.t("Копіювати"), (d, w) -> copy(msg)).show();
    }

    private void copy(String t) {
        try {
            ((ClipboardManager) m.getSystemService(Context.CLIPBOARD_SERVICE)).setPrimaryClip(ClipData.newPlainText("text",
                    t.length() > 200_000 ? t.substring(0, 200_000) : t));
            m.say(L.t("Скопійовано"));
        } catch (RuntimeException e) {
            m.say(L.t("Не вдалося скопіювати: текст задовгий"));
        }
    }

    private static Item row(String title, Runnable act, Runnable hold) {
        Item i = Item.action(title, "none");
        i.act = act;
        i.hold = hold;
        return i;
    }

    private boolean isCurrent(Item it) {
        Item c = Engine.current();
        return c != null && it != null && PosMem.key(c).equals(PosMem.key(it));
    }

    /** Перейти на час у цьому ролику; якщо він не грає — увімкнути з цього місця. */
    private void jump(Item it, long ms) {
        if (it.cut) {
            m.say(L.t("З цього файла вирізано рекламу, тому час не збігається."));
            return;
        }
        if (isCurrent(it)) {
            Engine.seekToMs(ms);
            m.say(TimeBar.fmt(ms));
        } else {
            Engine.playAt(m, it, ms);
        }
    }

    // ---------- Меню програвача ----------

    void menu() {
        Item it = Engine.current();
        Menu x = new Menu();
        x.add(L.t("Таймер сну: ") + Plus.sleepText(), this::sleepMenu);
        if (it == null) {
            x.add(L.t("Гучність програми: ") + Plus.volume(m) + "%", this::volumeMenu);
            show(L.t("Меню програвача"), x);
            return;
        }
        boolean yt = Yt.isYoutube(it.url);
        if (Plus.MUSIC) x.add(L.t("Текст пісні"), () -> lyrics(it));
        x.add(L.t("Черга, далі ") + Engine.ahead(), this::queue);
        if (yt && !it.cut) {
            x.add(L.t("Розділи ролика") + (Plus.chapters.isEmpty() ? "" : ", " + Plus.chapters.size()), () -> chapters(it));
            if (Plus.highlight >= 0 && Plus.item == it) {
                x.add(L.t("До найцікавішого моменту, ") + TimeBar.fmt(Plus.highlight), () -> jump(it, Plus.highlight));
            }
            if (Plus.lastSkip != null) {
                x.add(L.t("Повернути пропущене: ") + Web.kindName(Plus.lastSkip.kind), () -> {
                    if (Plus.unskip(m)) m.say(L.t("Граю пропущене"));
                });
            }
        }
        if (Engine.live()) x.add(L.t("Наздогнати пряму трансляцію"), () -> {
            Engine.toLive();
            m.say(L.t("Наживо зараз"));
        });
        if (yt) {
            x.add(L.t("Повний текст ролика"), () -> transcript(it, null));
            x.add(L.t("Субтитри: ") + L.t(CUE_NAMES[Plus.cueMode(m)]), this::cueMenu);
            x.add(L.t("Коментарі"), () -> comments(it));
        }
        if (!Plus.MUSIC) x.add(L.t("Текст пісні"), () -> lyrics(it));
        x.add(L.t("Швидкість: ") + num(Plus.speed(m)), this::speedMenu);
        x.add(L.t("Гучність програми: ") + Plus.volume(m) + "%", this::volumeMenu);
        x.add(L.t("Перейти на час"), () -> ask(L.t("Перейти на час"), L.t("Хвилини й секунди, наприклад 12:30"), "", true, v -> {
            long at = v.matches("\\d{1,3}") ? Long.parseLong(v) * 60_000 : Feed.clockIn(v.replace('.', ':').replace(' ', ':'));
            if (at < 0) m.say(L.t("Напишіть час так: 12:30"));
            else {
                Engine.seekToMs(at);
                m.say(Engine.position());
            }
        }));
        if (yt && !it.cut) x.add(L.t("Поділитися з цього місця"), () -> shareAt(it, Engine.posMs()));
        show(L.t("Меню програвача"), x);
    }

    private static String num(float s) {
        return String.format(java.util.Locale.US, "%s", s).replaceAll("\\.0$", "").replace('.', ',');
    }

    private void shareAt(Item it, long ms) {
        String id = Item.videoId(it.url);
        Intent s = new Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT,
                it.title + "\nhttps://youtu.be/" + id + "?t=" + ms / 1000);
        m.startActivity(Intent.createChooser(s, L.t("Поділитися")));
    }

    void sleepMenu() {
        int[] min = {15, 30, 45, 60, 90, 120};
        Menu x = new Menu();
        if (Plus.sleepOn()) x.add(L.t("Вимкнути таймер"), () -> {
            Plus.sleep(m, 0);
            m.say(L.t("Таймер сну вимкнено"));
        });
        for (int k : min) {
            x.add(k + " " + L.t("хв"), () -> {
                Plus.sleep(m, k);
                m.say(L.t("Таймер сну: ") + k + " " + L.t("хв"));
            });
        }
        x.add(L.t("Після цього ролика"), () -> {
            Plus.sleep(m, -1);
            m.say(L.t("Зупинюся після цього ролика"));
        });
        show(L.t("Таймер сну: ") + Plus.sleepText(), x);
    }

    void volumeMenu() {
        String[] n = new String[10];
        for (int k = 0; k < 10; k++) n[k] = (100 - k * 10) + "%";
        m.choose(L.t("Гучність програми"), n, Math.max(0, Math.min(9, (100 - Plus.volume(m)) / 10)), w -> {
            Cfg.put(m, Plus.VOLUME, 100 - w * 10);
            Plus.applyVolume(m);
        });
    }

    private void speedMenu() {
        Item it = Engine.current();
        String key = Feed.channelKey(it);
        Menu x = new Menu();
        x.add(L.t("Для всіх роликів: ") + num(Cfg.speed(m)), () -> pickSpeed(false, sp -> {
            Cfg.put(m, Cfg.SPEED, sp);
            speedSaid();
        }));
        if (!key.isEmpty()) {
            LinkedHashMap<String, String> all = Feed.map(m, Feed.CH_SPEED);
            String v = all.get(key);
            x.add(L.t("Для каналу ") + it.channel + ": " + (v == null ? L.t("як у всіх") : num(Float.parseFloat(v.split("\\|")[0]))),
                    () -> pickSpeed(true, sp -> {
                        LinkedHashMap<String, String> a = Feed.map(m, Feed.CH_SPEED);
                        if (sp <= 0) a.remove(key);
                        else a.put(key, sp + "|" + it.channel);
                        Feed.saveMap(m, Feed.CH_SPEED, a);
                        speedSaid();
                    }));
        }
        show(L.t("Швидкість"), x);
    }

    void speedSaid() {
        Engine.applySettings(m);
        if (Engine.current() == null) return;
        m.say(Plus.musicNow(m) ? L.t("Зараз грає музика, вона завжди зі звичайною швидкістю. Змінити: Налаштування, Пропуски, швидкість і звук.")
                : L.t("Швидкість: ") + num(Plus.speed(m)));
    }

    private interface Sp {
        void pick(float s);
    }

    private void pickSpeed(boolean reset, Sp cb) {
        Menu x = new Menu();
        if (reset) x.add(L.t("Як у всіх"), () -> cb.pick(0));
        for (float s : MainActivity.SPEEDS) x.add(num(s) + (s == 1f ? L.t(", звичайна") : ""), () -> cb.pick(s));
        show(L.t("Швидкість"), x);
    }

    // ---------- Субтитри ----------

    static final String[] CUE_NAMES = {"вимкнено", "на екрані", "читати вголос вашою мовою", "на екрані й вголос"};

    private void cueMenu() {
        m.choose(L.t("Субтитри"), L.all(CUE_NAMES), Plus.cueMode(m), w -> {
            Cfg.put(m, Plus.CUE_MODE, w);
            Plus.cuesOff(m);
            if (w > 0 && Engine.current() != null && Yt.isYoutube(Engine.current().url)) {
                m.say(L.t("Отримую субтитри"));
                Plus.loadCues(m, t -> ui(() -> m.say(t)));
            }
        });
    }

    // ---------- Повний текст ----------

    /** want — потрібна доріжка (null — найкраща). */
    void transcript(Item it, String want) {
        m.leaveFull();
        m.loadList(L.t("Текст: ") + it.title, "text", want == null, () -> {
            StreamInfo s = Plus.info != null && Plus.item != null && isCurrent(it) ? Plus.info : Yt.stream(it.url);
            List<Cues.Track> tr = Cues.tracks(m, s, Item.videoId(it.url));
            Cues.Track t = null;
            for (Cues.Track x : tr) if ((x.lang + x.auto).equals(want)) t = x;
            if (t == null) t = Cues.best(tr, L.titleLang());
            Yt.Result r = new Yt.Result();
            if (t == null) {
                r.items.add(Item.action(L.t("У цього ролика немає субтитрів, тому тексту теж немає."), "none"));
                return r;
            }
            List<Cues.Cue> l = Cues.merge(Cues.load(m, t, Item.videoId(it.url)));
            fill(r, it, l, t, tr);
            return r;
        });
    }

    private void fill(Yt.Result r, Item it, List<Cues.Cue> l, Cues.Track t, List<Cues.Track> all) {
        r.items.add(row(L.t("Знайти в тексті"), this::findHere, null));
        r.items.add(row(L.t("Копіювати весь текст"), () -> {
            StringBuilder b = new StringBuilder(it.title).append("\n\n");
            for (Cues.Cue x : l) b.append(x.tr == null ? x.text : x.tr).append('\n');
            copy(b.toString());
        }, null));
        if (t != null) {
            if (!t.lang.toLowerCase(java.util.Locale.ROOT).startsWith(L.titleLang())) {
                r.items.add(row(L.t("Перекласти текст"), () -> translateText(it, l), null));
            }
            if (all.size() > 1) {
                r.items.add(row(L.t("Мова тексту: ") + t.title(), () -> {
                    Menu x = new Menu();
                    for (Cues.Track y : all) x.add(y.title(), () -> transcript(it, y.lang + y.auto));
                    show(L.t("Мова тексту"), x);
                }, null));
            }
        }
        for (Cues.Cue c : l) r.items.add(cueRow(it, c));
    }

    private Item cueRow(Item it, Cues.Cue c) {
        String text = c.tr == null ? c.text : c.tr;
        if (c.a < 0) return row(text, () -> m.say(text), () -> copy(text));
        return row(TimeBar.fmt(c.a) + ". " + text, () -> jump(it, c.a), () -> {
            Menu x = new Menu();
            x.add(L.t("Грати з цього місця"), () -> jump(it, c.a));
            x.add(L.t("Копіювати рядок"), () -> copy(text));
            if (Yt.isYoutube(it.url)) x.add(L.t("Поділитися з цього місця"), () -> shareAt(it, c.a));
            show(TimeBar.fmt(c.a), x);
        });
    }

    private void translateText(Item it, List<Cues.Cue> l) {
        m.say(L.t("Перекладаю. Довгий текст може зайняти кілька хвилин."));
        final Object at = m.stateId();
        Plus.bg.execute(() -> {
            int ok = 0;
            for (int from = 0; from < l.size(); from += 12) {
                List<Cues.Cue> part = l.subList(from, Math.min(l.size(), from + 12));
                List<String> src = new ArrayList<>();
                for (Cues.Cue c : part) src.add(c.text);
                String[] got = Translate.lines(m, src, L.titleLang());
                int was = ok;
                for (int k = 0; k < got.length; k++) {
                    if (got[k] == null) continue;
                    part.get(k).tr = got[k];
                    ok++;
                }
                if (ok == was) break;
                if (m.isDestroyed() || m.stateId() != at) return;
            }
            final int n = ok;
            ui(() -> {
                if (m.stateId() != at) return;
                if (n == 0) {
                    m.say(L.t("Перекласти не вдалося. Завантажте мову ролика: Налаштування, Мова і переклад, Перекладач на телефоні."));
                    return;
                }
                List<Item> items = new ArrayList<>();
                items.add(row(L.t("Знайти в тексті"), this::findHere, null));
                items.add(row(L.t("Копіювати весь текст"), () -> {
                    StringBuilder b = new StringBuilder(it.title).append("\n\n");
                    for (Cues.Cue x : l) b.append(x.tr == null ? x.text : x.tr).append('\n');
                    copy(b.toString());
                }, null));
                for (Cues.Cue c : l) items.add(cueRow(it, c));
                m.replaceItems(items);
                m.say(n >= l.size() ? L.t("Перекладено") : L.t("Перекладено частину: ") + n + " " + L.t("з") + " " + l.size());
            });
        });
    }

    // ---------- Текст пісні ----------

    void lyrics(Item it) {
        m.leaveFull();
        m.loadList(L.t("Текст пісні: ") + it.title, "text", true, () -> {
            Cues.Song s = Cues.song(it);
            Yt.Result r = new Yt.Result();
            if (s == null) {
                r.items.add(Item.action(L.t("Текст цієї пісні не знайдено."), "none"));
                return r;
            }
            r.items.add(Item.action(L.t("Знайдено: ") + s.artist + " — " + s.name, "none"));
            fill(r, it, s.lines, null, null);
            return r;
        });
    }

    // ---------- Пошук у відкритому списку ----------

    void findHere() {
        final List<Item> src = m.items();
        ask(L.t("Що знайти"), L.t("Слова для пошуку"), "", false, q -> {
            if (q.isEmpty()) return;
            List<Item> out = new ArrayList<>();
            for (Item i : src) {
                boolean data = i.kind == Item.VIDEO || i.kind == Item.FILE || i.kind == Item.CHANNEL
                        || (i.kind == Item.ACTION && i.hold != null);
                if (data && Feed.matches(i, q)) out.add(i);
            }
            if (out.isEmpty()) {
                m.say(L.t("Не знайдено"));
                return;
            }
            m.pushItems(L.t("Знайдено: ") + q, m.stateKey().startsWith("lib:") ? m.stateKey() : "find", out);
            m.say(L.t("Знайдено: ") + out.size());
        });
    }

    /** Рядок «Знайти в цьому списку» для довгих списків. */
    void findRow(List<Item> items, int size) {
        if (size >= 8) items.add(row(L.t("Знайти в цьому списку"), this::findHere, null));
    }

    // ---------- Коментарі ----------

    void comments(Item it) {
        m.leaveFull();
        m.loadList(L.t("Коментарі: ") + it.title, "text", true, () -> {
            CommentsInfo ci = CommentsInfo.getInfo(Yt.yt(), it.url);
            Yt.Result r = new Yt.Result();
            if (ci == null || ci.isCommentsDisabled()) {
                r.items.add(Item.action(L.t("Коментарі до цього ролика вимкнено."), "none"));
                return r;
            }
            r.items.add(row(L.t("Знайти коментарі, де вказано час"), () -> timed(it), null));
            for (CommentsInfoItem x : ci.getRelatedItems()) r.items.add(comment(it, x));
            if (r.items.size() == 1) {
                r.items.clear();
                r.items.add(Item.action(L.t("Коментарів ще немає."), "none"));
                return r;
            }
            r.more = moreComments(it, ci.getNextPage());
            return r;
        });
    }

    private Yt.More moreComments(Item it, Page p) {
        if (p == null || !Page.isValid(p)) return null;
        return () -> {
            ListExtractor.InfoItemsPage<CommentsInfoItem> n = CommentsInfo.getMoreItems(Yt.yt(), it.url, p);
            Yt.Result r = new Yt.Result();
            for (CommentsInfoItem x : n.getItems()) r.items.add(comment(it, x));
            r.more = r.items.isEmpty() ? null : moreComments(it, n.getNextPage());
            return r;
        };
    }

    private static String body(CommentsInfoItem x) {
        String s = x.getCommentText() == null || x.getCommentText().content() == null ? "" : x.getCommentText().content();
        return Html.fromHtml(s.replace("\n", "<br>"), Html.FROM_HTML_MODE_LEGACY).toString().trim();
    }

    private Item comment(Item it, CommentsInfoItem x) {
        final String t = body(x);
        StringBuilder b = new StringBuilder();
        if (x.isPinned()) b.append(L.t("Закріплено. "));
        b.append(x.getUploaderName() == null ? "" : x.getUploaderName());
        if (x.isChannelOwner()) b.append(L.t(", автор ролика"));
        b.append(": ").append(t);
        String d = x.getTextualUploadDate();
        if (d != null && !d.isEmpty()) b.append(". ").append(L.translateAgo(d));
        if (x.getLikeCount() > 0) b.append(L.t(". Лайків: ")).append(x.getLikeCount());
        if (x.getReplyCount() > 0) b.append(L.t(". Відповідей: ")).append(x.getReplyCount());
        final long at = Feed.clockIn(t);
        final Runnable hold = () -> {
            Menu n = new Menu();
            if (at >= 0) n.add(L.t("Перейти на ") + TimeBar.fmt(at), () -> jump(it, at));
            if (x.getReplies() != null) n.add(L.t("Відповіді") + (x.getReplyCount() > 0 ? ", " + x.getReplyCount() : ""), () ->
                    m.loadList(L.t("Відповіді"), "text", true, () -> {
                        Yt.Result r = moreComments(it, x.getReplies()).load();
                        r.items.add(0, Item.action(t, "none"));
                        return r;
                    }));
            n.add(L.t("Читати весь коментар"), () -> text(x.getUploaderName(), t));
            n.add(L.t("Перекласти"), () -> {
                m.say(L.t("Перекладаю"));
                Plus.bg.execute(() -> {
                    String[] g = Translate.lines(m, java.util.Collections.singletonList(t.replace('\n', ' ')), L.titleLang());
                    ui(() -> text(L.t("Переклад"), g[0] == null ? L.t("Перекласти не вдалося") : g[0]));
                });
            });
            n.add(L.t("Копіювати"), () -> copy(t));
            show(x.getUploaderName(), n);
        };
        return row(b.toString(), at >= 0 ? () -> jump(it, at) : hold, hold);
    }

    /** Переглядаємо до десяти сторінок і лишаємо коментарі, де є час. */
    private void timed(Item it) {
        m.loadList(L.t("Коментарі з часом"), "text", true, () -> {
            Yt.Result r = new Yt.Result();
            CommentsInfo ci = CommentsInfo.getInfo(Yt.yt(), it.url);
            List<CommentsInfoItem> page = ci.getRelatedItems();
            Page next = ci.getNextPage();
            for (int k = 0; k < 10; k++) {
                for (CommentsInfoItem x : page) if (Feed.clockIn(body(x)) >= 0) r.items.add(comment(it, x));
                if (next == null || !Page.isValid(next) || r.items.size() >= 40) break;
                ListExtractor.InfoItemsPage<CommentsInfoItem> n = CommentsInfo.getMoreItems(Yt.yt(), it.url, next);
                page = n.getItems();
                next = n.getNextPage();
            }
            return r;
        });
    }

    // ---------- Розділи ----------

    void chapters(Item it) {
        m.leaveFull();
        if (Plus.item == it && !Plus.chapters.isEmpty()) {
            List<Item> l = new ArrayList<>();
            int now = Plus.chapterAt(Engine.posMs());
            for (int k = 0; k < Plus.chapters.size(); k++) l.add(chapterRow(it, Plus.chapters.get(k), k == now));
            m.pushItems(L.t("Розділи ролика"), "text", l);
            m.say(L.t("Розділи ролика") + ". " + L.count(l.size()));
            return;
        }
        m.loadList(L.t("Розділи ролика"), "text", true, () -> {
            StreamInfo s = Yt.stream(it.url);
            Yt.Result r = new Yt.Result();
            List<Cues.Cue> l = Plus.chaptersOf(s, Math.max(0, s.getDuration()) * 1000);
            for (Cues.Cue c : l) r.items.add(chapterRow(it, c, false));
            if (l.isEmpty()) r.items.add(Item.action(L.t("У цього ролика немає розділів"), "none"));
            return r;
        });
    }

    private Item chapterRow(Item it, Cues.Cue c, boolean now) {
        return row((now ? L.t("Зараз: ") : "") + c.text + ", " + TimeBar.fmt(c.a), () -> jump(it, c.a),
                () -> shareAt(it, c.a));
    }

    // ---------- Черга ----------

    void queue() {
        m.leaveFull();
        m.pushItems(L.t("Черга"), "queue", queueRows());
        m.say(L.t("Черга, далі ") + Engine.ahead());
    }

    private List<Item> queueRows() {
        List<Item> l = new ArrayList<>();
        List<Item> q = Engine.queue();
        int at = Engine.index();
        if (at + 1 < q.size()) l.add(row(L.t("Очистити чергу"), () -> {
            Engine.clearAhead();
            refreshQueue();
            m.say(L.t("Чергу очищено"));
        }, null));
        for (int k = Math.max(0, at); k < q.size(); k++) {
            final Item it = q.get(k);
            final int pos = k;
            l.add(row((k == at ? L.t("Зараз: ") : "") + it.line(), () -> Engine.playIndex(pos), () -> {
                Menu x = new Menu();
                x.add(L.t("Грати"), () -> Engine.playIndex(pos));
                if (pos > Engine.index()) {
                    x.add(L.t("Грати наступним"), () -> {
                        Engine.moveNext(it);
                        refreshQueue();
                    });
                    x.add(L.t("Прибрати з черги"), () -> {
                        Engine.drop(it);
                        refreshQueue();
                        m.say(L.t("Прибрано з черги"));
                    });
                }
                show(it.title, x);
            }));
        }
        if (l.isEmpty()) l.add(Item.action(L.t("Черга порожня"), "none"));
        return l;
    }

    private void refreshQueue() {
        if ("queue".equals(m.stateKey())) m.replaceItems(queueRows());
    }

    // ---------- Меню ролика в списку ----------

    void itemMenu(Item it, List<String> names, List<Runnable> acts) {
        if (it.kind != Item.VIDEO && it.kind != Item.FILE) return;
        names.add(1, L.t("Грати наступним"));
        acts.add(1, () -> m.say(Engine.enqueue(m, it, true) ? L.t("Гратиму наступним") : L.t("Граю")));
        names.add(2, L.t("Додати в чергу"));
        acts.add(2, () -> m.say(Engine.enqueue(m, it, false) ? L.t("Додано в чергу") : L.t("Граю")));
        if (Yt.isYoutube(it.url) || Plus.MUSIC) {
            names.add(3, L.t("Текст, коментарі, розділи"));
            acts.add(3, () -> {
                Menu x = new Menu();
                if (Plus.MUSIC) x.add(L.t("Текст пісні"), () -> lyrics(it));
                if (Yt.isYoutube(it.url)) {
                    x.add(L.t("Повний текст ролика"), () -> transcript(it, null));
                    x.add(L.t("Коментарі"), () -> comments(it));
                    if (!it.cut) x.add(L.t("Розділи ролика"), () -> chapters(it));
                }
                if (!Plus.MUSIC) x.add(L.t("Текст пісні"), () -> lyrics(it));
                show(it.title, x);
            });
        }
        if (!Feed.channelKey(it).isEmpty() && !m.stateKey().startsWith("lib:") && !"channel".equals(m.stateKey())) {
            names.add(L.t("Не показувати канал") + " " + it.channel);
            acts.add(() -> hideChannel(it));
        }
    }

    private void hideChannel(Item it) {
        String name = it.kind == Item.CHANNEL ? it.title : it.channel;
        m.confirm(L.t("Не показувати більше ролики каналу ") + name + L.t("? Повернути можна в налаштуваннях, розділ «Стрічка: що ховати»."), () -> {
            LinkedHashMap<String, String> all = Feed.map(m, Feed.H_CH);
            all.put(Feed.channelKey(it), name);
            Feed.saveMap(m, Feed.H_CH, all);
            List<Item> l = new ArrayList<>(m.items());
            for (java.util.Iterator<Item> i = l.iterator(); i.hasNext(); ) {
                Item x = i.next();
                if ((x.kind == Item.VIDEO || x.kind == Item.CHANNEL) && Feed.channelKey(x).equals(Feed.channelKey(it))) i.remove();
            }
            m.replaceItems(l);
            m.say(L.t("Канал сховано: ") + name);
        });
    }

    /** Меню каналу: групи, автозавантаження, приховати. */
    void channelMenu(Item ch, boolean sub, List<String> names, List<Runnable> acts) {
        String key = Feed.channelKey(ch);
        if (key.isEmpty()) return;
        if (sub) {
            names.add(L.t("Групи цього каналу"));
            acts.add(() -> channelGroups(ch));
            boolean on = Feed.map(m, Feed.AUTODL).containsKey(key);
            names.add(on ? L.t("Нові відео завантажуються самі. Вимкнути") : L.t("Завантажувати нові відео самій програмі"));
            acts.add(() -> {
                LinkedHashMap<String, String> a = Feed.map(m, Feed.AUTODL);
                if (on) a.remove(key);
                else a.put(key, ch.title);
                Feed.saveMap(m, Feed.AUTODL, a);
                m.say(on ? L.t("Автозавантаження вимкнено") : L.t("Нові відео цього каналу завантажуватимуться самі: ")
                        + (AutoDl.video(m) ? L.t("відео") : L.t("звук")) + (AutoDl.wifi(m) ? L.t(", через Wi-Fi") : ""));
                if (!on) {
                    Subs.schedule(m);
                    if (Cfg.subMinutes(m) <= 0) m.say(L.t("Перевірку нових відео вимкнено, тому нічого не завантажиться. Увімкніть її: Налаштування, Акаунт YouTube."));
                }
            });
        }
        names.add(L.t("Не показувати канал") + " " + ch.title);
        acts.add(() -> hideChannel(ch));
    }

    // ---------- Групи підписок ----------

    void groupRows(List<Item> items) {
        for (Feed.Group g : Feed.groups(m)) {
            items.add(row(L.t("Група: ") + g.name + ", " + L.t("каналів") + " " + g.channels.size(), () -> openGroup(g), () -> {
                Menu x = new Menu();
                x.add(L.t("Відкрити"), () -> openGroup(g));
                x.add(L.t("Канали групи"), () -> groupChannels(g));
                x.add(L.t("Перейменувати"), () -> ask(L.t("Нова назва групи"), L.t("Назва групи"), g.name, false, n -> {
                    if (n.isEmpty()) return;
                    editGroup(g, y -> y.name = n);
                }));
                x.add(L.t("Видалити групу"), () -> m.confirm(L.t("Видалити групу? Підписки залишаться."), () -> {
                    List<Feed.Group> l = Feed.groups(m);
                    for (java.util.Iterator<Feed.Group> i = l.iterator(); i.hasNext(); ) if (i.next().id.equals(g.id)) i.remove();
                    Feed.saveGroups(m, l);
                    m.refreshSubsViews();
                }));
                show(g.name, x);
            }));
        }
        if (Subs.list(m).size() > 1) items.add(row(L.t("Створити групу підписок"), () ->
                ask(L.t("Нова група"), L.t("Назва групи"), "", false, n -> {
                    if (n.isEmpty()) return;
                    List<Feed.Group> l = Feed.groups(m);
                    Feed.Group g = Feed.newGroup(n);
                    l.add(g);
                    Feed.saveGroups(m, l);
                    groupChannels(g);
                }), null));
    }

    private interface Edit {
        void edit(Feed.Group g);
    }

    private void editGroup(Feed.Group g, Edit e) {
        List<Feed.Group> l = Feed.groups(m);
        for (Feed.Group x : l) if (x.id.equals(g.id)) e.edit(x);
        Feed.saveGroups(m, l);
        m.refreshSubsViews();
    }

    private void groupChannels(Feed.Group g) {
        List<Item> subs = Subs.list(m);
        String[] n = new String[subs.size()];
        boolean[] on = new boolean[subs.size()];
        for (int k = 0; k < n.length; k++) {
            n[k] = subs.get(k).title;
            on[k] = g.channels.contains(subs.get(k).extra);
        }
        new AlertDialog.Builder(m).setTitle(L.t("Канали групи") + " " + g.name)
                .setMultiChoiceItems(n, on, (d, w, v) -> on[w] = v)
                .setPositiveButton(L.t("Зберегти"), (d, w) -> editGroup(g, x -> {
                    x.channels.clear();
                    for (int k = 0; k < on.length; k++) if (on[k]) x.channels.add(subs.get(k).extra);
                    m.say(L.t("Збережено, каналів у групі ") + x.channels.size());
                }))
                .setNegativeButton(L.t("Скасувати"), null).show();
    }

    private void channelGroups(Item ch) {
        List<Feed.Group> l = Feed.groups(m);
        if (l.isEmpty()) {
            ask(L.t("Груп ще немає. Нова група"), L.t("Назва групи"), "", false, n -> {
                if (n.isEmpty()) return;
                Feed.Group g = Feed.newGroup(n);
                g.channels.add(ch.extra);
                l.add(g);
                Feed.saveGroups(m, l);
                m.refreshSubsViews();
                m.say(L.t("Групу створено: ") + n);
            });
            return;
        }
        String[] n = new String[l.size()];
        boolean[] on = new boolean[n.length];
        for (int k = 0; k < n.length; k++) {
            n[k] = l.get(k).name;
            on[k] = l.get(k).channels.contains(ch.extra);
        }
        new AlertDialog.Builder(m).setTitle(L.t("Групи каналу ") + ch.title)
                .setMultiChoiceItems(n, on, (d, w, v) -> on[w] = v)
                .setPositiveButton(L.t("Зберегти"), (d, w) -> {
                    for (int k = 0; k < on.length; k++) {
                        if (on[k]) l.get(k).channels.add(ch.extra);
                        else l.get(k).channels.remove(ch.extra);
                    }
                    Feed.saveGroups(m, l);
                    m.refreshSubsViews();
                    m.say(L.t("Збережено"));
                })
                .setNegativeButton(L.t("Скасувати"), null).show();
    }

    private void openGroup(Feed.Group g) {
        List<Item> l = new ArrayList<>();
        int videos = 0;
        for (Item v : Feed.clean(m, "feed", Library.list(m, Library.FEED))) {
            if (g.channels.contains(Item.channelId(v.channelUrl))) {
                l.add(v);
                videos++;
            }
        }
        if (videos == 0) l.add(Item.action(L.t("Нових відео поки немає"), "none"));
        for (Item s : Subs.list(m)) if (g.channels.contains(s.extra)) l.add(s);
        m.pushItems(g.name, "group", l);
        m.say(g.name + ". " + L.count(videos));
    }

    // ---------- Добірка під час ----------

    void budgetMenu() {
        int[] min = {10, 15, 20, 30, 45, 60, 90, 120};
        Menu x = new Menu();
        for (int k : min) x.add(k + " " + L.t("хв"), () -> budget(k));
        show(L.t("Скільки у вас часу"), x);
    }

    private void budget(int min) {
        m.loadList(L.t("Добірка на ") + min + " " + L.t("хв"), "budget", true, () -> {
            List<Item> pool = new ArrayList<>(Feed.clean(m, "home", Library.list(m, Library.HOME)));
            pool.addAll(Feed.clean(m, "home", Library.list(m, Library.SAVED)));
            java.util.Random rnd = new java.util.Random();
            List<Item> got = Feed.fit(pool, min * 60L, rnd);
            long sum = sum(got);
            // На Головній замало — додаємо схоже на нещодавнє.
            List<Item> hist = Library.list(m, Library.HISTORY);
            for (int k = 0; k < Math.min(4, hist.size()) && sum < min * 60L * 0.9; k++) {
                try {
                    pool.addAll(Feed.clean(m, "home", Yt.related(Yt.stream(hist.get(k).url))));
                } catch (Exception ignored) { }
                got = Feed.fit(pool, min * 60L, rnd);
                sum = sum(got);
            }
            Yt.Result r = new Yt.Result();
            if (got.isEmpty()) {
                r.items.add(Item.action(L.t("Не вистачає роликів. Спершу оновіть рекомендації на Головній."), "none"));
                return r;
            }
            final List<Item> all = got;
            r.items.add(row(L.t("Грати всю добірку, ") + Item.spoken(sum), () -> m.playBudget(all), null));
            r.items.add(row(L.t("Скласти іншу"), () -> {
                m.onBackPressed();
                budget(min);
            }, null));
            r.items.addAll(got);
            return r;
        });
    }

    private static long sum(List<Item> l) {
        long s = 0;
        for (Item i : l) s += i.dur;
        return s;
    }

    // ---------- Бібліотека ----------

    void libraryRows(List<Item> items) {
        items.add(row(L.t("Інкогніто: ") + (Plus.incog ? L.t("увімкнено") : L.t("вимкнено")), () -> {
            Plus.incog = !Plus.incog;
            m.showLibrary();
            m.say(Plus.incog ? L.t("Інкогніто увімкнено: до закриття програми історія, місце зупинки й журнал не записуються.")
                    : L.t("Інкогніто вимкнено"));
        }, null));
        boolean p = Cfg.p(m).getBoolean(Plus.HIST_PAUSE, false);
        items.add(row(L.t("Історія: ") + (p ? L.t("на паузі") : L.t("записується")), () -> {
            Cfg.put(m, Plus.HIST_PAUSE, !p);
            m.showLibrary();
            m.say(p ? L.t("Історія знову записується") : L.t("Історію поставлено на паузу"));
        }, null));
    }

    // ---------- Налаштування ----------

    private String yn(boolean b) {
        return b ? L.t("так") : L.t("ні");
    }

    private boolean pref(String k, boolean d) {
        return Cfg.p(m).getBoolean(k, d);
    }

    private static final int[] FADES = {0, 2, 3, 5, 8};

    void skipGroup(List<Item> l) {
        l.add(m.opt(L.t("Пропускати рекламу блогерів"), yn(pref(Plus.SB, true)), "set:p_sb"));
        l.add(m.opt(L.t("Що саме пропускати"), String.valueOf(Plus.kinds(m).size()), "set:p_sbc"));
        l.add(m.opt(L.t("Казати, що пропущено"), yn(pref(Plus.SB_SAY, true)), "set:p_sbsay"));
        l.add(m.opt(L.t("Пропускати тишу"), yn(pref(Plus.SILENCE, false)), "set:p_sil"));
        int f = Cfg.p(m).getInt(Plus.FADE, 0);
        l.add(m.opt(L.t("Плавний перехід між роликами"), f == 0 ? L.t("вимкнено") : f + " " + L.t("с"), "set:p_fade"));
        l.add(m.opt(L.t("Гучність програми"), Plus.volume(m) + "%", "set:p_vol"));
        l.add(m.opt(L.t("Швидкість для окремих каналів"), String.valueOf(Feed.map(m, Feed.CH_SPEED).size()), "set:p_chsp"));
        l.add(m.opt(L.t("Музика завжди зі звичайною швидкістю"), yn(pref(Plus.MUSIC_1X, !Plus.MUSIC)), "set:p_mus"));
        l.add(m.opt(L.t("Субтитри"), L.t(CUE_NAMES[Plus.cueMode(m)]), "set:p_cue"));
    }

    void feedGroup(List<Item> l) {
        l.add(m.opt(L.t("Приховані канали"), String.valueOf(Feed.map(m, Feed.H_CH).size()), "set:p_hch"));
        l.add(m.opt(L.t("Приховані слова"), String.valueOf(Feed.words(m).size()), "set:p_hw"));
        l.add(m.opt(L.t("Ховати Shorts"), yn(pref(Feed.H_SHORTS, false)), "set:p_hsh"));
        l.add(m.opt(L.t("Ховати прямі трансляції"), yn(pref(Feed.H_LIVE, false)), "set:p_hlv"));
        l.add(m.opt(L.t("Ховати переглянуте"), yn(pref(Feed.H_SEEN, false)), "set:p_hsn"));
        l.add(m.opt(L.t("Справжні назви замість клікбейту"), yn(pref(Feed.DEARROW, false)), "set:p_da"));
    }

    void downloadGroup(List<Item> l) {
        l.add(m.opt(L.t("Вирізати рекламу блогерів із завантаженого"), yn(pref(DownloadService.CUT, false)), "set:p_cut"));
        l.add(m.opt(L.t("Зберігати поруч субтитри"), yn(pref(DownloadService.SRT, false)), "set:p_srt"));
        l.add(m.opt(L.t("Автозавантаження: канали"), String.valueOf(Feed.map(m, Feed.AUTODL).size()), "set:p_adc"));
        l.add(m.opt(L.t("Автозавантаження: що зберігати"), AutoDl.video(m) ? L.t("відео") : L.t("звук"), "set:p_adl"));
        l.add(m.opt(L.t("Автозавантаження лише через Wi-Fi"), yn(AutoDl.wifi(m)), "set:p_adw"));
    }

    String quietText() {
        int a = Cfg.p(m).getInt("quiet_from", -1), b = Cfg.p(m).getInt("quiet_to", -1);
        return a < 0 || b < 0 || a == b ? L.t("вимкнено") : a + ":00 – " + b + ":00";
    }

    void backupGroup(List<Item> l) {
        l.add(Item.action(L.t("Зробити резервну копію зараз"), "set:p_bk"));
        l.add(Item.action(L.t("Відновити з копії"), "set:p_br"));
        l.add(m.opt(L.t("Робити копію щотижня"), yn(Backup.weekly(m)), "set:p_bw"));
        int t = Cfg.p(m).getInt(Web.P_TYPE, 0);
        l.add(m.opt(L.t("Проксі"), t == 0 ? L.t("вимкнено") : (t == 2 ? "SOCKS " : "HTTP ") + Cfg.p(m).getString(Web.P_ADDR, ""), "set:p_px"));
        l.add(Item.action(L.t("Перевірити, чи не заблоковано YouTube"), "set:p_nc"));
    }

    private void flip(String k, boolean d) {
        Cfg.put(m, k, !pref(k, d));
        Feed.reset();
        m.refreshSettings();
    }

    /** true — це наш пункт. */
    boolean setting(String k) {
        if (!k.startsWith("p_")) return false;
        switch (k) {
            case "p_sb": flip(Plus.SB, true); break;
            case "p_sbsay": flip(Plus.SB_SAY, true); break;
            case "p_sil":
                flip(Plus.SILENCE, false);
                Engine.applySettings(m);
                break;
            case "p_sbc": {
                boolean[] on = new boolean[Web.KINDS.length];
                List<String> cur = Plus.kinds(m);
                for (int i = 0; i < on.length; i++) on[i] = cur.contains(Web.KINDS[i]);
                new AlertDialog.Builder(m).setTitle(L.t("Що саме пропускати"))
                        .setMultiChoiceItems(L.all(Web.KIND_NAMES), on, (d, w, v) -> on[w] = v)
                        .setPositiveButton(L.t("Зберегти"), (d, w) -> {
                            StringBuilder b = new StringBuilder();
                            for (int i = 0; i < on.length; i++) if (on[i]) b.append(b.length() == 0 ? "" : ",").append(Web.KINDS[i]);
                            Cfg.put(m, Plus.SB_KINDS, b.toString());
                            m.refreshSettings();
                            m.say(L.t("Діятиме з наступного ролика"));
                        })
                        .setNegativeButton(L.t("Скасувати"), null).show();
                break;
            }
            case "p_fade": {
                String[] n = new String[FADES.length];
                int cur = 0;
                for (int i = 0; i < n.length; i++) {
                    n[i] = FADES[i] == 0 ? L.t("вимкнено") : FADES[i] + " " + L.t("с");
                    if (FADES[i] == Cfg.p(m).getInt(Plus.FADE, 0)) cur = i;
                }
                m.choose(L.t("Плавний перехід між роликами"), n, cur, w -> {
                    Cfg.put(m, Plus.FADE, FADES[w]);
                    Plus.kick();
                });
                break;
            }
            case "p_vol": volumeMenu(); break;
            case "p_mus":
                flip(Plus.MUSIC_1X, !Plus.MUSIC);
                Engine.applySettings(m);
                break;
            case "p_cue": cueMenu(); break;
            case "p_chsp": manage(Feed.CH_SPEED, L.t("Швидкість для окремих каналів"),
                    L.t("Поки жодного. Увімкніть ролик, відкрийте «Меню програвача», «Швидкість».")); break;
            case "p_hch": manage(Feed.H_CH, L.t("Приховані канали"),
                    L.t("Поки жодного. Затисніть ролик у списку і виберіть «Не показувати канал».")); break;
            case "p_adc": manage(Feed.AUTODL, L.t("Автозавантаження: канали"),
                    L.t("Поки жодного. Затисніть канал у «Підписках» і виберіть «Завантажувати нові відео самій програмі».")); break;
            case "p_hw": words(); break;
            case "p_hsh": flip(Feed.H_SHORTS, false); break;
            case "p_hlv": flip(Feed.H_LIVE, false); break;
            case "p_hsn": flip(Feed.H_SEEN, false); break;
            case "p_da":
                flip(Feed.DEARROW, false);
                if (pref(Feed.DEARROW, false)) m.say(L.t("Увімкнено. Назви візьму з відкритої бази DeArrow, де їх пишуть глядачі. Списки відкриватимуться трохи довше."));
                break;
            case "p_cut": flip(DownloadService.CUT, false); break;
            case "p_srt": flip(DownloadService.SRT, false); break;
            case "p_adl": flip("autodl_video", false); break;
            case "p_adw": flip("autodl_wifi", true); break;
            case "p_quiet": quiet(); break;
            case "p_bk":
                if (android.os.Build.VERSION.SDK_INT < 29 && m.checkSelfPermission(android.Manifest.permission.WRITE_EXTERNAL_STORAGE)
                        != android.content.pm.PackageManager.PERMISSION_GRANTED) {
                    m.requestPermissions(new String[]{android.Manifest.permission.WRITE_EXTERNAL_STORAGE}, 3);
                    m.say(L.t("Дозвольте доступ до пам'яті й натисніть ще раз"));
                    break;
                }
                m.say(L.t("Роблю копію"));
                Plus.bg.execute(() -> {
                    String r = Backup.make(m);
                    ui(() -> m.say(r));
                });
                break;
            case "p_br":
                try {
                    m.startActivityForResult(new Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("*/*"), REQ_RESTORE);
                    m.say(L.t("Виберіть файл копії, назва починається з Nika"));
                } catch (Exception e) {
                    m.say(L.t("Не вдалося відкрити вибір файла"));
                }
                break;
            case "p_bw":
                Backup.setWeekly(m, !Backup.weekly(m));
                m.refreshSettings();
                break;
            case "p_px": proxy(); break;
            case "p_nc":
                m.say(L.t("Перевіряю, зачекайте до хвилини"));
                Plus.bg.execute(() -> {
                    String r = Web.check(m);
                    ui(() -> text(L.t("Доступ до сайтів"), r));
                });
                break;
            default: return false;
        }
        return true;
    }

    private void manage(String pref, String title, String empty) {
        LinkedHashMap<String, String> all = Feed.map(m, pref);
        if (all.isEmpty()) {
            m.say(empty);
            return;
        }
        Menu x = new Menu();
        for (Map.Entry<String, String> e : all.entrySet()) {
            String v = e.getValue(), name = v;
            if (Feed.CH_SPEED.equals(pref)) {
                int bar = v.indexOf('|');
                name = v.substring(bar + 1) + ": " + v.substring(0, Math.max(0, bar));
            }
            final String nm = name;
            x.add(nm, () -> m.confirm(L.t("Прибрати зі списку: ") + nm + "?", () -> {
                LinkedHashMap<String, String> a = Feed.map(m, pref);
                a.remove(e.getKey());
                Feed.saveMap(m, pref, a);
                Engine.applySettings(m);
                m.refreshSettings();
                m.say(L.t("Прибрано"));
            }));
        }
        show(title, x);
    }

    private void words() {
        Menu x = new Menu();
        x.add(L.t("Додати слово"), () -> ask(L.t("Приховати ролики зі словом"), L.t("Слово або вислів"), "", false, v -> {
            if (v.isEmpty()) return;
            List<String> w = Feed.words(m);
            if (!w.contains(v)) w.add(v);
            saveWords(w);
            m.say(L.t("Ролики з цим словом у назві не показуватимуться: ") + v);
        }));
        for (String s : Feed.words(m)) {
            x.add(s, () -> m.confirm(L.t("Прибрати зі списку: ") + s + "?", () -> {
                List<String> w = Feed.words(m);
                w.remove(s);
                saveWords(w);
                m.say(L.t("Прибрано"));
            }));
        }
        show(L.t("Приховані слова"), x);
    }

    private void saveWords(List<String> w) {
        Cfg.put(m, Feed.H_WORDS, android.text.TextUtils.join("\n", w));
        Feed.reset();
        m.refreshSettings();
    }

    private void quiet() {
        Menu x = new Menu();
        x.add(L.t("Вимкнути тихі години"), () -> setQuiet(-1, -1));
        String[] h = new String[24];
        for (int k = 0; k < 24; k++) h[k] = k + ":00";
        x.add(L.t("Вибрати час"), () -> new AlertDialog.Builder(m).setTitle(L.t("Тихо з"))
                .setItems(h, (d, a) -> new AlertDialog.Builder(m).setTitle(L.t("Тихо до")).setItems(h, (d2, b) -> setQuiet(a, b)).show()).show());
        show(L.t("Тихі години сповіщень: ") + quietText(), x);
    }

    private void setQuiet(int a, int b) {
        Cfg.put(m, "quiet_from", a);
        Cfg.put(m, "quiet_to", b);
        m.refreshSettings();
        m.say(a < 0 ? L.t("Тихі години вимкнено") : L.t("У цей час сповіщення приходитимуть без звуку: ") + quietText());
    }

    private void proxy() {
        m.choose(L.t("Проксі"), new String[]{L.t("вимкнено"), "HTTP", "SOCKS"}, Cfg.p(m).getInt(Web.P_TYPE, 0), w -> {
            if (w == 0) {
                Cfg.put(m, Web.P_TYPE, 0);
                Web.applyProxy(m);
                return;
            }
            ask(L.t("Адреса проксі"), L.t("Адреса і порт, наприклад 10.0.0.1:8080"), Cfg.p(m).getString(Web.P_ADDR, ""), false, v -> {
                if (Web.parseAddr(v) == null) {
                    m.say(L.t("Адреса має бути такою: 10.0.0.1:8080. Проксі з паролем не підтримується."));
                    return;
                }
                Cfg.put(m, Web.P_ADDR, v);
                Cfg.put(m, Web.P_TYPE, w);
                Web.applyProxy(m);
                m.refreshSettings();
                m.say(L.t("Проксі увімкнено. На сторінку входу Google він не діє."));
            });
        });
    }

    void restore(android.net.Uri u) {
        m.confirm(L.t("Відновити з копії? Теперішні підписки, збережені, історія й налаштування заміняться тими, що в копії."), () -> {
            m.say(L.t("Відновлюю"));
            Plus.bg.execute(() -> {
                String r;
                try {
                    r = Backup.restore(m, u);
                } catch (Throwable e) {
                    Journal.add(m, "відновлення: " + e);
                    r = L.t("Це не файл копії або він пошкоджений.");
                }
                final String t = r;
                ui(() -> {
                    Feed.reset();
                    L.init(m);
                    Subs.schedule(m);
                    m.refreshSubsViews();
                    m.refreshSettings();
                    m.say(t);
                });
            });
        });
    }
}
