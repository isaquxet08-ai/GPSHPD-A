package com.gpshp.tracker;

import android.app.NotificationManager;
import android.content.Context;
import android.content.pm.PackageManager;
import android.os.Build;

/**
 * v1.9.10 通知权限统一判定与文案。
 *
 * <p>问题：Android 13 以下没有 POST_NOTIFICATIONS 运行时权限，直接对
 * {@code Manifest.permission.POST_NOTIFICATIONS} 调用 checkSelfPermission 会永远返回
 * DENIED，导致用户明明在系统里开着通知，调试窗口 / 自检却显示「未授予」。
 *
 * <p>这里按系统版本分别判定：Android 13+ 先看 POST_NOTIFICATIONS 运行时权限，
 * 所有版本再看系统通知总开关（{@link NotificationManager#areNotificationsEnabled()}）。
 */
public final class NotifyPerm {
    private NotifyPerm() { }

    /** 通知是否可用。 */
    public static boolean allowed(Context ctx) {
        if (ctx == null) return false;
        try {
            if (Build.VERSION.SDK_INT >= 33) {
                if (ctx.checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS)
                        != PackageManager.PERMISSION_GRANTED) {
                    return false;
                }
            }
            NotificationManager nm = (NotificationManager)
                    ctx.getSystemService(Context.NOTIFICATION_SERVICE);
            if (nm != null) return nm.areNotificationsEnabled();
            return true;
        } catch (Throwable t) {
            // 判定失败不误报未授权（通知本身是否弹出由系统决定）
            return true;
        }
    }

    /** 权限行文案：已授予 / 未授予（供调试窗口等权限清单使用）。 */
    public static String text(Context ctx) {
        return allowed(ctx) ? "已授予" : "未授予";
    }

    /** 保活自检文案：已允许 ✓ / 未允许。 */
    public static String allowText(Context ctx) {
        return allowed(ctx) ? "已允许 ✓" : "未允许";
    }
}
