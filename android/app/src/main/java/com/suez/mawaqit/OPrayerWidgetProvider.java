package com.suez.mawaqit;

import android.app.AlarmManager;
import android.app.PendingIntent;
import android.appwidget.AppWidgetManager;
import android.appwidget.AppWidgetProvider;
import android.os.Bundle;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.view.View;
import android.widget.RemoteViews;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.Calendar;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;

public class PrayerWidgetProvider extends AppWidgetProvider {

    public static final String ACTION_TICK = "com.suez.mawaqit.WIDGET_TICK";

    private static final String[] ORDER = {"فجر", "شروق", "ظهر", "عصر", "مغرب", "عشاء"};

    // Calendar.DAY_OF_WEEK: الأحد = 1 ... السبت = 7
    private static final String[] WEEKDAYS = {"الأحد", "الاثنين", "الثلاثاء", "الأربعاء", "الخميس", "الجمعة", "السبت"};
    private static final String[] GREG_MONTHS = {"يناير", "فبراير", "مارس", "أبريل", "مايو", "يونيو",
            "يوليو", "أغسطس", "سبتمبر", "أكتوبر", "نوفمبر", "ديسمبر"};

    /** true (تصميم A1) = أرقام هندية ٠-٩ في كل حاجة، مبنية هنا مش من لغة الجهاز. false = 0-9 */
    private static final boolean ARABIC_INDIC_DIGITS = true;

    /** أوقات الكراهة (حنفي) بالدقائق — نفس ثوابت K_* في data.js */
    private static final int K_SUNRISE = 20;  // بعد الشروق
    private static final int K_ZENITH = 10;   // قبل الظهر (الاستواء)
    private static final int K_ISFIRAR = 30;  // قبل المغرب (اصفرار الشمس)

    /** أقل ارتفاع (dp) يتحول عنده الودجت للـ layout الكبير. الكبير محتاج ~290dp، والـ compact بيكفي من ~155dp. */
    private static final int LARGE_MIN_HEIGHT_DP = 300;

    // كاش لجدول المواقيت المتحلل (الجدول ~40KB، مش لازم يتحلل كل دقيقة)
    private static String cachedRaw;
    private static JSONArray cachedRows;

    @Override
    public void onEnabled(Context context) {
        super.onEnabled(context);
        scheduleNextTick(context);
    }

    @Override
    public void onDisabled(Context context) {
        super.onDisabled(context);
        // آخر ودجت اتشال: وقّف سلسلة التيك عشان متفضلش تصحّي الجهاز على الفاضي
        cancelTick(context);
    }

    @Override
    public void onUpdate(Context context, AppWidgetManager mgr, int[] ids) {
        for (int id : ids) render(context, mgr, id);
        scheduleNextTick(context);
    }

    @Override
    public void onAppWidgetOptionsChanged(Context context, AppWidgetManager mgr, int id, Bundle newOptions) {
        super.onAppWidgetOptionsChanged(context, mgr, id, newOptions);
        // المستخدم غيّر مقاس الودجت: render بيختار الـ layout (compact / large) حسب المقاس الجديد
        render(context, mgr, id);
    }

    @Override
    public void onReceive(Context context, Intent intent) {
        super.onReceive(context, intent);
        if (ACTION_TICK.equals(intent.getAction())) {
            AppWidgetManager mgr = AppWidgetManager.getInstance(context);
            int[] ids = mgr.getAppWidgetIds(new ComponentName(context, PrayerWidgetProvider.class));
            if (ids.length == 0) {
                cancelTick(context);
                return;
            }
            // السلسلة: جدّد التيك الجاي الأول، وبعدين ارسم
            scheduleNextTick(context);
            // render كل دقيقة بيحدّث العدّاد وسطر التاريخ، فبيتغير بعد منتصف الليل على طول
            for (int id : ids) render(context, mgr, id);

            // التاريخ الهجري المخزن مش بتاع النهارده (أول يوم / أول تشغيل / النت كان فاصل): جدّده
            if (HijriDateFetcher.needsRefresh(context)) {
                final Context app = context.getApplicationContext();
                final PendingResult pending = goAsync();
                new Thread(new Runnable() {
                    @Override
                    public void run() {
                        try {
                            HijriDateFetcher.refreshBlocking(app);
                        } finally {
                            pending.finish();
                        }
                    }
                }, "hijri-tick").start();
            }
        }
    }

    public static void refresh(Context context) {
        AppWidgetManager mgr = AppWidgetManager.getInstance(context);
        int[] ids = mgr.getAppWidgetIds(new ComponentName(context, PrayerWidgetProvider.class));
        for (int id : ids) render(context, mgr, id);
        if (ids.length > 0) scheduleNextTick(context);
    }

    private static PendingIntent tickIntent(Context context) {
        Intent i = new Intent(ACTION_TICK).setClass(context, PrayerWidgetProvider.class);
        return PendingIntent.getBroadcast(context, 0, i,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
    }

    /**
     * تيك واحد عند أول حدود دقيقة جاية، نوع RTC (من غير WAKEUP): الودجت مش بيتشاف غير والشاشة شغالة،
     * فمفيش داعي نصحّي الجهاز كل دقيقة. كل تيك بيجدّد اللي بعده (شوف onReceive).
     * لو السلسلة اتقطعت لأي سبب، onUpdate (كل ٣٠ دقيقة وعند الإقلاع) بيرجّعها.
     */
    private static void scheduleNextTick(Context context) {
        AlarmManager am = (AlarmManager) context.getSystemService(Context.ALARM_SERVICE);
        if (am == null) return;
        long now = System.currentTimeMillis();
        long next = (now / 60000L + 1L) * 60000L + 500L;
        am.set(AlarmManager.RTC, next, tickIntent(context));
    }

    private static void cancelTick(Context context) {
        AlarmManager am = (AlarmManager) context.getSystemService(Context.ALARM_SERVICE);
        if (am == null) return;
        am.cancel(tickIntent(context));
        am.cancel(prayerAlarmIntent(context));
    }

    /** ألارم مخصوص عند حدود الصلاة الجاية: التمييز يتقلب في معاده بالظبط حتى لو دوز أخّر تيك الدقايق (requestCode 1 عشان متتصادمش مع تيك 0) */
    private static PendingIntent prayerAlarmIntent(Context context) {
        Intent i = new Intent(ACTION_TICK).setClass(context, PrayerWidgetProvider.class);
        return PendingIntent.getBroadcast(context, 1, i,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
    }

    private static void schedulePrayerAlarm(Context context, int nextMins, boolean tomorrow) {
        AlarmManager am = (AlarmManager) context.getSystemService(Context.ALARM_SERVICE);
        if (am == null) return;
        Calendar cal = Calendar.getInstance();
        if (tomorrow) cal.add(Calendar.DAY_OF_MONTH, 1);
        cal.set(Calendar.HOUR_OF_DAY, nextMins / 60);
        cal.set(Calendar.MINUTE, nextMins % 60);
        cal.set(Calendar.SECOND, 0);
        cal.set(Calendar.MILLISECOND, 500);

        long triggerAt = cal.getTimeInMillis();
        if (triggerAt <= System.currentTimeMillis()) return;

        PendingIntent pi = prayerAlarmIntent(context);
        // exact من غير إذن لحد API 30؛ من 31 بنتأكد من الإذن الأول وإلا بننزل لـ inexact
        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.M
                && (android.os.Build.VERSION.SDK_INT < android.os.Build.VERSION_CODES.S
                    || am.canScheduleExactAlarms())) {
            am.setExactAndAllowWhileIdle(AlarmManager.RTC, triggerAt, pi);
        } else if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.M) {
            am.setAndAllowWhileIdle(AlarmManager.RTC, triggerAt, pi);
        } else {
            am.set(AlarmManager.RTC, triggerAt, pi);
        }
    }

    /** minutes-of-day -> "4:52 ص" */
    private static String fmt12(int mins) {
        int h = mins / 60, m = mins % 60;
        String p = "ص";
        if (h == 0) h = 12;
        else if (h == 12) p = "م";
        else if (h > 12) { h -= 12; p = "م"; }
        return h + ":" + String.format(Locale.US, "%02d", m) + " " + p;
    }

    /** "2:36 م" -> "2:36" (خلايا الجدول بدون ص/م مثل التصميم) */
    private static String stripPeriod(String disp) {
        if (disp == null) return "";
        return disp.replace(" ص", "").replace(" م", "").trim();
    }

    /** يحوّل الأرقام للشكل المستخدم في الويدجت (غربية افتراضيًا) */
    private static String digits(String s) {
        if (!ARABIC_INDIC_DIGITS) return s;
        StringBuilder sb = new StringBuilder(s.length());
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            sb.append(c >= '0' && c <= '9' ? (char) ('\u0660' + (c - '0')) : c);
        }
        return sb.toString();
    }

    private static int withAlpha(int color, int alpha) {
        return (color & 0x00FFFFFF) | (alpha << 24);
    }

    /** "yyyy-MM-dd" بالتاريخ المحلي — نفس مفتاح g في جدول التطبيق */
    private static String dayKey(Calendar c) {
        return String.format(Locale.US, "%04d-%02d-%02d",
                c.get(Calendar.YEAR), c.get(Calendar.MONTH) + 1, c.get(Calendar.DAY_OF_MONTH));
    }

    /** "05:13" -> 313، أو -1 لو الصيغة غلط */
    private static int parseMins(String t) {
        try {
            String[] hm = t.split(":");
            return Integer.parseInt(hm[0].trim()) * 60 + Integer.parseInt(hm[1].trim());
        } catch (Exception e) {
            return -1;
        }
    }

    /** الجدول الكامل اللي التطبيق بعته (WidgetBridge.updateTable)، أو null */
    private static synchronized JSONArray loadRows(SharedPreferences prefs) {
        String raw = prefs.getString("table", null);
        if (raw == null) return null;
        if (raw.equals(cachedRaw)) return cachedRows;
        try {
            JSONArray rows = new JSONObject(raw).optJSONArray("rows");
            cachedRaw = raw;
            cachedRows = rows;
            return rows;
        } catch (Exception e) {
            return null;
        }
    }

    /** صف يوم معيّن: دقائق {فجر, شروق, ظهر, عصر, مغرب, عشاء}، أو null لو اليوم مش في الجدول */
    private static int[] rowMinutes(JSONArray rows, String key) {
        for (int i = 0; i < rows.length(); i++) {
            JSONArray r = rows.optJSONArray(i);
            if (r != null && key.equals(r.optString(0, ""))) {
                int[] out = new int[6];
                for (int k = 0; k < 6; k++) {
                    int v = parseMins(r.optString(2 + k, ""));
                    if (v < 0) return null;
                    out[k] = v;
                }
                return out;
            }
        }
        return null;
    }

    /** "18 جمادى الآخرة 1448هـ" من القيمة المخزنة، أو null لو مفيش قيمة موثوقة لليوم ده */
    private static String hijriPart(Context context, long today) {
        HijriDateFetcher.Stored s = HijriDateFetcher.load(context);
        if (s == null) return null;
        long delta = today - s.forDay;
        int day = s.day;
        if (delta == 1 && day < 29) {
            // بعد منتصف الليل وقبل ما الجلب الجديد يوصل: اليوم الهجري +1 (آمن لأن الشهر 29 أو 30 يوم)
            day += 1;
        } else if (delta != 0) {
            return null;
        }
        return digits(String.valueOf(day)) + " " + s.month + " " + digits(String.valueOf(s.year)) + "هـ";
    }

    /** التاريخ الهجري من جدول التطبيق (حقل hijri في JSON الودجت)، أو null لو مفيش أو مش بتاع النهارده (بالتاريخ المحلي) */
    private static String tableHijri(Context context, Calendar now) {
        try {
            String json = context.getSharedPreferences("prayer_widget", Context.MODE_PRIVATE).getString("data", null);
            if (json == null) return null;
            JSONObject data = new JSONObject(json);
            Object h = data.opt("hijri");
            Object d = data.opt("hijriDay");
            if (!(h instanceof String) || !(d instanceof String)) return null;
            String hijri = (String) h;
            if (hijri.trim().isEmpty()) return null;
            return dayKey(now).equals(((String) d).trim()) ? hijri : null;
        } catch (Exception e) {
            return null;
        }
    }

    /** "الاثنين، ٣٠ نوفمبر ٢٠٢٦ | ٢٠ جمادى الآخرة ١٤٤٨هـ" — أو الميلادي بس لو الهجري مش متاح */
    private static String buildDateLine(Context context, Calendar now) {
        String greg = WEEKDAYS[now.get(Calendar.DAY_OF_WEEK) - 1] + "، "
                + digits(String.valueOf(now.get(Calendar.DAY_OF_MONTH))) + " "
                + GREG_MONTHS[now.get(Calendar.MONTH)] + " "
                + digits(String.valueOf(now.get(Calendar.YEAR)));
        String hijri = tableHijri(context, now);
        if (hijri == null) hijri = hijriPart(context, HijriDateFetcher.localDay(now));
        return digits(hijri != null ? greg + " | " + hijri : greg);
    }

    private static int layoutFor(AppWidgetManager mgr, int id) {
        Bundle o = mgr.getAppWidgetOptions(id);
        int minH = o != null ? o.getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_HEIGHT, 0) : 0;
        return minH >= LARGE_MIN_HEIGHT_DP ? R.layout.widget_prayer_large : R.layout.widget_prayer;
    }

    /** "11:38 ص" -> {"11:38", "ص"} */
    private static String[] splitPeriod(String disp) {
        if (disp == null) return new String[]{"", ""};
        String s = disp.trim();
        String period = "";
        if (s.endsWith("ص") || s.endsWith("م")) {
            period = s.substring(s.length() - 1);
            s = s.substring(0, s.length() - 1).trim();
        }
        return new String[]{s, period};
    }

    /** "متبقي ٥ س ٣٤ د" / "متبقي ٣٤ د" */
    private static String fmtRemaining(int diff) {
        int h = diff / 60, m = diff % 60;
        String s;
        if (h > 0 && m > 0) s = h + " س " + m + " د";
        else if (h > 0) s = h + " س";
        else s = m + " د";
        return digits("متبقي " + s);
    }

    /** "١١:٢٩ – ١١:٣٩ ص" (الفترة مرة واحدة لو الطرفين نفس الفترة) */
    private static String fmtRange(int a, int b) {
        String sa = fmt12(a), sb = fmt12(b);
        if (splitPeriod(sa)[1].equals(splitPeriod(sb)[1])) sa = stripPeriod(sa);
        return sa + " – " + sb;
    }

    /** سطر الكراهة: إحنا جوّه فترة كراهة دلوقتي، أو أقرب فترة جاية النهارده، أو null لو خلصوا */
    private static String karahLine(int[] day, int nowMins) {
        int[][] w = {
                {day[1], day[1] + K_SUNRISE},   // بعد الشروق
                {day[2] - K_ZENITH, day[2]},    // قبل الظهر
                {day[4] - K_ISFIRAR, day[4]}    // قبل المغرب
        };
        for (int[] r : w) {
            if (nowMins < r[0]) return digits("وقت الكراهة القادم: " + fmtRange(r[0], r[1]));
            if (nowMins < r[1]) return digits("وقت كراهة الآن — حتى " + fmt12(r[1]));
        }
        return null;
    }

    private static void render(Context context, AppWidgetManager mgr, int id) {
        int layout = layoutFor(mgr, id);
        boolean large = layout == R.layout.widget_prayer_large;
        RemoteViews views = new RemoteViews(context.getPackageName(), layout);
        SharedPreferences prefs = context.getSharedPreferences("prayer_widget", Context.MODE_PRIVATE);

        Calendar now = Calendar.getInstance();
        int nowMins = now.get(Calendar.HOUR_OF_DAY) * 60 + now.get(Calendar.MINUTE);
        String todayKey = dayKey(now);

        // سطر اليوم والتاريخ: بيتملي دايمًا، حتى لو مفيش مواقيت لسه
        views.setTextViewText(R.id.widgetDate, buildDateLine(context, now));

        // الضغط على الويدجت يفتح التطبيق — على كل مسارات render (بما فيها مفيش بيانات)
        Intent launch = new Intent(context, MainActivity.class);
        launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP);
        PendingIntent pi = PendingIntent.getActivity(context, 0, launch,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        views.setOnClickPendingIntent(R.id.widgetRoot, pi);

        int[] cellIds = {R.id.cFajr, R.id.cShuruq, R.id.cDhuhr, R.id.cAsr, R.id.cMaghrib, R.id.cIsha};
        int[] timeIds = {R.id.tFajr, R.id.tShuruq, R.id.tDhuhr, R.id.tAsr, R.id.tMaghrib, R.id.tIsha};
        int[] nameIds = {R.id.nFajr, R.id.nShuruq, R.id.nDhuhr, R.id.nAsr, R.id.nMaghrib, R.id.nIsha};
        int gold = context.getResources().getColor(R.color.widget_gold);
        int ink = context.getResources().getColor(R.color.widget_ink);
        int onNext = context.getResources().getColor(R.color.widget_on_next);
        int goldDim = withAlpha(gold, 0x80);
        int inkDim = withAlpha(ink, 0x80);

        // ---- البيانات: الجدول الكامل (مستقل عن التطبيق)، وإلا آخر إرسال قديم بشرط يكون بتاع النهارده ----
        Map<String, Integer> M = new HashMap<>();
        Integer fajrTomorrow = null;
        int[] todayRow = null;

        JSONArray rows = loadRows(prefs);
        if (rows != null) {
            todayRow = rowMinutes(rows, todayKey);
            if (todayRow != null) {
                for (int i = 0; i < ORDER.length; i++) M.put(ORDER[i], todayRow[i]);
                Calendar tm = (Calendar) now.clone();
                tm.add(Calendar.DAY_OF_MONTH, 1);
                int[] tRow = rowMinutes(rows, dayKey(tm));
                if (tRow != null) fajrTomorrow = tRow[0];
            }
        }

        if (M.isEmpty()) {
            // مفيش جدول (التطبيق لسه ما فتحش بعد التحديث): الإرسال القديم صالح بس لو اتبعت النهارده
            try {
                String json = prefs.getString("data", null);
                if (json != null) {
                    JSONObject data = new JSONObject(json);
                    if (todayKey.equals(data.optString("hijriDay", ""))) {
                        JSONArray prayers = data.optJSONArray("prayers");
                        if (prayers != null) {
                            for (int i = 0; i < prayers.length(); i++) {
                                JSONObject p = prayers.getJSONObject(i);
                                int v = parseMins(p.optString("time", ""));
                                if (v >= 0) M.put(p.optString("name", ""), v);
                            }
                        }
                        int ft = parseMins(data.optString("fajrTomorrow", ""));
                        if (ft >= 0) fajrTomorrow = ft;
                    }
                }
            } catch (Exception ignored) {}
        }

        if (M.isEmpty()) {
            views.setTextViewText(R.id.widgetNextLabel, "الصلاة القادمة");
            views.setTextViewText(R.id.widgetNextName, "—");
            views.setTextViewText(R.id.widgetNextTime, "");
            views.setTextViewText(R.id.widgetNextPeriod, "");
            views.setTextViewText(R.id.widgetCountdown, "افتح التطبيق لتحميل المواقيت");
            for (int i = 0; i < ORDER.length; i++) {
                views.setTextViewText(timeIds[i], "—");
                views.setTextColor(nameIds[i], gold);
                views.setTextColor(timeIds[i], ink);
                views.setFloat(cellIds[i], "setAlpha", 1.0f);
                views.setInt(cellIds[i], "setBackgroundResource", 0);
            }
            if (large) views.setViewVisibility(R.id.widgetKarah, View.GONE);
            mgr.updateAppWidget(id, views);
            return;
        }

        try {
            // الصلاة القادمة: أول وقت بعد الآن، وإلا فجر الغد
            String nextLabel = null;
            int nextIdx = -1, nextMins = -1, diff = -1;
            boolean tomorrow = false;
            for (int i = 0; i < ORDER.length; i++) {
                Integer v = M.get(ORDER[i]);
                if (v != null && v > nowMins) {
                    nextLabel = ORDER[i];
                    nextIdx = i;
                    nextMins = v;
                    diff = v - nowMins;
                    break;
                }
            }
            if (nextLabel == null && fajrTomorrow != null) {
                nextLabel = "فجر غدًا";
                nextIdx = 0;
                nextMins = fajrTomorrow;
                diff = (1440 - nowMins) + fajrTomorrow;
                tomorrow = true;
            }

            if (nextLabel != null) {
                // الشروق موعد مش صلاة (زي ما التطبيق بيعمل)
                views.setTextViewText(R.id.widgetNextLabel,
                        (!tomorrow && nextIdx == 1) ? "الموعد القادم" : "الصلاة القادمة");
                views.setTextViewText(R.id.widgetNextName, nextLabel);
                String[] tp = splitPeriod(fmt12(nextMins));
                views.setTextViewText(R.id.widgetNextTime, digits(tp[0]));
                views.setTextViewText(R.id.widgetNextPeriod, tp[1]);
                views.setTextViewText(R.id.widgetCountdown, fmtRemaining(diff));
                schedulePrayerAlarm(context, nextMins, tomorrow);
            } else {
                views.setTextViewText(R.id.widgetNextLabel, "الصلاة القادمة");
                views.setTextViewText(R.id.widgetNextName, "غدًا");
                views.setTextViewText(R.id.widgetNextTime, "");
                views.setTextViewText(R.id.widgetNextPeriod, "");
                views.setTextViewText(R.id.widgetCountdown, "—");
            }

            // صف المواقيت الستة: إبراز الصلاة القادمة + تعتيم اللي عدّت
            // بعد العشاء الخلية المميزة هي فجر، وبتعرض وقت فجر بكرة (نفس الرقم اللي فوق)
            for (int i = 0; i < ORDER.length; i++) {
                Integer shown = (tomorrow && i == 0) ? fajrTomorrow : M.get(ORDER[i]);
                views.setTextViewText(timeIds[i], shown != null ? digits(stripPeriod(fmt12(shown))) : "—");
                boolean hl = i == nextIdx;
                boolean dim = !hl && (nextIdx < 0 || tomorrow || i < nextIdx);
                views.setInt(cellIds[i], "setBackgroundResource", hl ? R.drawable.widget_cell_next : 0);
                views.setTextColor(nameIds[i], hl ? onNext : (dim ? goldDim : gold));
                views.setTextColor(timeIds[i], hl ? onNext : (dim ? inkDim : ink));
                views.setFloat(cellIds[i], "setAlpha", dim ? 0.5f : 1.0f);
            }

            // سطر الكراهة (الـ layout الكبير بس، ومن الجدول بس)
            if (large) {
                String karah = (todayRow != null && !tomorrow) ? karahLine(todayRow, nowMins) : null;
                if (karah != null) {
                    views.setTextViewText(R.id.widgetKarah, karah);
                    views.setViewVisibility(R.id.widgetKarah, View.VISIBLE);
                } else {
                    views.setViewVisibility(R.id.widgetKarah, View.GONE);
                }
            }
        } catch (Exception e) {
            views.setTextViewText(R.id.widgetCountdown, "تعذر قراءة البيانات");
        }

        mgr.updateAppWidget(id, views);
    }
}
