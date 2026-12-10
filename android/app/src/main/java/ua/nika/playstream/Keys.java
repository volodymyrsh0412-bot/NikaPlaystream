package ua.nika.playstream;

import android.content.Context;
import android.view.KeyEvent;

/** Клавіші кнопкового телефона: дія → код клавіші. Можна перепризначити в налаштуваннях. */
final class Keys {
    static final String TAB_PREV = "tab_prev", TAB_NEXT = "tab_next", SEARCH = "search", PREV = "prev",
            PLAY = "play", NEXT = "next", BACK10 = "back10", FWD10 = "fwd10", FULL = "full", VOICE = "voice",
            REPEAT = "repeat", INFO = "info", PIP = "pip";

    /** Порядок у налаштуваннях: першою — клавіша голосового пошуку. */
    static final String[] ACTIONS = {VOICE, PLAY, PREV, NEXT, BACK10, FWD10, TAB_PREV, TAB_NEXT, SEARCH, FULL, PIP, REPEAT, INFO};

    private Keys() { }

    static String name(String a) {
        switch (a) {
            case TAB_PREV: return L.t("Попередня вкладка");
            case TAB_NEXT: return L.t("Наступна вкладка");
            case SEARCH: return L.t("Пошук");
            case PREV: return L.t("Попередній ролик");
            case PLAY: return L.t("Грати або пауза");
            case NEXT: return L.t("Наступний ролик");
            case BACK10: return L.t("Назад 10 секунд");
            case FWD10: return L.t("Вперед 10 секунд");
            case FULL: return L.t("На весь екран або згорнути");
            case VOICE: return L.t("Голосовий пошук");
            case REPEAT: return L.t("Повтор увімкнути або вимкнути");
            case INFO: return L.t("Що грає: назва, скільки минуло і залишилось");
            case PIP: return L.t("Маленьке вікно");
            default: return a;
        }
    }

    static int def(String a) {
        switch (a) {
            case TAB_PREV: return KeyEvent.KEYCODE_1;
            case SEARCH: return KeyEvent.KEYCODE_2;
            case TAB_NEXT: return KeyEvent.KEYCODE_3;
            case PREV: return KeyEvent.KEYCODE_4;
            case PLAY: return KeyEvent.KEYCODE_5;
            case NEXT: return KeyEvent.KEYCODE_6;
            case BACK10: return KeyEvent.KEYCODE_7;
            case FULL: return KeyEvent.KEYCODE_8;
            case FWD10: return KeyEvent.KEYCODE_9;
            case VOICE: return KeyEvent.KEYCODE_0;
            case REPEAT: return KeyEvent.KEYCODE_STAR;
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
