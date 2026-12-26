package com.gpshp.tracker;

import android.content.Context;
import android.content.SharedPreferences;

/**
 * v1.9.11 扩展插件（DEX）双层批准开关。
 *
 * 这是 JSON 声明式插件之上的额外门槛，专门放行「能执行代码的扩展插件」：
 *
 *   层1 实验性功能总开关        {@link Experimental#masterEnabled}
 *   层2 插件系统开关            {@link PluginTrust#isSystemEnabled}
 *   层3 可额外扩展插件批准      {@link #PREF_EXT_PLUGIN}（本类）
 *   层4 额外内容插件执行命令批准 {@link #PREF_EXT_EXEC}（本类）
 *   层5 逐插件授权 + .dex 内容指纹绑定（ExtLoader / ExtGrant）
 *
 * 层3、层4 默认关闭，必须用户在 BETA 页面手动开启。层4 从关→开且层3已开时，
 * 宿主弹出风险警告（{@link #WARN_BODY}），用户确认后才真正写入。
 *
 * 联动：层1/层2 任一关闭时，层3、层4 强制关闭（{@link #syncState}）。
 */
public final class ExtApproval {
    private ExtApproval() {}

    /** 层3：可额外扩展插件批准（默认 false）。 */
    public static final String PREF_EXT_PLUGIN = "ext_plugin_approved";
    /** 层4：额外内容插件执行命令批准（默认 false）。 */
    public static final String PREF_EXT_EXEC = "ext_exec_approved";

    // ===================== 纯逻辑：警告文案 =====================

    public static final String WARN_TITLE = "额外内容扩展 · 风险警告";
    public static final String WARN_BODY =
            "你即将开启「额外内容插件执行命令批准」。\n\n"
                    + "扩展插件为 .dex 字节码，可执行任意代码。本应用无法控制其行为，"
                    + "存在数据丢失、隐私泄露、轨迹被篡改等风险。\n\n"
                    + "如因安装或运行扩展插件导致任何损失，本应用概不负责。\n\n"
                    + "仅在你信任插件来源时继续。";
    public static final String WARN_CONFIRM = "我已知晓风险，继续开启";
    public static final String WARN_CANCEL = "取消";

    // ===================== 纯逻辑：判定 =====================

    /** 层3 是否开启。 */
    public static boolean isPluginApproved(Context ctx) {
        if (ctx == null) return false;
        return ctx.getSharedPreferences(Experimental.PREF_NAME, Context.MODE_PRIVATE)
                .getBoolean(PREF_EXT_PLUGIN, false);
    }

    /** 层4 是否开启。 */
    public static boolean isExecApproved(Context ctx) {
        if (ctx == null) return false;
        return ctx.getSharedPreferences(Experimental.PREF_NAME, Context.MODE_PRIVATE)
                .getBoolean(PREF_EXT_EXEC, false);
    }

    /** 层3 + 层4 是否都开。 */
    public static boolean isExtEnabled(Context ctx) {
        return isPluginApproved(ctx) && isExecApproved(ctx);
    }

    /**
     * 扩展功能是否真正可用：层1 + 层2 + 层3 + 层4 全开。
     */
    public static boolean isSystemReady(Context ctx) {
        if (ctx == null) return false;
        return PluginTrust.isSystemEnabled(ctx) && isExtEnabled(ctx);
    }

    // ===================== 纯逻辑：开启判定（可单测） =====================

    /**
     * 判断「层4 从关→开 且 层3 已开」是否需要弹警告。
     * 纯逻辑版：传入当前层3、层4 旧值、目标值。
     *
     * @param pluginApproved 当前层3状态
     * @param execPrev       层4旧值
     * @param execTarget     层4目标值
     * @return true 表示需要弹警告
     */
    public static boolean needWarn(boolean pluginApproved, boolean execPrev, boolean execTarget) {
        // 只在「真正从关→开 且 层3已开」时警告
        return pluginApproved && !execPrev && execTarget;
    }

    // ===================== Android 侧：写入 =====================

    /**
     * 设置层3。层1/层2 未开时不允许开启（写入被钳为 false）。
     * 层3 关闭时，层4 联动关闭。
     */
    public static void setPluginApproved(Context ctx, boolean on) {
        if (ctx == null) return;
        boolean allowed = on && PluginTrust.isSystemEnabled(ctx);
        ctx.getSharedPreferences(Experimental.PREF_NAME, Context.MODE_PRIVATE)
                .edit().putBoolean(PREF_EXT_PLUGIN, allowed).apply();
        if (!allowed) setExecApproved(ctx, false);
        RawLogger.write(ctx, "EVENT", "EXT_PLUGIN_APPROVED|on=" + allowed);
    }

    /**
     * 设置层4。层3 未开时不允许开启。
     *
     * @return true 表示本次开启需要弹警告（层4 从关→开 且 层3 已开）。
     *         调用方应在收到 true 时弹警告，用户确认后才真正生效；
     *         用户取消则应调 setExecApproved(ctx,false) 回滚。
     *         注意：本方法已经写入，调用方需在用户取消时回滚。
     */
    public static boolean setExecApproved(Context ctx, boolean on) {
        if (ctx == null) return false;
        boolean prev = isExecApproved(ctx);
        boolean pluginOn = isPluginApproved(ctx);
        boolean allowed = on && pluginOn;
        ctx.getSharedPreferences(Experimental.PREF_NAME, Context.MODE_PRIVATE)
                .edit().putBoolean(PREF_EXT_EXEC, allowed).apply();
        RawLogger.write(ctx, "EVENT", "EXT_EXEC_APPROVED|on=" + allowed);
        return needWarn(pluginOn, prev, allowed);
    }

    // ===================== Android 侧：联动同步 =====================

    /**
     * 应用启动 / 上层开关变化时同步：层1/层2 未开时，层3、层4 强制关闭。
     * 由 MainActivity / PluginTrust.syncState 调用。
     */
    public static void syncState(Context ctx) {
        if (ctx == null) return;
        if (!PluginTrust.isSystemEnabled(ctx)) {
            SharedPreferences sp = ctx.getSharedPreferences(Experimental.PREF_NAME, Context.MODE_PRIVATE);
            if (sp.getBoolean(PREF_EXT_PLUGIN, false) || sp.getBoolean(PREF_EXT_EXEC, false)) {
                sp.edit().putBoolean(PREF_EXT_PLUGIN, false)
                        .putBoolean(PREF_EXT_EXEC, false).apply();
                RawLogger.write(ctx, "EVENT", "EXT_SYNC|forced_off");
            }
        }
    }

    /** 层3 开关显示文案。 */
    public static String pluginApprovedLabel(boolean on) {
        return on ? "可额外扩展插件批准：已开启（点击关闭）"
                : "可额外扩展插件批准：已关闭（点击开启）";
    }

    /** 层4 开关显示文案。 */
    public static String execApprovedLabel(boolean on) {
        return on ? "额外内容插件执行命令批准：已开启（点击关闭）"
                : "额外内容插件执行命令批准：已关闭（点击开启）";
    }
}
