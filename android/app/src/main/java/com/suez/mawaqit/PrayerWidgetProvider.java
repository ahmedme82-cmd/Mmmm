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

    @Override
    public void onUpdate(Context context, AppWidgetManager mgr, int[] ids) {
        for (int id : ids) render(context, mgr, id);
        scheduleTick(context);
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
            // render كل دقيقة بيحدّث سطر التاريخ، فبيتغير بعد منتصف الليل على طول
            for (int id : ids) render(context, mgr, id);

            // التاريخ الهجري المخزن مش بتاع النهارده (أول يوم / أول تشغيل / النت كان فاصل): جدّده
            if (ids.length > 0 && HijriDateFetcher.needsRefresh(context)) {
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
        scheduleTick(context);
    }

    private static void scheduleTick(Context context) {
        AlarmManager am = (AlarmManager) context.getSystemService(Context.ALARM_SERVICE);
        if (am == null) return;
        Intent i = new Intent(ACTION_TICK).setClass(context, PrayerWidgetProvider.class);
        PendingIntent pi = PendingIntent.getBroadcast(context, 0, i,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        am.setRepeating(AlarmManager.RTC_WAKEUP, System.currentTimeMillis() + 60000, 60000, pi);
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
            String today = String.format(Locale.US, "%04d-%02d-%02d",
                    now.get(Calendar.YEAR), now.get(Calendar.MONTH) + 1, now.get(Calendar.DAY_OF_MONTH));
            return today.equals(((String) d).trim()) ? hijri : null;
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

    /** أقل ارتفاع (dp) يتحول عنده الودجت للـ layout الكبير (خطوط ومسافات أكبر، مش تمدد للصغير) */
    private static final int LARGE_MIN_HEIGHT_DP = 150;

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

    private static void render(Context context, AppWidgetManager mgr, int id) {
        RemoteViews views = new RemoteViews(context.getPackageName(), layoutFor(mgr, id));
        SharedPreferences prefs = context.getSharedPreferences("prayer_widget", Context.MODE_PRIVATE);
        String json = prefs.getString("data", null);

        // سطر اليوم والتاريخ: بيتملي دايمًا، حتى لو مفيش مواقيت لسه
        views.setTextViewText(R.id.widgetDate, buildDateLine(context, Calendar.getInstance()));

        // الضغط على الويدجت يفتح التطبيق — على كل مسارات render (بما فيها json == null)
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

        if (json == null) {
            views.setTextViewText(R.id.widgetNextName, "—");
            views.setTextViewText(R.id.widgetNextTime, "");
            views.setTextViewText(R.id.widgetNextPeriod, "");
            views.setTextViewText(R.id.widgetCountdown, "افتح التطبيق لتحميل المواقيت");
            for (int i = 0; i < ORDER.length; i++) {
                views.setTextViewText(timeIds[i], "—");
                views.setTextColor(nameIds[i], gold);
                views.setTextColor(timeIds[i], ink);
                views.setInt(cellIds[i], "setBackgroundResource", 0);
            }
            mgr.updateAppWidget(id, views);
            return;
        }

        try {
            JSONObject data = new JSONObject(json);

            Calendar now = Calendar.getInstance();
            int nowMins = now.get(Calendar.HOUR_OF_DAY) * 60 + now.get(Calendar.MINUTE);

            Map<String, Integer> M = new HashMap<>();
            Map<String, String> D = new HashMap<>();
            JSONArray prayers = data.optJSONArray("prayers");
            if (prayers != null) {
                for (int i = 0; i < prayers.length(); i++) {
                    JSONObject p = prayers.getJSONObject(i);
                    String t = p.optString("time", "");
                    try {
                        String[] hm = t.split(":");
                        String name = p.optString("name", "");
                        M.put(name, Integer.parseInt(hm[0]) * 60 + Integer.parseInt(hm[1]));
                        D.put(name, p.optString("display", ""));
                    } catch (Exception ignored) {}
                }
            }

            // الصلاة القادمة: أول وقت بعد الآن، وإلا فجر الغد
            String nextLabel = null, nextTime = null, highlight = null;
            int diff = -1;
            for (String n : ORDER) {
                Integer v = M.get(n);
                if (v != null && v > nowMins) {
                    nextLabel = n;
                    nextTime = D.get(n);
                    diff = v - nowMins;
                    highlight = n;
                    break;
                }
            }
            if (nextLabel == null) {
                String ft = data.optString("fajrTomorrow", "");
                if (!ft.isEmpty()) {
                    try {
                        String[] hm = ft.split(":");
                        int fm = Integer.parseInt(hm[0]) * 60 + Integer.parseInt(hm[1]);
                        nextLabel = "فجر غدًا";
                        nextTime = fmt12(fm);
                        diff = (1440 - nowMins) + fm;
                    } catch (Exception ignored) {}
                }
            }

            if (nextLabel != null) {
                views.setTextViewText(R.id.widgetNextName, nextLabel);
                String[] tp = splitPeriod(nextTime);
                views.setTextViewText(R.id.widgetNextTime, digits(tp[0]));
                views.setTextViewText(R.id.widgetNextPeriod, tp[1]);
                views.setTextViewText(R.id.widgetCountdown,
                        digits("متبقي " + String.format(Locale.US, "%02d:%02d", diff / 60, diff % 60)));
            } else {
                views.setTextViewText(R.id.widgetNextName, "غدًا");
                views.setTextViewText(R.id.widgetNextTime, "");
                views.setTextViewText(R.id.widgetNextPeriod, "");
                views.setTextViewText(R.id.widgetCountdown, "—");
            }

            // صف المواقيت الستة + إبراز خلية الصلاة القادمة
            for (int i = 0; i < ORDER.length; i++) {
                String disp = D.get(ORDER[i]);
                views.setTextViewText(timeIds[i],
                        disp != null && !stripPeriod(disp).isEmpty() ? digits(stripPeriod(disp)) : "—");
                boolean hl = ORDER[i].equals(highlight);
                views.setInt(cellIds[i], "setBackgroundResource", hl ? R.drawable.widget_cell_next : 0);
                views.setTextColor(nameIds[i], hl ? onNext : gold);
                views.setTextColor(timeIds[i], hl ? onNext : ink);
            }
        } catch (Exception e) {
            views.setTextViewText(R.id.widgetCountdown, "تعذر قراءة البيانات");
        }

        mgr.updateAppWidget(id, views);
    }
}
