package com.gpshp.tracker;

import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

/**
 * v1.9.0 面向普通用户的功能辅助：OEM 后台保活指引、新手引导文案、分享摘要、记录文件名规范化。
 * 全部为纯静态函数，不依赖 Android 界面，便于单元测试。
 */
public class PublicSupport {
    public static final int ONBOARDING_STEPS = 4;

    private PublicSupport() { }

    /** 把 Build.MANUFACTURER 归一成用户看得懂的厂商名。 */
    public static String oemName(String manufacturer) {
        String m = manufacturer == null ? "" : manufacturer.toLowerCase(Locale.US);
        if (m.contains("xiaomi") || m.contains("redmi") || m.contains("poco")) return "小米 / 红米";
        if (m.contains("huawei")) return "华为";
        if (m.contains("honor")) return "荣耀";
        if (m.contains("oppo") || m.contains("realme") || m.contains("oneplus")) return "OPPO / 一加 / realme";
        if (m.contains("vivo") || m.contains("iqoo")) return "vivo / iQOO";
        if (m.contains("meizu")) return "魅族";
        if (m.contains("samsung")) return "三星";
        if (m.contains("lenovo") || m.contains("motorola")) return "联想 / 摩托罗拉";
        return "通用 Android";
    }

    /**
     * 按厂商给出“允许后台运行”的路径提示，末尾附通用电池优化说明。
     * 只做文字指引，不自动跳转厂商私有设置页（各系统版本路径差异大，容易跳错）。
     */
    public static String oemKeepAliveHint(String manufacturer) {
        String m = manufacturer == null ? "" : manufacturer.toLowerCase(Locale.US);
        String specific;
        if (m.contains("xiaomi") || m.contains("redmi") || m.contains("poco")) {
            specific = "小米 / 红米（MIUI / HyperOS，含 Redmi Note 14 Pro）：\n"
                    + "① 设置 → 应用设置 → 应用管理 → GPSHP → 自启动打开、省电策略选「无限制」；\n"
                    + "② 同页「权限」→ 定位选「始终允许精确位置」、通知允许；\n"
                    + "③ 最近任务下拉 GPSHP 卡片加锁，关闭「超级省电」，避免锁屏断录。";
        } else if (m.contains("huawei")) {
            specific = "华为（EMUI / HarmonyOS）：设置 → 应用 → 应用启动管理 → GPSHP → 关闭自动管理，"
                    + "手动允许「自启动 / 关联启动 / 后台活动」。";
        } else if (m.contains("honor")) {
            specific = "荣耀（MagicOS）：设置 → 应用 → 应用启动管理 → GPSHP → 关闭自动管理，"
                    + "手动允许「自启动 / 关联启动 / 后台活动」。";
        } else if (m.contains("oppo") || m.contains("realme") || m.contains("oneplus")) {
            specific = "OPPO / 一加 / realme（ColorOS）：设置 → 应用 → 应用管理 → GPSHP → 耗电管理 → "
                    + "允许后台运行 / 允许自启动；最近任务里锁定 GPSHP。";
        } else if (m.contains("vivo") || m.contains("iqoo")) {
            specific = "vivo / iQOO（OriginOS / Funtouch）：设置 → 应用与权限 → 应用管理 → GPSHP → "
                    + "权限 → 后台运行（或电池 → 后台高耗电）允许；i管家 → 电池 → 后台高耗电。";
        } else if (m.contains("meizu")) {
            specific = "魅族（Flyme）：设置 → 应用管理 → GPSHP → 权限 → 后台管理 → 允许后台运行。";
        } else if (m.contains("samsung")) {
            specific = "三星（One UI）：设置 → 电池与设备维护 → 电池 → 后台使用限制 → 从不休眠的应用 → 添加 GPSHP。";
        } else if (m.contains("lenovo") || m.contains("motorola")) {
            specific = "联想 / 摩托罗拉：设置 → 电池 → 电池优化（或应用省电）→ GPSHP → 不优化 / 允许后台运行。";
        } else {
            specific = "在系统设置 → 电池 → 电池优化（或省电管理）中找到 GPSHP，选择「不优化 / 允许后台运行」。";
        }
        return specific + "\n\n通用步骤：电池优化白名单 + 后台定位「始终允许」+ 通知权限，三项齐了锁屏记录才稳。";
    }

    public static String onboardingTitle(int step) {
        if (step <= 0) return "欢迎使用 GPSHP";
        if (step == 1) return "第一步：权限都用在哪";
        if (step == 2) return "第二步：让后台记录不被系统杀掉";
        return "第三步：离线与隐私";
    }

    public static String onboardingText(int step) {
        if (step <= 0) {
            return "GPSHP 是一款纯离线的轨迹与运动记录工具：GPS / 北斗画红线轨迹，支持离线底图、"
                    + "跑步 / 快走 / 越野跑 / 跳绳、BLE 心率设备，以及 GPX / KML / CSV 导出。\n\n"
                    + "接下来两步只需看约 30 秒，之后随时可在「更多功能 → 新手引导与隐私」重看。";
        }
        if (step == 1) {
            return "· 位置：记录轨迹必须；想锁屏后继续记，请选「始终允许」。\n"
                    + "· 存储：保存 .data 轨迹、离线瓦片、活动图与日志。Android 11+ 可授权「管理所有文件」，也可只授权 GPSHP 文件夹。\n"
                    + "· 通知：显示正在记录的前台通知（Android 13+ 需允许通知）。\n"
                    + "· 蓝牙：仅在扫描 / 连接心率手环、心率带时使用。\n"
                    + "· 身体传感器 / 活动识别：读取心率、计步、步频。\n\n"
                    + "除这些外不申请通讯录、短信、相机等权限。";
        }
        if (step == 2) {
            return "国产系统省电策略较激进，锁屏后可能掐掉定位。推荐做三件事：\n"
                    + "1. 把 GPSHP 加入电池优化白名单（下面按钮可直接打开）；\n"
                    + "2. 在系统设置里给 GPSHP 后台定位「始终允许」；\n"
                    + "3. 按本机厂商路径打开自启动 / 后台运行。\n\n"
                    + oemKeepAliveHint(android.os.Build.MANUFACTURER);
        }
        return "· 所有轨迹、心率、设置都只保存在这台手机上：不上传、不需要账号、不接广告 SDK。\n"
                + "· 地图瓦片下载与照片分享由你主动触发，除此之外应用不联网。\n"
                + "· 换机前请用「更多功能 → 备份与恢复」手动导出备份包；数据不会自动上云。\n"
                + "· 想了解任何功能，可在「更多功能 → 新手引导与隐私」重看。\n\n"
                + "点下面的按钮就可以开始使用了。";
    }

    /** 生成可直接发微信 / 朋友圈的纯文字运动摘要（不包含经纬度等位置细节）。 */
    public static String shareSummary(GpshpData d) {
        if (d == null) return "GPSHP 运动记录";
        String type = Workout.normalizeType(d.workoutType);
        String when = d.lastSaveTime != null && !d.lastSaveTime.isEmpty() ? d.lastSaveTime
                : (d.startTime != null && !d.startTime.isEmpty() ? d.startTime : GpshpData.nowString());
        double dist = d.totalDistanceMeters();
        long dur = d.durationSeconds();
        long moving = d.movingSeconds > 0 ? d.movingSeconds : dur;
        int avgHr = d.avgHr(), maxHr = d.maxHr();
        double kcal = d.calories();
        StringBuilder sb = new StringBuilder();
        sb.append("GPSHP 运动记录\n");
        sb.append(Workout.label(type)).append(" · ").append(when).append('\n');
        if (Workout.isJump(type)) {
            sb.append("跳绳 ").append(d.jumps).append(" 次 · 用时 ").append(Workout.formatHms(moving));
            if (moving > 0 && d.jumps > 0) {
                sb.append(" · 平均频次 ").append(Math.round(d.jumps * 60.0 / moving)).append(" 次/分");
            }
            sb.append('\n');
        } else {
            sb.append("距离 ").append(Workout.distanceText(dist))
                    .append(" · 用时 ").append(Workout.formatHms(dur));
            if (Workout.isWorkout(type) && moving > 0) {
                sb.append(" · 运动用时 ").append(Workout.formatHms(moving));
            }
            sb.append('\n');
            if (Workout.isCycling(type)) {
                sb.append("平均速度 ").append(Workout.speedKmhText(moving > 0 ? dist / moving : 0)).append(" km/h\n");
            } else {
                sb.append("平均配速 ").append(Workout.paceText(Workout.avgPaceSecPerKm(moving, dist))).append("/km\n");
            }
        }
        if (avgHr > 0 || maxHr > 0) {
            sb.append("心率 平均 ").append(avgHr > 0 ? avgHr + " bpm" : "--")
                    .append(" / 最大 ").append(maxHr > 0 ? maxHr + " bpm" : "--").append('\n');
        }
        sb.append("卡路里 ").append(String.format(Locale.US, "%.0f", kcal)).append(" kcal");
        if (!Workout.isJump(type) && d.steps > 0) sb.append(" · 步数 ").append(d.steps);
        sb.append("\n— 来自 GPSHP 离线轨迹记录");
        return sb.toString();
    }

    /** 记录管理页里单条记录的概况行。 */
    public static String recordStatsLine(GpshpData d) {
        if (d == null || (!d.hasSession() && d.points.isEmpty())) return "无有效轨迹数据";
        String type = Workout.normalizeType(d.workoutType);
        long dur = d.durationSeconds();
        long moving = d.movingSeconds > 0 ? d.movingSeconds : dur;
        double dist = d.totalDistanceMeters();
        StringBuilder sb = new StringBuilder();
        sb.append(Workout.label(type));
        if (Workout.isJump(type)) {
            sb.append(" · ").append(d.jumps).append(" 次 · ").append(Workout.formatHms(moving));
        } else {
            sb.append(" · ").append(Workout.distanceText(dist))
                    .append(" · ").append(Workout.formatHms(dur))
                    .append(" · ").append(d.points.size()).append(" 点");
        }
        int avgHr = d.avgHr();
        if (avgHr > 0) sb.append(" · 均心率 ").append(avgHr).append(" bpm");
        String when = d.lastSaveTime != null && !d.lastSaveTime.isEmpty() ? d.lastSaveTime : d.startTime;
        if (when != null && !when.isEmpty()) sb.append('\n').append(when);
        return sb.toString();
    }

    /** 导入 GPX 后的默认 .data 文件名。 */
    public static String importFileName(long ms) {
        return "导入_" + new SimpleDateFormat("yyyyMMdd_HHmmss", Locale.CHINA).format(new Date(ms)) + ".data";
    }

    /** 备份包文件名。 */
    public static String backupFileName(long ms) {
        return "GPSHP_backup_" + new SimpleDateFormat("yyyyMMdd_HHmmss", Locale.CHINA).format(new Date(ms)) + ".zip";
    }

    /**
     * 规范化用户输入 / 导入的记录名：去掉路径分隔符与非法字符、控制长度、保证 .data 后缀。
     * 输入为空或全是非法字符时返回 fallback（同样经过规范化）；仍为空则返回 "GPSHP_record.data"。
     */
    public static String sanitizeDataFileName(String input, String fallback) {
        String s = cleanName(input);
        if (s.isEmpty()) s = cleanName(fallback);
        if (s.isEmpty()) return "GPSHP_record.data";
        return s;
    }

    private static String cleanName(String input) {
        if (input == null) return "";
        String s = input.trim();
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c < 32 || c == '/' || c == '\\' || c == ':' || c == '*' || c == '?'
                    || c == '"' || c == '<' || c == '>' || c == '|') {
                sb.append('_');
            } else {
                sb.append(c);
            }
        }
        s = sb.toString();
        while (s.startsWith(".")) s = s.substring(1);
        s = s.trim();
        if (s.toLowerCase(Locale.ROOT).endsWith(".data")) {
            s = s.substring(0, s.length() - 5).trim();
        }
        if (s.length() > 60) s = s.substring(0, 60).trim();
        if (s.isEmpty()) return "";
        return s + ".data";
    }
}
