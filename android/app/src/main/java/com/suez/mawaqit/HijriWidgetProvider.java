package com.suez.mawaqit;

import android.app.AlarmManager;
import android.app.PendingIntent;
import android.appwidget.AppWidgetManager;
import android.appwidget.AppWidgetProvider;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.widget.RemoteViews;

import org.json.JSONObject;

import java.util.Calendar;
import java.util.Locale;

/** ويدجت مستقل بيعرض التاريخ الهجري بس، بيعتمد على HijriDateFetcher للجلب والتخزين. */
public class HijriWidgetProvider extends AppWidgetProvider {

    public static final String ACTION_TICK = "com.suez.mawaqit.HIJRI_WIDGET_TICK";

    private static final String[] MONTHS = {"محرم", "صفر", "ربيع الأول", "ربيع الآخر", "جمادى الأولى",
            "جمادى الآخرة", "رجب", "شعبان", "رمضان", "شوال", "ذو القعدة", "ذو الحجة"};

    @Override
    public void onUpdate(Context context, AppWidgetManager mgr, int[] ids) {
        for (int id : ids) render(context, mgr, id);
        scheduleTick(context);
    }

    @Override
    public void onReceive(Context context, Intent intent) {
        super.onReceive(context, intent);
        if (ACTION_TICK.equals(intent.getAction())) {
            AppWidgetManager mgr = AppWidgetManager.getInstance(context);
            int[] ids = mgr.getAppWidgetIds(new ComponentName(context, HijriWidgetProvider.class));
            for (int id : ids) render(context, mgr, id);

            if (ids.length > 0 && HijriDateFetcher.needsRefresh(context)) {
                final Context app = context.getApplicationContext();
                final PendingResult pending = goAsync();
                new Thread(new Runnable() {
                    @Override
                    public void run() {
                        try {
                            HijriDateFetcher.refreshBlocking(app);
                            renderAll(app);
                        } finally {
                            pending.finish();
                        }
                    }
                }, "hijri-widget-tick").start();
            }
        }
    }

    public static void refresh(Context context) {
        renderAll(context);
        scheduleTick(context);
    }

    private static void renderAll(Context context) {
        AppWidgetManager mgr = AppWidgetManager.getInstance(context);
        int[] ids = mgr.getAppWidgetIds(new ComponentName(context, HijriWidgetProvider.class));
        for (int id : ids) render(context, mgr, id);
    }

    private static void scheduleTick(Context context) {
        AlarmManager am = (AlarmManager) context.getSystemService(Context.ALARM_SERVICE);
        if (am == null) return;
        Intent i = new Intent(ACTION_TICK).setClass(context, HijriWidgetProvider.class);
        PendingIntent pi = PendingIntent.getBroadcast(context, 0, i,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        am.setRepeating(AlarmManager.RTC_WAKEUP, System.currentTimeMillis() + 60000, 60000, pi);
    }

    private static void render(Context context, AppWidgetManager mgr, int id) {
        RemoteViews views = new RemoteViews(context.getPackageName(), R.layout.widget_hijri);
        views.setTextViewText(R.id.widgetHijriText, buildLabel(context));

        // الضغط على الويدجت يفتح التطبيق
        Intent launch = new Intent(context, MainActivity.class);
        launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP);
        PendingIntent pi = PendingIntent.getActivity(context, 0, launch,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        views.setOnClickPendingIntent(R.id.widgetHijriRoot, pi);
        mgr.updateAppWidget(id, views);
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

    /** "18 جمادى الآخرة 1448هـ" — دايمًا فيه قيمة: المخزن لو صالح، وإلا الحساب المحلي */
    private static String buildLabel(Context context) {
        Calendar now = Calendar.getInstance();
        long today = HijriDateFetcher.localDay(now);

        // الأول: التاريخ الهجري من جدول التطبيق (بيتعرض زي ما هو، فيه هـ بالفعل)
        String table = tableHijri(context, now);
        if (table != null) return table;

        int day = 0;
        int year = 0;
        String month = null;

        HijriDateFetcher.Stored s = HijriDateFetcher.load(context);
        if (s != null) {
            long delta = today - s.forDay;
            if (delta == 0) {
                day = s.day;
                month = s.month;
                year = s.year;
            } else if (delta == 1 && s.day < 29) {
                // بعد منتصف الليل وقبل الجلب الجديد: اليوم الهجري +1
                day = s.day + 1;
                month = s.month;
                year = s.year;
            }
        }

        if (month == null) {
            int[] h = civilHijri(now);
            int mi = Math.max(1, Math.min(12, h[1]));
            day = h[0];
            month = MONTHS[mi - 1];
            year = h[2];
        }

        return day + " " + month + " " + year + "هـ";
    }

    // Civil (Kuwaiti) Hijri from a Gregorian Calendar. Returns {day, month 1-12, year}.
    private static int[] civilHijri(Calendar g) {
        int gy = g.get(Calendar.YEAR), gm = g.get(Calendar.MONTH) + 1, gd = g.get(Calendar.DAY_OF_MONTH);
        int a = (14 - gm) / 12;
        int y = gy + 4800 - a;
        int m = gm + 12 * a - 3;
        long jdn = gd + (153L * m + 2) / 5 + 365L * y + y / 4 - y / 100 + y / 400 - 32045;
        long l = jdn - 1948440 + 10632;
        long n = (l - 1) / 10631;
        l = l - 10631 * n + 354;
        long j = ((10985 - l) / 5316) * ((50 * l) / 17719) + (l / 5670) * ((43 * l) / 15238);
        l = l - ((30 - j) / 15) * ((17719 * j) / 50) - (j / 16) * ((15238 * j) / 43) + 29;
        int hm = (int) ((24 * l) / 709);
        int hd = (int) (l - (709L * hm) / 24);
        int hy = (int) (30 * n + j - 30);
        return new int[]{hd, hm, hy};
    }
}
