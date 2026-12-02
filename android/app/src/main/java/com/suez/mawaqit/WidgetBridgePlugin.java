package com.suez.mawaqit;

import android.content.Context;
import android.content.SharedPreferences;
import com.getcapacitor.JSObject;
import com.getcapacitor.Plugin;
import com.getcapacitor.PluginCall;
import com.getcapacitor.PluginMethod;
import com.getcapacitor.annotation.CapacitorPlugin;

@CapacitorPlugin(name = "WidgetBridge")
public class WidgetBridgePlugin extends Plugin {

    /** تشغيل التطبيق: جدّد التاريخ الهجري للويدجت */
    @Override
    public void load() {
        HijriDateFetcher.refreshInBackground(getContext(), true);
    }

    /** كل مرة التطبيق يرجع للواجهة */
    @Override
    protected void handleOnResume() {
        HijriDateFetcher.refreshInBackground(getContext(), true);
    }

    @PluginMethod()
    public void updateWidget(PluginCall call) {
        String json = call.getString("json");
        if (json != null) {
            SharedPreferences prefs = getContext().getSharedPreferences("prayer_widget", Context.MODE_PRIVATE);
            prefs.edit().putString("data", json).apply();
            PrayerWidgetProvider.refresh(getContext());
            HijriWidgetProvider.refresh(getContext());
        }
        call.resolve();
    }

    /**
     * الجدول الكامل (كل أيام المحافظة المختارة): {gov, rows:[[g,h,f,s,d,a,m,i],...]}
     * الودجت بيحسب منه بنفسه، فمبقاش معتمد على إن التطبيق يفضل شغال.
     */
    @PluginMethod()
    public void updateTable(PluginCall call) {
        String json = call.getString("json");
        if (json != null) {
            SharedPreferences prefs = getContext().getSharedPreferences("prayer_widget", Context.MODE_PRIVATE);
            prefs.edit().putString("table", json).apply();
            PrayerWidgetProvider.refresh(getContext());
        }
        call.resolve();
    }
}
