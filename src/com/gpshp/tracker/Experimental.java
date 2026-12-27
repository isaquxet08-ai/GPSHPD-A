package com.gpshp.tracker;

import android.content.Context;
import android.content.SharedPreferences;

/**
 * v1.9.2 实验性功能（BETA）注册表。
 *
 * 约定（类似系统「开发者选项」）：
 *  · 不确定、不稳定的功能统一放进这里，不混进主界面正式功能；
 *  · 总开关默认关闭，开启后主界面功能栏才出现「实验性功能」入口；
 *  · 每个实验默认关闭，需要用户手动开启，离开页面 / 切后台即停止；
 *  · 这些功能只在应用内部使用，不对外部应用或设备开放任何 API / 接口。
 *
 * 以后新增 BETA 功能：往 MODULES 里加一项，并在主界面容器中渲染对应区块即可。
 */
public final class Experimental {
    private Experimental() {}

    /** 与 MainActivity.PREF 保持一致（gpshp_state）。 */
    public static final String PREF_NAME = "gpshp_state";
    /** 总开关偏好键：默认 false。 */
    public static final String PREF_MASTER = "experimental_enabled";

    public static final String BADGE = "BETA";

    public static final String ID_NEARBY = "nearby";
    public static final String ID_PLUGIN = "plugin";
    /** v1.9.11 额外内容扩展（DEX）：可执行任意代码的扩展插件，需双层批准 + 逐插件授权。 */
    public static final String ID_EXT = "ext";
    /** v1.9.13 声明式规则引擎：JSON 声明条件→动作规则，不加载代码，安全。 */
    public static final String ID_RULES = "rules";
    /** v1.9.16 360° 卫星雷达：本机 GNSS/NMEA + 本地 TLE/SGP4 + 可选 Web SDR 节点。 */
    public static final String ID_SKY = "sky";
    /** v1.9.16 Intent 自动化出口：默认关闭，开启后响应本机 AUTO_* 广播。 */
    public static final String ID_AUTOMATION = "automation";

    /** 容器顶部风险提示。 */
    public static final String WARN_NOTE =
            "以下为实验性功能（BETA），可能不稳定，随时会调整或移除；每个功能都需要手动开启，离开本页即自动停止。";
    /** 内部使用声明：不对外开放 API。 */
    public static final String INTERNAL_ONLY_NOTE =
            "默认仅供本应用内部使用；仅当手动开启「Intent 自动化出口」时才响应本机受控广播，不向外部上传坐标或轨迹。";

    /** 一个实验性功能条目。 */
    public static final class Module {
        public final String id;
        public final String title;
        public final String summary;
        /** true = 仅当次会话有效，离开页面自动关闭且不持久化开关状态。 */
        public final boolean sessionOnly;
        /** 默认是否开启（约定全部为 false）。 */
        public final boolean defaultOn;

        Module(String id, String title, String summary, boolean sessionOnly, boolean defaultOn) {
            this.id = id;
            this.title = title;
            this.summary = summary;
            this.sessionOnly = sessionOnly;
            this.defaultOn = defaultOn;
        }
    }

    private static final Module[] MODULES = {
            new Module(ID_NEARBY, "向周围广播自己",
                    "通过蓝牙 BLE 广播昵称、最近位置、运动状态与范围半径（默认 50 米）；附近同样打开本页的 GPSHP 设备会在地图上以彩色箭头 + 名字显示。",
                    true, false),
            // 插件系统需要在使用插件期间保持开启（不随离开页面停止），因此 sessionOnly=false；
            // 仍然默认关闭，且关闭时网关组件禁用、API 完全不可用。
            new Module(ID_PLUGIN, "插件系统",
                    "允许已授权的第三方 App 通过受控网关读取记录状态摘要（不含坐标），并控制已开始的记录（暂停 / 继续 / 计圈 / 停止）；同时启用 JSON 声明式插件（默认内置「调试工具」，可弹出可移动调试浮窗，可加载其他 JSON 插件，不加载代码）。默认关闭；关闭时网关组件禁用、所有插件停用，API 完全不可用；插件不能启动新记录、不能读取轨迹或坐标。",
                    false, false),
            // v1.9.11 额外内容扩展（DEX）：可执行任意代码，门槛最高，风险自负。
            new Module(ID_EXT, "额外内容扩展（DEX）",
                    "允许加载 .dex 字节码扩展插件（可执行任意代码，能力远大于 JSON 声明式插件）。需依次开启「可额外扩展插件批准」与「额外内容插件执行命令批准」两层开关，并逐插件授权（绑定 .dex 内容指纹，内容改了自动失效）。默认关闭；扩展插件不受官方可控，存在数据丢失 / 隐私泄露 / 轨迹被篡改等风险，风险由安装者自负。",
                    false, false),
            // v1.9.13 声明式规则引擎：JSON 声明条件→动作，不加载代码，安全。
            new Module(ID_RULES, "声明式规则引擎",
                    "JSON 声明「条件→动作」规则（如距离每 1000 米自动计圈、速度低于 0.5 m/s 自动暂停）。规则文件放 GPSHP/BETA/plugins/rules/*.json，不加载代码、不执行任意指令，安全。默认关闭；开启后记录中自动评估规则并触发动作（lap/pause/mark 等）。",
                    false, false),
            // v1.9.16 360° 卫星雷达：三源同屏，Web SDR 由用户自行配置，默认关闭。
            new Module(ID_SKY, "360° 卫星雷达（Web SDR / TLE）",
                    "360° 极坐标雷达图，绿点标注卫星，点选查看方位、仰角、信噪比与星座。用手机实时经纬度 + 姿态传感器（手机仰角与方位）计算头顶视场内的卫星；三源叠加：本机 GNSS/NMEA 实测、本地 TLE + SGP4 轨道推算（可从 CelesTrak 免费拉取或手动导入 .tle 离线使用）、用户自行配置的 Web SDR 前端 API（支持 KiwiSDR /status 与自定义 JSON/文本卫星端点）。手机无 SDR 射频前端，公开 Web SDR 不提供 GPS L1 解调流；节点仅读取不上传本机数据。默认关闭。",
                    false, false),
            // v1.9.16 Intent 自动化出口：默认关闭。
            new Module(ID_AUTOMATION, "Intent 自动化出口",
                    "开启后允许本机自动化工具（如 am broadcast / MacroDroid）通过 AUTO_START / AUTO_PAUSE / AUTO_RESUME / AUTO_STOP / AUTO_LAP / AUTO_MARK / AUTO_LOAD_ARCHIVE 广播控制记录；受 com.gpshp.tracker.permission.CONTROL 保护，不回传坐标或轨迹。默认关闭。",
                    false, false)
    };

    public static Module[] modules() {
        return MODULES.clone();
    }

    public static int moduleCount() {
        return MODULES.length;
    }

    public static Module find(String id) {
        if (id == null) return null;
        for (Module m : MODULES) {
            if (m.id.equals(id)) return m;
        }
        return null;
    }

    public static boolean isKnown(String id) {
        return find(id) != null;
    }

    /** 总开关（默认关闭）。 */
    public static boolean masterEnabled(Context ctx) {
        if (ctx == null) return false;
        SharedPreferences sp = ctx.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE);
        return sp.getBoolean(PREF_MASTER, false);
    }

    /**
     * v1.9.13 单个模块开关（默认关闭）。
     * 总开关关闭时所有模块开关都视为关闭。
     * 偏好键：{@code module_<id>}。
     */
    public static boolean isEnabled(Context ctx, String moduleId) {
        if (ctx == null || moduleId == null) return false;
        if (!masterEnabled(ctx)) return false;
        SharedPreferences sp = ctx.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE);
        return sp.getBoolean("module_" + moduleId, false);
    }

    /** 设置单个模块开关。 */
    public static void setEnabled(Context ctx, String moduleId, boolean on) {
        if (ctx == null || moduleId == null) return;
        SharedPreferences sp = ctx.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE);
        sp.edit().putBoolean("module_" + moduleId, on).apply();
    }

    /** 「更多功能」里总开关的显示文案。 */
    public static String masterSwitchLabel(boolean enabled) {
        return enabled
                ? "实验性功能（BETA）：已开启（主界面显示入口，点击关闭）"
                : "实验性功能（BETA）：已关闭（点击开启，主界面出现入口）";
    }

    public static String panelTitle() {
        return "实验性功能（" + BADGE + "）";
    }

    public static String moduleHeader(Module m) {
        return m == null ? "" : (m.title + " · " + BADGE);
    }
}
