package ua.nika.playstream;

import android.content.Context;
import android.view.KeyEvent;

/** Клавіші кнопкового телефона: дія → код клавіші. Можна перепризначити в налаштуваннях. */
final class Keys {
    static final String TAB_PREV = "tab_prev", TAB_NEXT = "tab_next", SEARCH = "search", PREV = "prev",
            PLAY = "play", NEXT = "next", BACK10 = "back10", FWD10 = "fwd10", FULL = "full", VOICE = "voice",
            REPEAT = "repeat", INFO = "info", PIP = "pip", MUTE = "mute", DL_AUDIO = "dl_audio", DL_VIDEO = "dl_video", MODE = "mode",
            ZONE_UP = "zone_up", ZONE_DOWN = "zone_down",
            MENU = "menu", SLEEP = "sleep", CH_NEXT = "ch_next", CH_PREV = "ch_prev";

    /** Порядок у налаштуваннях: першою — клавіша голосового пошуку. */
    static final String[] ACTIONS = {VOICE, PLAY, PREV, NEXT, TAB_PREV, TAB_NEXT, ZONE_UP, ZONE_DOWN, SEARCH, DL_AUDIO,
            DL_VIDEO, MUTE, INFO, FULL, PIP, MODE, REPEAT, BACK10, FWD10, MENU, SLEEP, CH_NEXT, CH_PREV};

    /** Розділи в налаштуваннях клавіш. */
    static final String[][] GROUPS = {
            {"Відтворення", PLAY, PREV, NEXT, BACK10, FWD10, MUTE, REPEAT, INFO, MENU, SLEEP, CH_PREV, CH_NEXT},
            {"Навігація", TAB_PREV, TAB_NEXT, ZONE_UP, ZONE_DOWN, SEARCH, VOICE},
            {"Завантаження", DL_AUDIO, DL_VIDEO},
            {"Екран і режим", FULL, PIP, MODE}};

    /** Дії, для яких утримання клавіші щось робить (а не лише підказує). */
    static boolean hasHold(String a) {
        return PREV.equals(a) || NEXT.equals(a) || PLAY.equals(a) || DL_AUDIO.equals(a) || DL_VIDEO.equals(a)
                || TAB_PREV.equals(a) || TAB_NEXT.equals(a) || ZONE_UP.equals(a) || ZONE_DOWN.equals(a)
                || MUTE.equals(a) || INFO.equals(a) || FULL.equals(a);
    }

    private Keys() { }

    static String name(String a) {
        switch (a) {
            case TAB_PREV: return L.t("Ліворуч: ярлики або кнопки керування; утримання — пошук");
            case TAB_NEXT: return L.t("Праворуч: ярлики або кнопки керування; утримання — на весь екран");
            case ZONE_UP: return L.t("Зона вище; утримання — завантажити аудіо");
            case ZONE_DOWN: return L.t("Зона нижче; утримання — завантажити відео");
            case SEARCH: return L.t("Пошук");
            case PREV: return L.t("Попередній ролик; утримання — перемотка назад");
            case PLAY: return L.t("Грати або пауза; утримання — аудіо або відео");
            case MODE: return L.t("Перемкнути аудіо або відео");
            case NEXT: return L.t("Наступний ролик; утримання — перемотка вперед");
            case BACK10: return L.t("Перемотка назад");
            case FWD10: return L.t("Перемотка вперед");
            case MUTE: return L.t("Вимкнути або увімкнути звук; утримання — голосовий пошук");
            case DL_AUDIO: return L.t("Утримання — завантажити аудіо");
            case DL_VIDEO: return L.t("Утримання — завантажити відео");
            case FULL: return L.t("На весь екран або згорнути; утримання — меню програвача");
            case VOICE: return L.t("Голосовий пошук");
            case REPEAT: return L.t("Повтор увімкнути або вимкнути");
            case INFO: return L.t("Що грає; утримання — повтор");
            case PIP: return L.t("Маленьке вікно");
            case MENU: return L.t("Меню програвача");
            case SLEEP: return L.t("Таймер сну");
            case CH_NEXT: return L.t("Наступний розділ ролика");
            case CH_PREV: return L.t("Попередній розділ ролика");
            default: return a;
        }
    }

    static int def(String a) {
        switch (a) {
            case TAB_PREV: return KeyEvent.KEYCODE_1;
            case SEARCH: return KeyEvent.KEYCODE_2;
            case TAB_NEXT: return KeyEvent.KEYCODE_3;
            case FULL: return KeyEvent.KEYCODE_8;
            case VOICE: return KeyEvent.KEYCODE_0;
            case PREV: return KeyEvent.KEYCODE_4;
            case PLAY: return KeyEvent.KEYCODE_5;
            case NEXT: return KeyEvent.KEYCODE_6;
            case ZONE_UP: return KeyEvent.KEYCODE_7;
            case ZONE_DOWN: return KeyEvent.KEYCODE_9;
            case MUTE: return KeyEvent.KEYCODE_STAR;
            case INFO: return KeyEvent.KEYCODE_POUND;
            default: return 0;
        }
    }

    static int get(Context c, String a) {
        return Cfg.p(c).getInt("key_" + a, def(a));
    }

    /** Дія для клавіші або null. */
    static String action(Context c, int keyCode) {
        if (keyCode == 0) return null;
        for (String a : ACTIONS) if (get(c, a) == keyCode) return a;
        return null;
    }

    /** Призначити; та сама клавіша знімається з інших дій. */
    static void set(Context c, String a, int keyCode) {
        android.content.SharedPreferences.Editor e = Cfg.p(c).edit();
        for (String o : ACTIONS) if (!o.equals(a) && get(c, o) == keyCode) e.putInt("key_" + o, 0);
        e.putInt("key_" + a, keyCode).apply();
    }

    static void reset(Context c) {
        android.content.SharedPreferences.Editor e = Cfg.p(c).edit();
        for (String a : ACTIONS) e.remove("key_" + a);
        e.apply();
    }

    static String keyName(int code) {
        if (code == 0) return L.t("не призначено");
        if (code >= KeyEvent.KEYCODE_0 && code <= KeyEvent.KEYCODE_9) return String.valueOf(code - KeyEvent.KEYCODE_0);
        if (code == KeyEvent.KEYCODE_STAR) return L.t("зірочка");
        if (code == KeyEvent.KEYCODE_POUND) return L.t("решітка");
        String s = KeyEvent.keyCodeToString(code);
        return s.startsWith("KEYCODE_") ? s.substring(8) : s;
    }
}
