package com.gpshp.tracker;

/**
 * v1.9.3 实验性功能「插件系统（BETA）」的协议常量与纯逻辑。
 *
 * 设计原则：
 *  · 插件是独立安装的第三方 App，不向本应用注入代码、不动态加载 dex；
 *  · 只能经由本应用的受控网关（Binder）调用极少量能力，不能读写轨迹文件或坐标；
 *  · 网关组件默认禁用（manifest android:enabled="false"），关闭插件系统时彻底禁用；
 *  · 插件系统总默认关闭，需要用户在「实验性功能」里手动开启并逐个授权插件。
 */
public final class PluginApi {
    private PluginApi() {}

    /** 网关协议版本（主版本；不兼容时拒绝）。 */
    public static final int API_VERSION = 1;

    /** 网关服务 action（插件绑定用）。 */
    public static final String GATEWAY_ACTION = "com.gpshp.tracker.action.PLUGIN_GATEWAY";
    /** 插件 App 用它做发现标记（插件清单里声明该 action）。 */
    public static final String PLUGIN_DISCOVER_ACTION = "com.gpshp.tracker.action.PLUGIN";
    /** Binder 接口描述符。 */
    public static final String GATEWAY_DESCRIPTOR = "com.gpshp.tracker.plugin.IGateway";

    /** Binder 事务号。 */
    public static final int TX_HANDSHAKE = 1;
    public static final int TX_REQUEST = 2;

    /** 能力位：读取状态摘要（不含坐标）。 */
    public static final int CAP_STATUS = 1;
    /** 能力位：控制已开始的记录（暂停 / 继续 / 计圈 / 停止）。 */
    public static final int CAP_CONTROL = 2;
    public static final int CAP_ALL = CAP_STATUS | CAP_CONTROL;

    /** 结果码。 */
    public static final int RESULT_OK = 0;
    public static final int RESULT_ERROR = 1;
    public static final int RESULT_DENIED = 2;
    public static final int RESULT_DISABLED = 3;
    public static final int RESULT_UNSUPPORTED = 4;
    public static final int RESULT_PERMISSION = 5;

    public static final String CMD_STATUS = "status";
    public static final String CMD_PAUSE = "pause";
    public static final String CMD_RESUME = "resume";
    public static final String CMD_STOP = "stop";
    public static final String CMD_LAP = "lap";

    private static final String[] COMMANDS = {CMD_STATUS, CMD_PAUSE, CMD_RESUME, CMD_STOP, CMD_LAP};

    public static String[] commands() {
        return COMMANDS.clone();
    }

    /** 命令 → 所需能力位；未知命令返回 0。 */
    public static int requiredCap(String cmd) {
        if (CMD_STATUS.equals(cmd)) return CAP_STATUS;
        if (CMD_PAUSE.equals(cmd) || CMD_RESUME.equals(cmd)
                || CMD_STOP.equals(cmd) || CMD_LAP.equals(cmd)) return CAP_CONTROL;
        return 0;
    }

    public static boolean isValidCommand(String cmd) {
        return requiredCap(cmd) != 0;
    }

    public static boolean isControlCommand(String cmd) {
        return requiredCap(cmd) == CAP_CONTROL;
    }

    /** 客户端主版本是否兼容。 */
    public static boolean isCompatibleVersion(int clientVersion) {
        return clientVersion == API_VERSION;
    }

    /** 只保留已定义的能力位。 */
    public static int sanitizeCaps(int caps) {
        return caps & CAP_ALL;
    }

    /** 能力位 → 中文说明。 */
    public static String capsSummary(int caps) {
        int c = sanitizeCaps(caps);
        if (c == 0) return "无";
        StringBuilder sb = new StringBuilder();
        if ((c & CAP_STATUS) != 0) sb.append("读取状态摘要");
        if ((c & CAP_CONTROL) != 0) {
            if (sb.length() > 0) sb.append(" + ");
            sb.append("控制已开始的记录");
        }
        return sb.toString();
    }

    public static String resultName(int code) {
        switch (code) {
            case RESULT_OK: return "成功";
            case RESULT_ERROR: return "失败";
            case RESULT_DENIED: return "未授权";
            case RESULT_DISABLED: return "插件系统未开启";
            case RESULT_UNSUPPORTED: return "不支持的命令";
            case RESULT_PERMISSION: return "缺少应用权限";
            default: return "未知";
        }
    }

    /** 校验 Android 包名：非空、只含字母数字下划线和点、不以点开头 / 结尾、至少两段。 */
    public static boolean isValidPackageName(String pkg) {
        if (pkg == null) return false;
        int n = pkg.length();
        if (n < 3 || n > 128) return false;
        if (pkg.charAt(0) == '.' || pkg.charAt(n - 1) == '.') return false;
        int dots = 0;
        boolean lastDot = true;
        for (int i = 0; i < n; i++) {
            char ch = pkg.charAt(i);
            if (ch == '.') {
                if (lastDot) return false;
                lastDot = true;
                dots++;
            } else if ((ch >= 'a' && ch <= 'z') || (ch >= 'A' && ch <= 'Z')
                    || (ch >= '0' && ch <= '9') || ch == '_') {
                lastDot = false;
            } else {
                return false;
            }
        }
        return dots >= 1;
    }
}
