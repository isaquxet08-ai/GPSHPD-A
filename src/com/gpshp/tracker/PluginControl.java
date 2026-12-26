package com.gpshp.tracker;

import android.content.Context;
import android.content.Intent;

/**
 * v1.9.8 受控面板（JSON 插件 type = control）与 Binder 网关共用的记录状态摘要与控制执行。
 *
 * 控制边界与第三方插件完全一致：
 *  · 只能读取不含坐标的状态摘要（记录状态、用时、距离、轨迹点、心率、卡路里）；
 *  · 只能控制「已开始」的记录（pause / resume / lap / stop），不能 start；
 *  · 真正执行前，由调用方（网关 / 受控面板 Activity）各自完成门禁校验
 *    （插件系统开启、授权有效、能力覆盖、动作在声明范围内），这里只做最后一次
 *    「是否正在记录 / 状态是否允许」的校验，再通过既有 TrackService action 执行。
 */
public final class PluginControl {
    private PluginControl() {}

    /** 状态摘要数据（key=value 行；网关 status 命令原样返回，不含坐标）。 */
    public static String statusData() {
        StringBuilder sb = new StringBuilder();
        sb.append("running=").append(TrackService.sRunning ? 1 : 0).append('\n');
        sb.append("paused=").append(TrackService.sPaused ? 1 : 0).append('\n');
        sb.append("workout=").append(TrackService.sWorkoutType == null ? "" : TrackService.sWorkoutType).append('\n');
        sb.append("elapsed_s=").append(TrackService.sMovingS).append('\n');
        sb.append("distance_m=").append(TrackService.sDistM).append('\n');
        sb.append("points=").append(TrackService.sPoints).append('\n');
        sb.append("hr_bpm=").append(TrackService.sHr).append('\n');
        sb.append("avg_hr_bpm=").append(TrackService.sAvgHr).append('\n');
        sb.append("kcal=").append(Math.round(TrackService.sKcal)).append('\n');
        sb.append("api=").append(PluginApi.API_VERSION);
        return sb.toString();
    }

    /** 状态摘要（中文可读版，供受控面板显示；同样不含坐标 / 文件）。 */
    public static String statusSummary() {
        StringBuilder sb = new StringBuilder();
        boolean running = TrackService.sRunning;
        boolean paused = TrackService.sPaused;
        sb.append("记录：").append(!running ? "未开始（插件只能控制已开始的记录）"
                : (paused ? "已暂停" : "记录中")).append('\n');
        String wt = TrackService.sWorkoutType == null ? "" : TrackService.sWorkoutType.trim();
        sb.append("运动类型：").append(wt.isEmpty() ? "—" : wt).append('\n');
        sb.append("用时：").append(formatDuration(TrackService.sMovingS)).append('\n');
        sb.append("距离：").append(formatDistance(TrackService.sDistM)).append('\n');
        sb.append("轨迹点：").append(TrackService.sPoints).append('\n');
        if (TrackService.sHr > 0) {
            sb.append("心率：").append(TrackService.sHr).append(" bpm");
            if (TrackService.sAvgHr > 0) sb.append(" · 平均 ").append(TrackService.sAvgHr);
            sb.append('\n');
        } else {
            sb.append("心率：—（未连接）\n");
        }
        sb.append("卡路里：").append(Math.round(TrackService.sKcal)).append(" kcal");
        return sb.toString();
    }

    public static String formatDuration(long sec) {
        if (sec < 0) sec = 0;
        long h = sec / 3600;
        long m = (sec % 3600) / 60;
        long s = sec % 60;
        if (h > 0) return String.format(java.util.Locale.US, "%d:%02d:%02d", h, m, s);
        return String.format(java.util.Locale.US, "%02d:%02d", m, s);
    }

    public static String formatDistance(long meters) {
        if (meters < 0) meters = 0;
        if (meters < 1000) return meters + " m";
        return String.format(java.util.Locale.US, "%.2f km", meters / 1000.0);
    }

    /** 纯逻辑：动作是否在该插件声明的 actions 白名单内。 */
    public static boolean actionDeclared(JsonPlugin.Plugin p, String cmd) {
        if (p == null || cmd == null) return false;
        for (String a : p.actions) {
            if (cmd.equals(a)) return true;
        }
        return false;
    }

    /** 结果码 → 中文说明（与网关返回给第三方插件的 message 一致）。 */
    public static String resultMessage(int code) {
        switch (code) {
            case PluginApi.RESULT_OK: return "ok";
            case PluginApi.RESULT_ERROR: return "失败";
            case PluginApi.RESULT_DENIED: return "未授权";
            case PluginApi.RESULT_DISABLED: return "插件系统未开启";
            case PluginApi.RESULT_UNSUPPORTED: return "不支持的命令";
            case PluginApi.RESULT_PERMISSION: return "缺少应用权限";
            default: return "失败";
        }
    }

    /** 控制动作原因码 → 中文说明。 */
    public static String reasonMessage(int code) {
        switch (code) {
            case 0: return "ok";
            case 1: return "当前未在记录，插件只能控制已开始的记录";
            case 2: return "已处于暂停状态";
            case 3: return "未处于暂停状态";
            case 4: return "暂停中不能计圈";
            case 5: return "未授予定位权限，无法记录";
            case 6: return "发送控制指令失败";
            default: return "失败";
        }
    }

    /**
     * 执行控制动作（pause / resume / lap / stop），返回 [结果码, 原因码]。
     * 不负责授权 / 系统开关校验：调用方必须先完成门禁校验。
     */
    public static int[] exec(Context ctx, String cmd) {
        if (ctx == null) return new int[]{PluginApi.RESULT_ERROR, 6};
        if (cmd == null || !PluginApi.isControlCommand(cmd)) {
            return new int[]{PluginApi.RESULT_UNSUPPORTED, 0};
        }
        if (!TrackService.sRunning) return new int[]{PluginApi.RESULT_ERROR, 1};
        String action;
        if (PluginApi.CMD_PAUSE.equals(cmd)) {
            if (TrackService.sPaused) return new int[]{PluginApi.RESULT_OK, 0};
            action = TrackService.ACTION_PAUSE;
        } else if (PluginApi.CMD_RESUME.equals(cmd)) {
            if (!TrackService.sPaused) return new int[]{PluginApi.RESULT_ERROR, 3};
            action = TrackService.ACTION_RESUME;
        } else if (PluginApi.CMD_STOP.equals(cmd)) {
            action = TrackService.ACTION_STOP;
        } else if (PluginApi.CMD_LAP.equals(cmd)) {
            if (TrackService.sPaused) return new int[]{PluginApi.RESULT_ERROR, 4};
            action = TrackService.ACTION_LAP;
        } else {
            return new int[]{PluginApi.RESULT_UNSUPPORTED, 0};
        }
        try {
            ctx.startService(new Intent(ctx, TrackService.class).setAction(action));
            return new int[]{PluginApi.RESULT_OK, 0};
        } catch (Throwable t) {
            RawLogger.error(ctx, "PLUGIN_CONTROL", t);
            return new int[]{PluginApi.RESULT_ERROR, 6};
        }
    }
}
