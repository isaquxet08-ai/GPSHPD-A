package com.gpshp.tracker;

import android.content.Context;
import android.location.GnssStatus;
import android.location.Location;
import android.os.Build;
import android.util.Log;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

/**
 * GPSHP 原样日志系统
 * 设计原则：只记录、不加工、不清洗、不过滤、不转换坐标系；
 * 每次定位回调在过滤之前先把原始 Location / NMEA / 卫星状态完整落盘，
 * 同时写入 logcat（GPSHP_RAW），即使公共存储尚未授权也不会丢日志。
 * 为降低高频 NMEA 的 I/O 压力，采用 1 秒批量追加（原文一字不改，仅合并写入）。
 * 文件位置：公共存储 GPSHP/logs/GPSHP_RAW_yyyyMMdd.log（UTF-8 追加写）
 */
public class RawLogger {
    public static final String TAG = "GPSHP_RAW";
    public static final String CRASH_TAG = "GPSHP_CRASH";
    public static final String SUB_DIR = "logs";

    private static final StringBuilder BUFFER = new StringBuilder();
    private static Context appCtx;
    private static ScheduledExecutorService flusher;
    private static boolean crashHandlerInstalled = false;

    public static String fileName() {
        return "GPSHP_RAW_" + GpshpData.todayString() + ".log";
    }

    public static String crashFileName() {
        return "GPSHP_CRASH_" + GpshpData.todayString() + ".log";
    }

    public static synchronized void init(Context ctx) {
        appCtx = ctx.getApplicationContext();
        if (flusher == null) {
            flusher = Executors.newSingleThreadScheduledExecutor();
            flusher.scheduleWithFixedDelay(new Runnable() {
                @Override public void run() { flushNow(); }
            }, 2000, 2000, TimeUnit.MILLISECONDS);
        }
        installCrashHandler(ctx);
        autoCleanupIfDue(appCtx);
    }

    public static synchronized void write(Context ctx, String tag, String raw) {
        if (ctx != null) appCtx = ctx.getApplicationContext();
        String line = "[" + GpshpData.nowString() + "] " + tag + "|" + raw;
        try { Log.i(TAG, line); } catch (Throwable ignored) { }
        boolean needFlush;
        synchronized (BUFFER) {
            BUFFER.append(line).append('\n');
            needFlush = BUFFER.length() >= 8192;
        }
        if (needFlush) flushNow();
    }

    /** 立即把缓冲中的原样日志追加落盘（文件内容与 logcat 完全一致，不做修改）。 */
    public static synchronized void flushNow() {
        String text;
        synchronized (BUFFER) {
            if (BUFFER.length() == 0) return;
            text = BUFFER.toString();
            BUFFER.setLength(0);
        }
        if (appCtx == null) return;
        try {
            TrackStore.appendLog(appCtx, SUB_DIR, fileName(), text);
        } catch (Throwable e) {
            try { Log.w(TAG, "LOG_FILE_WRITE_FAILED|" + e.getMessage()); } catch (Throwable ignored) { }
        }
    }

    /** 原样保存 Android Location 对象的完整文本（含 provider、经纬度、海拔、精度、速度、方位、时间等）。 */
    public static void location(Context ctx, String stage, Location loc) {
        write(ctx, "RAW_LOCATION_" + stage, loc == null ? "null" : loc.toString());
    }

    /** 原样保存 GNSS 芯片输出的 NMEA 报文（如 $GPGGA / $BDGGA / $GNRMC，一字不改）。 */
    public static void nmea(Context ctx, String sentence) {
        write(ctx, "RAW_NMEA", sentence);
    }

    /** 原样保存每颗卫星的原始状态：svid、星座、是否参与定位、载噪比、仰角、方位角。 */
    public static void gnss(Context ctx, GnssStatus status) {
        if (status == null) return;
        StringBuilder sb = new StringBuilder();
        sb.append("COUNT=").append(status.getSatelliteCount());
        for (int i = 0; i < status.getSatelliteCount(); i++) {
            sb.append(" ; [svid=").append(status.getSvid(i))
                    .append(",constellation=").append(status.getConstellationType(i))
                    .append(",usedInFix=").append(status.usedInFix(i))
                    .append(",cn0DbHz=").append(status.getCn0DbHz(i))
                    .append(",elev=").append(status.getElevationDegrees(i))
                    .append(",azim=").append(status.getAzimuthDegrees(i))
                    .append(",hasEphemeris=").append(status.hasEphemerisData(i))
                    .append(']');
        }
        write(ctx, "RAW_GNSS", sb.toString());
    }

    public static void error(Context ctx, String where, Throwable t) {
        StringBuilder sb = new StringBuilder(where);
        if (t != null) {
            sb.append(" | ").append(t.toString());
            StackTraceElement[] st = t.getStackTrace();
            for (int i = 0; i < Math.min(8, st.length); i++) sb.append(" @ ").append(st[i]);
        }
        write(ctx, "ERROR", sb.toString());
    }

    /** 安装全局崩溃捕获：把未捕获异常的完整堆栈写入 GPSHP_CRASH_yyyyMMdd.log。 */
    public static synchronized void installCrashHandler(Context ctx) {
        if (crashHandlerInstalled) return;
        crashHandlerInstalled = true;
        final Thread.UncaughtExceptionHandler previous = Thread.getDefaultUncaughtExceptionHandler();
        final Context c = ctx.getApplicationContext();
        Thread.setDefaultUncaughtExceptionHandler(new Thread.UncaughtExceptionHandler() {
            @Override public void uncaughtException(Thread thread, Throwable ex) {
                StringBuilder sb = new StringBuilder();
                sb.append('[').append(GpshpData.nowString()).append("] CRASH|thread=")
                        .append(thread == null ? "unknown" : thread.getName())
                        .append("|device=").append(Build.MANUFACTURER).append(' ').append(Build.MODEL)
                        .append("|android=").append(Build.VERSION.RELEASE)
                        .append("(API ").append(Build.VERSION.SDK_INT).append(')')
                        .append('\n');
                Throwable cur = ex;
                while (cur != null) {
                    sb.append(cur.toString()).append('\n');
                    StackTraceElement[] st = cur.getStackTrace();
                    for (StackTraceElement e : st) sb.append("    at ").append(e).append('\n');
                    cur = cur.getCause();
                }
                String report = sb.toString();
                try { Log.e(CRASH_TAG, report); } catch (Throwable ignored) { }
                try {
                    if (c != null) TrackStore.appendLog(c, SUB_DIR, crashFileName(), report);
                } catch (Throwable ignored) { }
                flushNow();
                if (previous != null) previous.uncaughtException(thread, ex);
                else System.exit(1);
            }
        });
    }

    /** 读取当天原样日志末尾内容；若公共存储未写入成功，则从 logcat 兜底读取。 */
    public static String readRecent(Context ctx, int maxChars) {
        flushNow();
        String fileText = TrackStore.readLogTail(ctx, SUB_DIR, fileName(), maxChars);
        if (fileText != null && fileText.length() > 0) return fileText;
        StringBuilder sb = new StringBuilder();
        try {
            Process p = Runtime.getRuntime().exec(
                    "logcat -d -t 400 -s " + TAG + ":I " + CRASH_TAG + ":E");
            final java.io.InputStream err = p.getErrorStream();
            if (err != null) {
                Thread drainer = new Thread(new Runnable() {
                    @Override public void run() {
                        try {
                            byte[] b = new byte[1024];
                            while (err.read(b) > 0) { }
                        } catch (Throwable ignored) { }
                    }
                }, "gpshp-logcat-drain");
                drainer.setDaemon(true);
                drainer.start();
            }
            BufferedReader br = new BufferedReader(new InputStreamReader(p.getInputStream(), "UTF-8"));
            String line;
            while ((line = br.readLine()) != null) sb.append(line).append('\n');
            br.close();
            try { p.waitFor(5, TimeUnit.SECONDS); } catch (InterruptedException ignored) { }
            p.destroy();
        } catch (Throwable ignored) { }
        if (sb.length() == 0) return null;
        return sb.length() > maxChars ? sb.substring(sb.length() - maxChars) : sb.toString();
    }

    /** 读取当天崩溃日志（若存在）。 */
    public static String readCrash(Context ctx) {
        return TrackStore.readLog(ctx, SUB_DIR, crashFileName());
    }

    /** 读取当天崩溃日志末尾（v1.9.18：限制长度，避免超长堆栈卡住日志弹窗）。 */
    public static String readCrashTail(Context ctx, int maxChars) {
        return TrackStore.readLogTail(ctx, SUB_DIR, crashFileName(), maxChars);
    }

    /** 日志目录（仅直接存储权限下可列举/清理，与写入路径一致）。 */
    private static java.io.File logDir(Context ctx) {
        if (ctx != null && TrackStore.hasDirectAccess(ctx)) {
            return new java.io.File(android.os.Environment.getExternalStorageDirectory(),
                    TrackStore.ROOT_DIR + java.io.File.separator + SUB_DIR);
        }
        return null;
    }

    /** 统计日志：返回 [文件数, 字节数]。 */
    public static long[] logStats(Context ctx) {
        long count = 0, bytes = 0;
        java.io.File dir = logDir(ctx);
        if (dir != null && dir.isDirectory()) {
            java.io.File[] files = dir.listFiles();
            if (files != null) {
                for (java.io.File f : files) {
                    String n = f.getName();
                    if (f.isFile() && (n.startsWith("GPSHP_RAW_") || n.startsWith("GPSHP_CRASH_"))
                            && n.endsWith(".log")) {
                        count++;
                        bytes += f.length();
                    }
                }
            }
        }
        return new long[]{count, bytes};
    }

    /**
     * 清理超过 keepDays 天的原样日志与崩溃日志（保留当天与最近的）。
     * 返回删除的文件数；无直接存储权限时返回 -1（由界面提示）。
     */
    public static int cleanupOldLogs(Context ctx, int keepDays) {
        java.io.File dir = logDir(ctx);
        if (dir == null || !dir.isDirectory()) return -1;
        if (keepDays < 1) keepDays = 7;
        long cutoff = System.currentTimeMillis() - keepDays * 86400000L;
        int deleted = 0;
        java.io.File[] files = dir.listFiles();
        if (files != null) {
            for (java.io.File f : files) {
                String n = f.getName();
                if (!f.isFile() || !(n.startsWith("GPSHP_RAW_") || n.startsWith("GPSHP_CRASH_"))
                        || !n.endsWith(".log")) continue;
                if (("GPSHP_RAW_" + GpshpData.todayString() + ".log").equals(n)
                        || ("GPSHP_CRASH_" + GpshpData.todayString() + ".log").equals(n)) continue;
                if (f.lastModified() > 0 && f.lastModified() < cutoff) {
                    if (f.delete()) deleted++;
                }
            }
        }
        return deleted;
    }

    /** 每日最多自动清理一次旧日志（保留天数读取设置 log_keep_days，默认 7 天）。 */
    public static void autoCleanupIfDue(Context ctx) {
        if (ctx == null) return;
        try {
            android.content.SharedPreferences sp = ctx.getSharedPreferences("gpshp_state",
                    android.content.Context.MODE_PRIVATE);
            String today = GpshpData.todayString();
            if (today.equals(sp.getString("log_cleanup_day", ""))) return;
            int keepDays = sp.getInt("log_keep_days", 7);
            int n = cleanupOldLogs(ctx, keepDays);
            if (n >= 0) {
                sp.edit().putString("log_cleanup_day", today).apply();
                if (n > 0) write(ctx, "STORAGE", "AUTO_LOG_CLEANUP|keepDays=" + keepDays + "|deleted=" + n);
            }
        } catch (Throwable ignored) { }
    }
}
