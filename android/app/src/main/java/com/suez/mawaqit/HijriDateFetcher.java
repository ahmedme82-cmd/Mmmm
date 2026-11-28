package com.suez.mawaqit;

import android.content.Context;
import android.content.SharedPreferences;

import org.json.JSONArray;
import org.json.JSONObject;
import org.json.JSONTokener;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.Calendar;
import java.util.Iterator;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * يجيب التاريخ الهجري من API دار الإفتاء ويخزنه في نفس SharedPreferences بتاعة الويدجت
 * ("prayer_widget") بمفاتيح مستقلة، عشان الـ JS لما يكتب مفتاح "data" كل دقيقة ما يمسحهاش.
 *
 * مفيش اعتماد على شكل الـ JSON: بنفرد كل النصوص اللي في الرد وندوّر على النمط
 * "يوم + اسم الشهر الهجري + سنة"، وأي رد مش مطابق بيتجاهل والويدجت بيعرض الميلادي بس.
 */
public class HijriDateFetcher {

    static final String PREFS = "prayer_widget";
    private static final String K_DAY = "hijri_day";
    private static final String K_MONTH = "hijri_month";
    private static final String K_YEAR = "hijri_year";
    /** اليوم الميلادي المحلي (أيام من 1970) اللي القيمة المخزنة تخصه */
    private static final String K_FOR = "hijri_for";
    /** وقت آخر محاولة جلب (ms) — للتهدئة لو النت فاصل */
    private static final String K_TRY = "hijri_try";

    private static final String API_URL = "http://di107.dar-alifta.org/api/HijriDate?langID=1";

    /** أقل فاصل بين محاولتين تلقائيتين (من الـ tick) */
    private static final long RETRY_GAP_MS = 30L * 60L * 1000L;
    /** أقل فاصل بين محاولتين عند فتح التطبيق (يمنع التكرار بين load و onResume) */
    private static final long OPEN_GAP_MS = 20L * 1000L;

    private static final Object LOCK = new Object();
    private static boolean running = false;

    /** {الاسم بعد التطبيع، الاسم للعرض} */
    private static final String[][] MONTHS = {
            {"محرم", "محرم"},
            {"صفر", "صفر"},
            {"ربيع الاول", "ربيع الأول"},
            {"ربيع الاخر", "ربيع الآخر"},
            {"ربيع الثاني", "ربيع الثاني"},
            {"جمادي الاولي", "جمادى الأولى"},
            {"جمادي الاخرة", "جمادى الآخرة"},
            {"جمادي الثانية", "جمادى الثانية"},
            {"رجب", "رجب"},
            {"شعبان", "شعبان"},
            {"رمضان", "رمضان"},
            {"شوال", "شوال"},
            {"ذو القعدة", "ذو القعدة"},
            {"ذي القعدة", "ذو القعدة"},
            {"ذو الحجة", "ذو الحجة"},
            {"ذي الحجة", "ذو الحجة"}
    };

    public static class Stored {
        public final int day;
        public final String month;
        public final int year;
        public final long forDay;

        Stored(int day, String month, int year, long forDay) {
            this.day = day;
            this.month = month;
            this.year = year;
            this.forDay = forDay;
        }
    }

    /** اليوم المحلي كعدد أيام من 1970 (بيتغير عند منتصف الليل بتوقيت الجهاز) */
    public static long localDay(Calendar c) {
        long ms = c.getTimeInMillis();
        return (ms + c.getTimeZone().getOffset(ms)) / 86400000L;
    }

    /** القيمة المخزنة، أو null لو مفيش لسه */
    public static Stored load(Context ctx) {
        SharedPreferences p = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        long forDay = p.getLong(K_FOR, -1L);
        String month = p.getString(K_MONTH, null);
        int day = p.getInt(K_DAY, 0);
        int year = p.getInt(K_YEAR, 0);
        if (forDay < 0 || month == null || day <= 0 || year <= 0) return null;
        return new Stored(day, month, year, forDay);
    }

    /** true لو القيمة المخزنة مش بتاعة النهارده ومر وقت كفاية على آخر محاولة */
    public static boolean needsRefresh(Context ctx) {
        SharedPreferences p = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        if (p.getLong(K_FOR, -1L) == localDay(Calendar.getInstance())) return false;
        long gap = System.currentTimeMillis() - p.getLong(K_TRY, 0L);
        return gap < 0 || gap >= RETRY_GAP_MS;
    }

    /** يشغّل الجلب في thread خلفي (للاستخدام من الـ plugin عند فتح التطبيق) */
    public static void refreshInBackground(Context context, final boolean force) {
        final Context app = context.getApplicationContext();
        new Thread(new Runnable() {
            @Override
            public void run() {
                attempt(app, force);
            }
        }, "hijri-fetch").start();
    }

    /** يجلب ويخزن في نفس الـ thread (للاستخدام من thread موجود زي goAsync بتاع الـ tick) */
    public static void refreshBlocking(Context context) {
        attempt(context.getApplicationContext(), false);
    }

    private static void attempt(Context app, boolean force) {
        SharedPreferences p = app.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        long now = System.currentTimeMillis();
        long gap = now - p.getLong(K_TRY, 0L);
        if (gap >= 0 && gap < (force ? OPEN_GAP_MS : RETRY_GAP_MS)) return;

        synchronized (LOCK) {
            if (running) return;
            running = true;
        }
        try {
            p.edit().putLong(K_TRY, now).apply();
            long forDay = localDay(Calendar.getInstance());
            String body = httpGet(API_URL);
            Object[] r = parse(body);
            if (r != null) {
                p.edit()
                        .putInt(K_DAY, (Integer) r[0])
                        .putString(K_MONTH, (String) r[1])
                        .putInt(K_YEAR, (Integer) r[2])
                        .putLong(K_FOR, forDay)
                        .apply();
                PrayerWidgetProvider.refresh(app);
            }
        } catch (Exception ignored) {
            // النت فاصل أو الرد غريب: الويدجت يكمل بالميلادي
        } finally {
            synchronized (LOCK) {
                running = false;
            }
        }
    }

    private static String httpGet(String urlStr) throws Exception {
        String target = urlStr;
        for (int hop = 0; hop < 4; hop++) {
            HttpURLConnection c = (HttpURLConnection) new URL(target).openConnection();
            c.setInstanceFollowRedirects(false);
            c.setConnectTimeout(6000);
            c.setReadTimeout(6000);
            c.setRequestProperty("Accept", "application/json, text/plain, */*");
            try {
                int code = c.getResponseCode();
                if (code >= 300 && code < 400) {
                    String loc = c.getHeaderField("Location");
                    if (loc == null) return null;
                    target = new URL(new URL(target), loc).toString();
                    continue;
                }
                if (code != 200) return null;
                return readAll(c.getInputStream());
            } finally {
                c.disconnect();
            }
        }
        return null;
    }

    private static String readAll(InputStream in) throws Exception {
        try {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buf = new byte[4096];
            int n, total = 0;
            while ((n = in.read(buf)) != -1 && total < 262144) {
                out.write(buf, 0, n);
                total += n;
            }
            return new String(out.toByteArray(), StandardCharsets.UTF_8);
        } finally {
            in.close();
        }
    }

    /**
     * يرجّع {يوم(Integer), شهر(String), سنة(Integer)} أو null لو مفيش نمط واضح.
     * شكل الرد الفعلي للـ API (اتأكدنا منه من تليفون أحمد): نص واحد مثل
     * "18 1448 جمادى الآخرة" — يعني اليوم ثم السنة ثم اسم الشهر.
     * عشان كده بنلاقي الثلاثة بدون افتراض ترتيب: اسم شهر هجري معروف،
     * ورقم من 4 خانات (1400-1600) للسنة، ورقم من خانة أو خانتين (1-30) لليوم.
     */
    static Object[] parse(String body) {
        if (body == null) return null;
        String t = normalize(flatten(body));

        String month = null;
        for (String[] m : MONTHS) {
            if (t.contains(m[0])) {
                month = m[1];
                break;
            }
        }
        if (month == null) return null;

        Matcher ym = Pattern.compile("(?<!\\d)(1[45]\\d\\d|1600)(?!\\d)").matcher(t);
        if (!ym.find()) return null;
        int y = Integer.parseInt(ym.group(1));

        Matcher dm = Pattern.compile("(?<!\\d)(\\d{1,2})(?!\\d)").matcher(t);
        Integer d = null;
        while (dm.find()) {
            int v = Integer.parseInt(dm.group(1));
            if (v >= 1 && v <= 30) { d = v; break; }
        }
        if (d == null) return null;

        return new Object[]{d, month, y};
    }

    /** لو الرد JSON نفرد كل قيمه نصية/رقمية في سطر واحد، وإلا نستخدمه كما هو */
    private static String flatten(String body) {
        String s = body.trim();
        if (s.isEmpty()) return s;
        char c = s.charAt(0);
        if (c == '{' || c == '[' || c == '"') {
            try {
                Object v = new JSONTokener(s).nextValue();
                StringBuilder sb = new StringBuilder();
                collect(v, sb);
                if (sb.length() > 0) return sb.toString();
            } catch (Exception ignored) {
                // مش JSON سليم: نكمل بالنص الخام
            }
        }
        return s;
    }

    private static void collect(Object v, StringBuilder sb) {
        if (v instanceof JSONObject) {
            JSONObject o = (JSONObject) v;
            Iterator<String> it = o.keys();
            while (it.hasNext()) collect(o.opt(it.next()), sb);
        } else if (v instanceof JSONArray) {
            JSONArray a = (JSONArray) v;
            for (int i = 0; i < a.length(); i++) collect(a.opt(i), sb);
        } else if (v != null && v != JSONObject.NULL) {
            sb.append(String.valueOf(v)).append(" | ");
        }
    }

    /** أرقام هندية → غربية، شيل التشكيل والتطويل وعلامات الاتجاه، ووحّد الألف والياء */
    private static String normalize(String s) {
        StringBuilder sb = new StringBuilder(s.length());
        for (int i = 0; i < s.length(); i++) {
            char ch = s.charAt(i);
            if (ch >= '\u0660' && ch <= '\u0669') {
                sb.append((char) ('0' + (ch - '\u0660')));
            } else if (ch >= '\u06F0' && ch <= '\u06F9') {
                sb.append((char) ('0' + (ch - '\u06F0')));
            } else if ((ch >= '\u064B' && ch <= '\u065F') || ch == '\u0670' || ch == '\u0640') {
                // تشكيل / تطويل: تجاهل
            } else if (ch == '\u200E' || ch == '\u200F' || ch == '\uFEFF'
                    || (ch >= '\u202A' && ch <= '\u202E')) {
                // علامات اتجاه: تجاهل
            } else if (ch == '\u00A0') {
                sb.append(' ');
            } else if (ch == '\u0623' || ch == '\u0625' || ch == '\u0622' || ch == '\u0671') {
                sb.append('\u0627');
            } else if (ch == '\u0649') {
                sb.append('\u064A');
            } else {
                sb.append(ch);
            }
        }
        return sb.toString().replaceAll("[ \\t\\r\\n]+", " ");
    }
}

