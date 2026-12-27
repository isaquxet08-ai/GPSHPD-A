package com.gpshp.tracker;

import android.app.PendingIntent;
import android.appwidget.AppWidgetManager;
import android.appwidget.AppWidgetProvider;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.os.Build;
import android.widget.RemoteViews;

/**
 * v1.9.16 · 桌面小组件（2×2）：显示记录状态、距离、用时与心率，点击切换开始/暂停/继续。
 * 仅使用系统 RemoteViews + 纯文本，无装饰、无第三方库、零新权限。
 */
public class RecordWidgetProvider extends AppWidgetProvider {
    public static final String ACTION_WIDGET_REFRESH = "com.gpshp.tracker.action.WIDGET_REFRESH";

    @Override public void onReceive(Context ctx, Intent intent) {
        if (ACTION_WIDGET_REFRESH.equals(intent == null ? null : intent.getAction())) {
            updateAll(ctx);
            return;
        }
        super.onReceive(ctx, intent);
    }

    @Override public void onUpdate(Context ctx, AppWidgetManager mgr, int[] ids) {
        RemoteViews rv = build(ctx);
        if (rv == null) return;
        for (int i = 0; i < ids.length; i++) mgr.updateAppWidget(ids[i], rv);
    }

    public static void updateAll(Context ctx) {
        if (ctx == null) return;
        try {
            AppWidgetManager mgr = AppWidgetManager.getInstance(ctx);
            int[] ids = mgr.getAppWidgetIds(new ComponentName(ctx, RecordWidgetProvider.class));
            RemoteViews rv = build(ctx);
            if (ids != null && rv != null) {
                for (int i = 0; i < ids.length; i++) mgr.updateAppWidget(ids[i], rv);
            }
        } catch (Throwable ignored) { }
    }

    private static RemoteViews build(Context ctx) {
        try {
            RemoteViews rv = new RemoteViews(ctx.getPackageName(), R.layout.widget_record);
            Intent i = new Intent(ctx, AutoActionReceiver.class)
                    .setAction(AutoActionReceiver.ACTION_WIDGET_TOGGLE);
            int flags = PendingIntent.FLAG_UPDATE_CURRENT;
            if (Build.VERSION.SDK_INT >= 23) flags |= PendingIntent.FLAG_IMMUTABLE;
            rv.setOnClickPendingIntent(R.id.widget_root,
                    PendingIntent.getBroadcast(ctx, 0, i, flags));

            boolean running = TrackService.sRunning;
            boolean paused = TrackService.sPaused;
            String state = !running ? "待机 · 点击开始" : (paused ? "已暂停 · 点击继续" : "记录中 · 点击暂停");
            long m = Math.max(0, TrackService.sDistM);
            String dist = m >= 1000 ? String.format(java.util.Locale.US, "%.2f km", m / 1000.0) : (m + " m");
            long secs = Math.max(0, TrackService.sMovingS);
            String dur = String.format(java.util.Locale.US, "%02d:%02d:%02d",
                    secs / 3600, (secs % 3600) / 60, secs % 60);
            String hr = TrackService.sHr > 0 ? (" · 心率 " + TrackService.sHr) : "";
            rv.setTextViewText(R.id.widget_state, state);
            rv.setTextViewText(R.id.widget_dist, dist);
            rv.setTextViewText(R.id.widget_time, dur + hr);
            return rv;
        } catch (Throwable ignored) { }
        return null;
    }
}
