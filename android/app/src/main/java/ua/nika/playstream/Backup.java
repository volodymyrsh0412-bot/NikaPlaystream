package ua.nika.playstream;

import android.content.ContentValues;
import android.content.Context;
import android.content.SharedPreferences;
import android.net.Uri;
import android.os.Build;
import android.os.Environment;
import android.provider.MediaStore;

import androidx.annotation.NonNull;
import androidx.work.ExistingPeriodicWorkPolicy;
import androidx.work.PeriodicWorkRequest;
import androidx.work.WorkManager;
import androidx.work.Worker;
import androidx.work.WorkerParameters;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.TimeUnit;

/** Резервна копія: підписки, збережені, плейлисти, історія, завантажене (список), налаштування. Без ключа і входу в акаунт. */
public class Backup extends Worker {
    private static final String WORK = "backup-weekly", ON = "backup_weekly", LAST = "backup_files";
    private static final int KEEP = 3;

    public Backup(@NonNull Context c, @NonNull WorkerParameters p) {
        super(c, p);
    }

    @NonNull
    @Override
    public Result doWork() {
        Context c = getApplicationContext();
        L.init(c);
        try {
            Journal.add(c, "щотижнева копія: " + write(c));
            return Result.success();
        } catch (Throwable e) {
            Journal.add(c, "щотижнева копія: " + e);
            return getRunAttemptCount() < 3 ? Result.retry() : Result.failure();
        }
    }

    static boolean weekly(Context c) {
        return Cfg.p(c).getBoolean(ON, false);
    }

    static void setWeekly(Context c, boolean on) {
        Cfg.put(c, ON, on);
        WorkManager wm = WorkManager.getInstance(c.getApplicationContext());
        if (on) wm.enqueueUniquePeriodicWork(WORK, ExistingPeriodicWorkPolicy.UPDATE, new PeriodicWorkRequest.Builder(Backup.class, 7, TimeUnit.DAYS).build());
        else wm.cancelUniqueWork(WORK);
    }

    /** Чого в копії бути не повинно: особисте, тимчасове і те, що стосується саме цього телефона. */
    private static boolean skip(String k) {
        return k.startsWith("tr_") || k.startsWith("trm_") || k.startsWith("alt_") || k.startsWith("acct_") || k.startsWith("last_")
                || k.startsWith("backup_") || k.equals("log_contact") || k.equals("whatsnew_seen") || k.equals("asked_battery")
                || k.equals("app_icon") || k.equals(NikaGuard.DEV) || k.equals(NikaGuard.NEED) || k.equals("journal") || k.startsWith("upd") || k.contains("key_poll")
                || k.equals(Web.P_ADDR) || k.equals(Web.P_TYPE);
    }

    static JSONObject prefs(SharedPreferences sp, boolean filter) throws Exception {
        JSONObject o = new JSONObject();
        for (Map.Entry<String, ?> e : sp.getAll().entrySet()) {
            Object v = e.getValue();
            if (v == null || (filter && skip(e.getKey()))) continue;
            JSONArray a = new JSONArray();
            if (v instanceof Boolean) a.put("b").put(v);
            else if (v instanceof Integer) a.put("i").put(v);
            else if (v instanceof Long) a.put("l").put(v);
            else if (v instanceof Float) a.put("f").put(String.valueOf(v));
            else if (v instanceof String) a.put("s").put(v);
            else if (v instanceof Set) a.put("t").put(new JSONArray((Set<?>) v));
            else continue;
            o.put(e.getKey(), a);
        }
        return o;
    }

    static void prefsIn(SharedPreferences sp, JSONObject o, boolean filter) throws Exception {
        SharedPreferences.Editor ed = sp.edit();
        for (java.util.Iterator<String> i = o.keys(); i.hasNext(); ) {
            String k = i.next();
            if (filter && skip(k)) continue;
            JSONArray a = o.getJSONArray(k);
            switch (a.getString(0)) {
                case "b": ed.putBoolean(k, a.getBoolean(1)); break;
                case "i": ed.putInt(k, a.getInt(1)); break;
                case "l": ed.putLong(k, a.getLong(1)); break;
                case "f": ed.putFloat(k, Float.parseFloat(a.getString(1))); break;
                case "s": ed.putString(k, a.getString(1)); break;
                case "t": {
                    Set<String> s = new HashSet<>();
                    JSONArray t = a.getJSONArray(1);
                    for (int k2 = 0; k2 < t.length(); k2++) s.add(t.getString(k2));
                    ed.putStringSet(k, s);
                    break;
                }
                default: break;
            }
        }
        ed.apply();
    }

    private static SharedPreferences pos(Context c) {
        return c.getApplicationContext().getSharedPreferences("playpos", Context.MODE_PRIVATE);
    }

    private static final java.util.regex.Pattern NAME = java.util.regex.Pattern.compile("(history|saved|downloads|subs|feed|feed_hidden|plreg|up_[a-z0-9]+)\\.json");

    static String json(Context c) throws Exception {
        JSONObject files = new JSONObject();
        File[] all = c.getApplicationContext().getFilesDir().listFiles();
        if (all != null) {
            for (File f : all) {
                if (!NAME.matcher(f.getName()).matches()) continue;
                try (FileInputStream in = new FileInputStream(f)) {
                    files.put(f.getName(), new JSONArray(NpDownloader.read(in)));
                } catch (Exception ignored) { }
            }
        }
        return new JSONObject().put("nika_backup", 1).put("app", BuildConfig.APPLICATION_ID).put("ver", BuildConfig.VERSION_CODE)
                .put("prefs", prefs(Cfg.p(c), true)).put("pos", prefs(pos(c), false)).put("files", files).toString();
    }

    /** Записати копію; старіші за три останні прибираються. Повертає назву файла. */
    private static String write(Context c) throws Exception {
        String name = (Plus.MUSIC ? "NikaPlayMusic" : "NikaPlaystream") + "-copy-"
                + new java.text.SimpleDateFormat("yyyy-MM-dd-HHmm", java.util.Locale.US).format(new java.util.Date()) + ".json";
        String uri = save(c, DownloadService.FOLDER + "/" + L.t("Резервні копії"), name, json(c).getBytes(StandardCharsets.UTF_8));
        List<String> l = new ArrayList<>();
        for (String s : Cfg.p(c).getString(LAST, "").split("\n")) if (!s.isEmpty()) l.add(s);
        l.add(uri);
        while (l.size() > KEEP) {
            Uri old = Uri.parse(l.remove(0));
            try {
                if ("file".equals(old.getScheme())) new File(old.getPath()).delete();
                else c.getContentResolver().delete(old, null, null);
            } catch (Exception ignored) { }
        }
        Cfg.put(c, LAST, android.text.TextUtils.join("\n", l));
        return name;
    }

    static String make(Context c) {
        try {
            String n = write(c);
            Journal.add(c, "копія: " + n);
            return L.t("Копію збережено: Download/") + DownloadService.FOLDER + "/" + L.t("Резервні копії") + "/" + n;
        } catch (Throwable e) {
            Journal.add(c, "копія: " + e);
            return L.t("Не вдалося зробити копію. ") + L.t("Перевірте дозвіл на пам'ять.");
        }
    }

    /** Записати файл у Download/sub. Повертає його адресу. */
    static String save(Context c, String sub, String name, byte[] data) throws Exception {
        if (Build.VERSION.SDK_INT >= 29) {
            ContentValues v = new ContentValues();
            v.put(MediaStore.Downloads.DISPLAY_NAME, name);
            // Невідомий тип: тоді Android не дописує до назви своє закінчення.
            v.put(MediaStore.Downloads.MIME_TYPE, "application/octet-stream");
            v.put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS + "/" + sub);
            Uri u = c.getContentResolver().insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, v);
            if (u == null) throw new java.io.IOException("insert");
            try (OutputStream o = c.getContentResolver().openOutputStream(u, "w")) {
                if (o == null) throw new java.io.IOException("open");
                o.write(data);
            }
            return u.toString();
        }
        File dir = new File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS), sub);
        if (!dir.exists() && !dir.mkdirs()) throw new java.io.IOException("mkdirs");
        File f = new File(dir, name);
        try (OutputStream o = new FileOutputStream(f)) {
            o.write(data);
        }
        return Uri.fromFile(f).toString();
    }

    static String restore(Context c, Uri u) throws Exception {
        String s;
        try (InputStream in = c.getContentResolver().openInputStream(u)) {
            s = NpDownloader.read(in);
        }
        JSONObject o = new JSONObject(s);
        if (o.optInt("nika_backup", 0) < 1) throw new IllegalArgumentException("not a backup");
        // Копія з іншої нашої програми: беремо підписки, збережені, плейлисти, але не налаштування.
        boolean same = BuildConfig.APPLICATION_ID.equals(o.optString("app"));
        JSONObject files = o.getJSONObject("files");
        int n = 0;
        for (java.util.Iterator<String> i = files.keys(); i.hasNext(); ) {
            String name = i.next();
            if (!NAME.matcher(name).matches()) continue;
            List<Item> l = Item.fromArray(files.getJSONArray(name));
            if (!same && name.matches("(history|feed|feed_hidden|downloads)\\.json")) continue;
            if (name.equals("downloads.json")) l = present(c, l);
            Library.save(c, name.substring(0, name.length() - 5), l);
            n += l.size();
        }
        if (same) {
            prefsIn(Cfg.p(c), o.getJSONObject("prefs"), true);
            if (o.has("pos")) prefsIn(pos(c), o.getJSONObject("pos"), false);
        }
        Journal.add(c, "відновлено з копії: записів " + n);
        return L.t("Відновлено. Підписок: ") + Library.list(c, Library.SUBS).size() + L.t(", збережених: ")
                + Library.list(c, Library.SAVED).size() + L.t(", плейлистів: ") + Library.playlists(c).size() + ".";
    }

    /** Із завантаженого лишаємо тільки файли, які на цьому телефоні справді є. */
    private static List<Item> present(Context c, List<Item> l) {
        List<Item> out = new ArrayList<>();
        for (Item i : l) {
            try (InputStream in = c.getContentResolver().openInputStream(Uri.parse(i.extra))) {
                if (in != null) out.add(i);
            } catch (Exception ignored) { }
        }
        return out;
    }
}
