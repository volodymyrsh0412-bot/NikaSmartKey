package com.google.android.accessibility.talkback.preference.base;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.os.Build;
import android.provider.Settings;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;
import java.util.TimeZone;

/**
 * The period of the trial and the activation keys. The trial is 10 days from the first start; then the
 * functions are off and the reminder comes every 15 minutes until a key of the developer is entered.
 */
public final class NikaLicense {
    private NikaLicense() { }

    public static final int PRODUCT = 1;
    public static final int TRIAL_DAYS = 10;
    public static final long REMIND_MS = 15L * 60L * 1000L;
    public static final String EMAIL = "volodymyrsh0412@gmail.com";
    public static final String TELEGRAM = "volodymyrsh0412";

    public static final int TRIAL = 0;
    public static final int ACTIVE = 1;
    public static final int EXPIRED = 2;

    private static final String PREFS = "nika_license";
    private static final String CHANNEL = "nika_license";

    /** The state of the license: kind, the days left (for the trial and for a key with the end), the last day of the key. */
    public static final class State {
        public final int kind;
        public final int daysLeft;
        public final boolean forever;
        public final long untilMs;

        State(int kind, int daysLeft, boolean forever, long untilMs) {
            this.kind = kind;
            this.daysLeft = daysLeft;
            this.forever = forever;
            this.untilMs = untilMs;
        }
    }

    private static volatile State cached;
    private static volatile long cachedAt;

    private static SharedPreferences prefs(Context c) {
        return c.getApplicationContext().getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    private static String androidId(Context c) {
        String id = null;
        try {
            id = Settings.Secure.getString(c.getContentResolver(), Settings.Secure.ANDROID_ID);
        } catch (RuntimeException ignored) { }
        return id == null ? "unknown" : id;
    }

    public static String deviceCode(Context c) {
        return LicenseCore.deviceCode(PRODUCT, androidId(c));
    }

    /** The time of now: it never goes back, so the turn of the clock back does not give the days again. */
    private static synchronized long now(Context c) {
        SharedPreferences p = prefs(c);
        long real = System.currentTimeMillis();
        long last = p.getLong("last", 0L);
        long t = Math.max(real, last);
        if (t != last) p.edit().putLong("last", t).apply();
        return t;
    }

    private static File backup(Context c) {
        return new File(c.getApplicationContext().getFilesDir(), ".nl");
    }

    private static long readBackup(Context c) {
        try (FileInputStream in = new FileInputStream(backup(c))) {
            byte[] b = new byte[32];
            int n = in.read(b);
            return n > 0 ? Long.parseLong(new String(b, 0, n, "UTF-8").trim()) : 0L;
        } catch (Exception e) {
            return 0L;
        }
    }

    private static void writeBackup(Context c, long v) {
        try (FileOutputStream o = new FileOutputStream(backup(c), false)) {
            o.write(Long.toString(v).getBytes("UTF-8"));
        } catch (Exception ignored) { }
    }

    /** The first start: it is kept in two places, the earlier of them counts. */
    private static synchronized long firstRun(Context c) {
        SharedPreferences p = prefs(c);
        long a = p.getLong("first", 0L);
        long b = readBackup(c);
        long first;
        if (a > 0 && b > 0) first = Math.min(a, b);
        else if (a > 0) first = a;
        else if (b > 0) first = b;
        else first = now(c);
        if (a != first) p.edit().putLong("first", first).apply();
        if (b != first) writeBackup(c, first);
        return first;
    }

    private static int daysUp(long ms) {
        if (ms <= 0) return 0;
        return (int) ((ms + LicenseCore.DAY_MS - 1) / LicenseCore.DAY_MS);
    }

    public static State state(Context c) {
        long t = System.currentTimeMillis();
        State s = cached;
        if (s != null && t - cachedAt < 20000L && t >= cachedAt) return s;
        long now = now(c);
        String key = prefs(c).getString("key", null);
        State result = null;
        if (key != null) {
            LicenseCore.Result r = LicenseCore.check(key, PRODUCT, LicenseCore.deviceBytes(PRODUCT, androidId(c)));
            if (r.status == LicenseCore.OK) {
                if (r.lastDay == LicenseCore.FOREVER) {
                    result = new State(ACTIVE, 0, true, 0L);
                } else {
                    long end = LicenseCore.EPOCH_MS + (r.lastDay + 1L) * LicenseCore.DAY_MS;
                    if (now < end) result = new State(ACTIVE, daysUp(end - now), false, end - 1L);
                }
            }
        }
        if (result == null) {
            long end = firstRun(c) + TRIAL_DAYS * LicenseCore.DAY_MS;
            result = now < end ? new State(TRIAL, daysUp(end - now), false, end) : new State(EXPIRED, 0, false, 0L);
        }
        cached = result;
        cachedAt = t;
        return result;
    }

    /** True while the functions work: the trial or an active key. */
    public static boolean allowed(Context c) {
        return state(c).kind != EXPIRED;
    }

    /** Enters the key; the result is one of the results of {@link LicenseCore} (OK = 0) or 100 for a key that is over. */
    public static int activate(Context c, String key) {
        LicenseCore.Result r = LicenseCore.check(key, PRODUCT, LicenseCore.deviceBytes(PRODUCT, androidId(c)));
        if (r.status != LicenseCore.OK) return r.status;
        if (r.lastDay != LicenseCore.FOREVER) {
            long end = LicenseCore.EPOCH_MS + (r.lastDay + 1L) * LicenseCore.DAY_MS;
            if (now(c) >= end) return 100;
        }
        prefs(c).edit().putString("key", key.trim()).apply();
        cached = null;
        return LicenseCore.OK;
    }

    /** True once in 15 minutes while the period is over: it is time to remind. */
    public static synchronized boolean reminderDue(Context c) {
        if (allowed(c)) return false;
        long t = now(c);
        SharedPreferences p = prefs(c);
        long last = p.getLong("remind", 0L);
        if (last != 0L && t - last < REMIND_MS && t >= last) return false;
        p.edit().putLong("remind", t).apply();
        return true;
    }

    /** Starts the count of the trial (the first start of the program). */
    public static void touch(Context c) {
        state(c);
    }

    // ------------------------------------------------------------------ texts

    private static final String[][] TEXTS = {
        // key, en, uk, ru, be, pl
        {"title", "Activation", "Активація", "Активация", "Актывацыя", "Aktywacja"},
        {"trial", "Trial period: %d days left", "Пробний період: залишилось днів: %d", "Пробный период: осталось дней: %d", "Пробны перыяд: засталося дзён: %d", "Okres próbny: zostało dni: %d"},
        {"until", "Activated until %s", "Активовано до %s", "Активировано до %s", "Актывавана да %s", "Aktywowano do %s"},
        {"forever", "Activated without a time limit", "Активовано безстроково", "Активировано бессрочно", "Актывавана бестэрмінова", "Aktywowano bezterminowo"},
        {"expired", "The activation period is over. An activation key is needed.", "Період активації закінчено. Потрібен ключ активації.", "Период активации закончился. Нужен ключ активации.", "Перыяд актывацыі скончыўся. Патрэбны ключ актывацыі.", "Okres aktywacji dobiegł końca. Potrzebny jest klucz aktywacji."},
        {"contact", "Please ask the developer for a key. Mail: %s. Telegram: @%s.", "Зверніться, будь ласка, до розробника за ключем. Пошта: %s. Телеграм: @%s.", "Обратитесь, пожалуйста, к разработчику за ключом. Почта: %s. Телеграм: @%s.", "Звярніцеся, калі ласка, да распрацоўшчыка па ключ. Пошта: %s. Тэлеграм: @%s.", "Poproś programistę o klucz. Poczta: %s. Telegram: @%s."},
        {"device", "Device code: %s", "Код пристрою: %s", "Код устройства: %s", "Код прылады: %s", "Kod urządzenia: %s"},
        {"copy", "Copy the code", "Копіювати код", "Копировать код", "Капіраваць код", "Kopiuj kod"},
        {"send", "Send the code to the developer", "Надіслати код розробнику", "Отправить код разработчику", "Даслаць код распрацоўшчыку", "Wyślij kod programiście"},
        {"keyhint", "Activation key", "Ключ активації", "Ключ активации", "Ключ актывацыі", "Klucz aktywacji"},
        {"paste", "Paste from the clipboard", "Вставити з буфера", "Вставить из буфера", "Уставіць з буфера", "Wklej ze schowka"},
        {"activate", "Activate", "Активувати", "Активировать", "Актываваць", "Aktywuj"},
        {"mail", "Write to the developer by mail", "Написати розробнику на пошту", "Написать разработчику на почту", "Напісаць распрацоўшчыку на пошту", "Napisz do programisty e-mailem"},
        {"tg", "Write to the developer in Telegram", "Написати розробнику в Телеграм", "Написать разработчику в Телеграм", "Напісаць распрацоўшчыку ў Тэлеграм", "Napisz do programisty na Telegramie"},
        {"ok", "Activated. Thank you!", "Активовано. Дякуємо!", "Активировано. Спасибо!", "Актывавана. Дзякуй!", "Aktywowano. Dziękujemy!"},
        {"bad_format", "The key is not right: check that it is copied fully.", "Ключ неправильний: перевірте, чи він скопійований повністю.", "Ключ неправильный: проверьте, полностью ли он скопирован.", "Ключ няправільны: праверце, ці ён скапіяваны цалкам.", "Klucz jest nieprawidłowy: sprawdź, czy skopiowano go w całości."},
        {"bad_sig", "The key is not right: it is not made by the developer.", "Ключ не підходить: його створив не розробник.", "Ключ не подходит: его создал не разработчик.", "Ключ не падыходзіць: яго стварыў не распрацоўшчык.", "Klucz nie pasuje: nie utworzył go programista."},
        {"other_program", "This key is for another program.", "Цей ключ для іншої програми.", "Этот ключ для другой программы.", "Гэты ключ для іншай праграмы.", "Ten klucz jest do innego programu."},
        {"other_phone", "This key is for another phone.", "Цей ключ для іншого телефона.", "Этот ключ для другого телефона.", "Гэты ключ для іншага тэлефона.", "Ten klucz jest do innego telefonu."},
        {"key_over", "This key has already ended.", "Строк цього ключа вже минув.", "Срок этого ключа уже прошёл.", "Тэрмін гэтага ключа ўжо мінуў.", "Ten klucz już wygasł."},
        {"copied", "The code is copied", "Код скопійовано", "Код скопирован", "Код скапіраваны", "Kod skopiowany"},
        {"share", "The code of activation (%s): %s", "Код активації (%s): %s", "Код активации (%s): %s", "Код актывацыі (%s): %s", "Kod aktywacji (%s): %s"},
        {"lost", "Will be off: translator, text recognition, voice input, voice commands, macros, the clock and reminders, and typing on the Nika keyboard (the arrows keep working).", "Буде вимкнено: переклад, розпізнавання тексту, голосовий ввід, голосові команди, макроси, годинник і нагадування, а також набір на клавіатурі Ніка (стрілки працюватимуть).", "Будет отключено: перевод, распознавание текста, голосовой ввод, голосовые команды, макросы, часы и напоминания, а также набор на клавиатуре Ника (стрелки будут работать).", "Будзе адключана: пераклад, распазнаванне тэксту, галасавы ўвод, галасавыя каманды, макрасы, гадзіннік і напамінкі, а таксама набор на клавіятуры Ніка (стрэлкі будуць працаваць).", "Zostanie wyłączone: tłumacz, rozpoznawanie tekstu, wprowadzanie głosowe, polecenia głosowe, makra, zegar i przypomnienia oraz pisanie na klawiaturze Nika (strzałki nadal działają)."},
        {"warn", "The trial period ends in %d days. %s", "Пробний період закінчиться через днів: %d. %s", "Пробный период закончится через дней: %d. %s", "Пробны перыяд скончыцца праз дзён: %d. %s", "Okres próbny kończy się za dni: %d. %s"},
        {"blocked", "The function is off: an activation key is needed", "Функція вимкнена: потрібен ключ активації", "Функция отключена: нужен ключ активации", "Функцыя адключана: патрэбны ключ актывацыі", "Funkcja wyłączona: potrzebny klucz aktywacji"},
        {"empty", "Paste or type the key first.", "Спочатку вставте або введіть ключ.", "Сначала вставьте или введите ключ.", "Спачатку ўстаўце або ўвядзіце ключ.", "Najpierw wklej lub wpisz klucz."},
    };

    public static String t(Context c, String key) {
        String lang = Locale.getDefault().getLanguage();
        int col = 1;
        if ("uk".equals(lang)) col = 2;
        else if ("ru".equals(lang)) col = 3;
        else if ("be".equals(lang)) col = 4;
        else if ("pl".equals(lang)) col = 5;
        for (String[] row : TEXTS) {
            if (row[0].equals(key)) return row[col];
        }
        return key;
    }

    public static String dayText(long ms) {
        SimpleDateFormat f = new SimpleDateFormat("yyyy-MM-dd", Locale.US);
        f.setTimeZone(TimeZone.getTimeZone("UTC"));
        return f.format(new Date(ms));
    }

    public static String summary(Context c) {
        State s = state(c);
        if (s.kind == EXPIRED) return t(c, "expired");
        if (s.kind == TRIAL) return String.format(t(c, "trial"), s.daysLeft);
        return s.forever ? t(c, "forever") : String.format(t(c, "until"), dayText(s.untilMs));
    }

    /** The text that is spoken when the period is over. */
    public static String spokenReminder(Context c) {
        return t(c, "expired") + " " + t(c, "lost") + " " + String.format(t(c, "contact"), EMAIL, TELEGRAM);
    }

    /** True once in 6 hours in the last 3 days of the trial: it is time to say what will be off. */
    public static synchronized boolean warnDue(Context c) {
        State s = state(c);
        if (s.kind != TRIAL || s.daysLeft > 3) return false;
        long t = now(c);
        SharedPreferences p = prefs(c);
        long last = p.getLong("warn", 0L);
        if (last != 0L && t - last < 6L * 3600000L && t >= last) return false;
        p.edit().putLong("warn", t).apply();
        return true;
    }

    public static String spokenWarning(Context c) {
        return String.format(t(c, "warn"), state(c).daysLeft, t(c, "lost")) + " " + String.format(t(c, "contact"), EMAIL, TELEGRAM);
    }

    public static String errorText(Context c, int status) {
        switch (status) {
            case LicenseCore.BAD_FORMAT: return t(c, "bad_format");
            case LicenseCore.BAD_SIGNATURE: return t(c, "bad_sig");
            case LicenseCore.OTHER_PROGRAM: return t(c, "other_program");
            case LicenseCore.OTHER_PHONE: return t(c, "other_phone");
            default: return t(c, "key_over");
        }
    }

    /** The notification of the reminder: it opens the screen of the activation. */
    public static void notifyExpired(Context c, Class<?> activity) {
        try {
            NotificationManager nm = (NotificationManager) c.getSystemService(Context.NOTIFICATION_SERVICE);
            if (nm == null) return;
            if (Build.VERSION.SDK_INT >= 26) {
                nm.createNotificationChannel(new NotificationChannel(CHANNEL, t(c, "title"), NotificationManager.IMPORTANCE_DEFAULT));
            }
            Intent i = new Intent(c, activity).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            PendingIntent pi = PendingIntent.getActivity(c, 7, i, PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
            Notification.Builder b = Build.VERSION.SDK_INT >= 26 ? new Notification.Builder(c, CHANNEL) : new Notification.Builder(c);
            b.setSmallIcon(android.R.drawable.ic_dialog_info)
                    .setContentTitle(t(c, "expired"))
                    .setContentText(String.format(t(c, "contact"), EMAIL, TELEGRAM))
                    .setStyle(new Notification.BigTextStyle().bigText(spokenReminder(c)))
                    .setContentIntent(pi)
                    .setAutoCancel(true);
            nm.notify(7001, b.build());
        } catch (RuntimeException ignored) { }
    }
}
