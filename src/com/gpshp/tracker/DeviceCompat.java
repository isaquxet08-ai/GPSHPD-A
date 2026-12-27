package com.gpshp.tracker;

import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.os.Build;
import android.provider.Settings;

/**
 * v1.9.18 · 设备兼容辅助（纯 Android 原生 API，无第三方库、无联网）。
 *
 * 面向小米 / 红米 HyperOS（含 Redmi Note 14 Pro，天玑 7300-Ultra / Android 14）：
 *  · 识别厂商并提供机型标签，便于原样日志与诊断信息定位问题；
 *  · 提供 HyperOS 后台保活专项路径与应用详情直达入口；
 *  · 适当放宽 HyperOS 亮屏 GPS 采样间隔，降低 MTK 平台限流与日志压力。
 */
public final class DeviceCompat {
    private DeviceCompat() {}

    public static boolean isXiaomi() {
        String m = safe(Build.MANUFACTURER).toLowerCase(java.util.Locale.US);
        String b = safe(Build.BRAND).toLowerCase(java.util.Locale.US);
        return m.contains("xiaomi") || m.contains("redmi") || m.contains("poco")
                || b.contains("xiaomi") || b.contains("redmi") || b.contains("poco");
    }

    /** 用于原样日志与日志弹窗底部的机型信息。 */
    public static String deviceLabel() {
        return safe(Build.MANUFACTURER).trim() + " " + safe(Build.MODEL).trim()
                + " · Android " + safe(Build.VERSION.RELEASE) + " (API " + Build.VERSION.SDK_INT + ")";
    }

    /** HyperOS / MIUI 后台保活专项路径（应用详情直达入口配合）。 */
    public static String hyperOsHint() {
        return "检测到小米 / 红米 HyperOS（含 Redmi Note 14 Pro），请按以下顺序确认：\n"
                + "① 设置 → 应用设置 → 应用管理 → GPSHP → 自启动：开启，省电策略：无限制；\n"
                + "② 同页「权限」→ 定位：始终允许精确位置；通知：允许；\n"
                + "③ 公共存储：点「存储授权」允许管理所有文件（或选 GPSHP 文件夹）；\n"
                + "④ 最近任务下拉 GPSHP 卡片加锁，关闭「超级省电」，避免锁屏断录。";
    }

    /** 直达系统应用详情页，可一次设置自启动 / 省电策略 / 权限 / 通知。 */
    public static boolean openAppDetails(Context ctx) {
        if (ctx == null) return false;
        try {
            Intent i = new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                    Uri.parse("package:" + ctx.getPackageName()));
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            ctx.startActivity(i);
            return true;
        } catch (Throwable t) {
            return false;
        }
    }

    /** GPS 采样间隔（ms）：HyperOS / 天玑平台亮屏放宽到 500ms，息屏仍 1000ms。 */
    public static int gpsIntervalMs(boolean screenOn) {
        if (isXiaomi()) return screenOn ? 500 : 1000;
        return screenOn ? 200 : 1000;
    }

    private static String safe(String s) {
        return s == null ? "" : s;
    }
}
