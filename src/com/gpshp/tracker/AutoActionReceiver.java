package com.gpshp.tracker;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.widget.Toast;

/**
 * v1.9.16 · 桌面小组件点击与 BETA 自动化 Intent 出口。
 *
 * · WIDGET_TOGGLE：小组件点击，开始 / 暂停 / 继续（始终可用，无外部暴露风险）；
 * · AUTO_*：外部自动化动作，仅当 BETA「Intent 自动化出口」开启时响应，
 *   并受 com.gpshp.tracker.permission.CONTROL（normal）保护；
 *   供 am broadcast / MacroDroid 等本机自动化调用，不回传坐标或轨迹。
 */
public class AutoActionReceiver extends BroadcastReceiver {
    public static final String ACTION_WIDGET_TOGGLE = "com.gpshp.tracker.action.WIDGET_TOGGLE";
    public static final String ACTION_AUTO_START = "com.gpshp.tracker.action.AUTO_START";
    public static final String ACTION_AUTO_PAUSE = "com.gpshp.tracker.action.AUTO_PAUSE";
    public static final String ACTION_AUTO_RESUME = "com.gpshp.tracker.action.AUTO_RESUME";
    public static final String ACTION_AUTO_STOP = "com.gpshp.tracker.action.AUTO_STOP";
    public static final String ACTION_AUTO_LAP = "com.gpshp.tracker.action.AUTO_LAP";
    public static final String ACTION_AUTO_MARK = "com.gpshp.tracker.action.AUTO_MARK";
    public static final String ACTION_AUTO_LOAD = "com.gpshp.tracker.action.AUTO_LOAD_ARCHIVE";

    @Override public void onReceive(Context ctx, Intent intent) {
        if (ctx == null || intent == null) return;
        String a = intent.getAction();
        if (a == null) return;
        if (ACTION_WIDGET_TOGGLE.equals(a)) {
            toggle(ctx);
            return;
        }
        if (!Experimental.isEnabled(ctx, Experimental.ID_AUTOMATION)) return;
        if (ACTION_AUTO_START.equals(a)) {
            if (TrackService.sRunning) {
                Toast.makeText(ctx, "已在记录中", Toast.LENGTH_SHORT).show();
                return;
            }
            if (!hasLoc(ctx)) { promptPerm(ctx); return; }
            start(ctx, true);
        } else if (ACTION_AUTO_PAUSE.equals(a)) {
            if (TrackService.sRunning && !TrackService.sPaused) svc(ctx, TrackService.ACTION_PAUSE);
        } else if (ACTION_AUTO_RESUME.equals(a)) {
            if (TrackService.sRunning && TrackService.sPaused) svc(ctx, TrackService.ACTION_RESUME);
        } else if (ACTION_AUTO_STOP.equals(a)) {
            if (TrackService.sRunning) svc(ctx, TrackService.ACTION_STOP);
        } else if (ACTION_AUTO_LAP.equals(a)) {
            if (TrackService.sRunning) svc(ctx, TrackService.ACTION_LAP);
        } else if (ACTION_AUTO_MARK.equals(a)) {
            Intent i = new Intent(ctx, TrackService.class).setAction(TrackService.ACTION_MARK);
            i.putExtra(TrackService.EXTRA_TAG, intent.getStringExtra("tag"));
            i.putExtra(TrackService.EXTRA_NOTE, intent.getStringExtra("note"));
            ctx.startService(i);
        } else if (ACTION_AUTO_LOAD.equals(a)) {
            String name = intent.getStringExtra("name");
            if (name != null && name.length() > 0) {
                Intent b = new Intent(MainActivity.ACTION_LOAD_ARCHIVE);
                b.setPackage(ctx.getPackageName());
                b.putExtra("name", name);
                ctx.sendBroadcast(b);
            }
        }
    }

    private static boolean hasLoc(Context ctx) {
        return ctx.checkSelfPermission(android.Manifest.permission.ACCESS_FINE_LOCATION)
                == android.content.pm.PackageManager.PERMISSION_GRANTED
                || ctx.checkSelfPermission(android.Manifest.permission.ACCESS_COARSE_LOCATION)
                == android.content.pm.PackageManager.PERMISSION_GRANTED;
    }

    private static void promptPerm(Context ctx) {
        Toast.makeText(ctx, "请先打开 GPSHP 并授予定位权限", Toast.LENGTH_LONG).show();
        Intent i = new Intent(ctx, MainActivity.class);
        i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        ctx.startActivity(i);
    }

    /** 小组件与磁贴共用的切换逻辑：未开始→开始，记录中→暂停，暂停中→继续。 */
    public static void toggle(Context ctx) {
        if (TrackService.sRunning) {
            svc(ctx, TrackService.sPaused ? TrackService.ACTION_RESUME : TrackService.ACTION_PAUSE);
            return;
        }
        if (!hasLoc(ctx)) { promptPerm(ctx); return; }
        start(ctx, false);
    }

    private static void start(Context ctx, boolean fromAuto) {
        Intent i = new Intent(ctx, TrackService.class).setAction(TrackService.ACTION_START);
        i.putExtra("workout_type", Workout.FREE);
        i.putExtra("silent", fromAuto);
        ctx.startService(i);
    }

    private static void svc(Context ctx, String action) {
        try {
            ctx.startService(new Intent(ctx, TrackService.class).setAction(action));
        } catch (Throwable ignored) { }
    }
}
