package com.gpshp.tracker;

import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;

/**
 * v1.9.5 调试工具（实验性功能 · 插件系统内置 JSON 插件「调试工具」）的纯文本报告。
 *
 * 只做格式化，不读取任何系统/网络/文件数据：所有底层采集信息由 DebugToolActivity 从
 * TrackService / SensorHub / 插件设置 / 系统服务读取后填入 {@link Data}。
 * 纯 Java，无 Android 依赖，便于 JVM 单元测试。
 */
public final class DebugReport {
    private DebugReport() {}

    /** 调试窗口一次刷新使用的全部底层数据快照。 */
    public static final class Data {
        public long nowMs;

        // 应用 / 设备
        public String appVersion = "";
        public String deviceInfo = "";
        public int windowRefreshMs = 1000;

        // GNSS / 定位
        public boolean hasFix;
        public long fixAgeMs = -1;
        public boolean fixCached;
        public double lat, lon, alt, elevGain;
        public float accuracy, speed, bearing, pressure;
        public String provider = "", constellation = "", altSource = "";
        public int gpsSats, beidouSats, glonassSats, galileoSats;

        // 记录 / 运动
        public boolean serviceSensors;
        public boolean running, paused, autoPaused;
        public String workout = "", fileName = "";
        public String stepSource = "";
        public int points, hr, avgHr, maxHr, cadence, avgCadence, lapCount, jumps, steps;
        public long movingS;
        public double distM, kcal;

        // 心率设备
        public String hrState = "", hrDevice = "";
        public int hrRssi;

        // 传感器
        public String sensorStatus = "";
        public Map<Integer, String> sensorValues;
        public Map<Integer, String> sensorNames;

        // 系统 / 权限
        public int batteryPct = -1;
        public boolean charging;
        public boolean gpsEnabled;
        public String bluetooth = "";
        public boolean screenOn;
        public String permissions = "";
        public String storage = "";

        // 实验性功能 / 插件
        public boolean experimentalOn, pluginSystemOn;
        public int pluginGrants, jsonPlugins;

        // 原样日志末尾
        public String logTail = "";
    }

    static String txt(String s) {
        return s == null || s.trim().isEmpty() ? "—" : s.trim();
    }

    /** 把方位角归一化到 0–359（NaN / 无穷回退 0）。 */
    public static int normBearing(float b) {
        if (Float.isNaN(b) || Float.isInfinite(b)) return 0;
        int v = Math.round(b);
        return ((v % 360) + 360) % 360;
    }

    /** 距上次定位多久。 */
    public static String ageLabel(long ms) {
        if (ms < 0) return "—";
        if (ms < 1000) return "刚刚";
        if (ms < 60000) return String.format(Locale.US, "%.1f s 前", ms / 1000.0);
        if (ms < 3600000) {
            return String.format(Locale.US, "%d 分 %d 秒前", ms / 60000, (ms % 60000) / 1000);
        }
        return String.format(Locale.US, "%.1f 小时前", ms / 3600000.0);
    }

    public static String altSourceLabel(String s) {
        if ("BAROMETER".equals(s)) return "气压计";
        if ("GNSS".equals(s)) return "GPS / 北斗海拔";
        if (s == null || s.isEmpty() || "NONE".equals(s)) return "无";
        return s;
    }

    public static String durationLabel(long seconds) {
        if (seconds < 0) seconds = 0;
        long h = seconds / 3600, m = (seconds % 3600) / 60, s = seconds % 60;
        return String.format(Locale.US, "%02d:%02d:%02d", h, m, s);
    }

    public static String distanceLabel(double meters) {
        if (meters < 0 || Double.isNaN(meters) || Double.isInfinite(meters)) return "—";
        if (meters < 1000.0) return String.format(Locale.US, "%.0f m", meters);
        return String.format(Locale.US, "%.2f km", meters / 1000.0);
    }

    /** 取文本末尾 maxLines 行；超长行截断到 maxLineLen（含省略号）。 */
    public static String tailLines(String text, int maxLines, int maxLineLen) {
        if (text == null || maxLines <= 0) return "";
        int maxLen = Math.max(1, maxLineLen);
        String[] raw = text.replace("\r", "").split("\n", -1);
        int end = raw.length;
        while (end > 0 && raw[end - 1].trim().isEmpty()) end--;
        int start = Math.max(0, end - maxLines);
        StringBuilder sb = new StringBuilder();
        for (int i = start; i < end; i++) {
            String line = raw[i];
            if (line.length() > maxLen) {
                line = line.substring(0, maxLen - 1) + "…";
            }
            if (sb.length() > 0) sb.append('\n');
            sb.append(line);
        }
        return sb.toString();
    }

    /** Android Sensor 类型名（常见类型，未知返回 TYPE_n）。 */
    public static String sensorTypeName(int type) {
        switch (type) {
            case 1: return "ACCELEROMETER";
            case 2: return "MAGNETIC_FIELD";
            case 3: return "ORIENTATION";
            case 4: return "GYROSCOPE";
            case 5: return "LIGHT";
            case 6: return "PRESSURE";
            case 7: return "TEMPERATURE";
            case 8: return "PROXIMITY";
            case 9: return "GRAVITY";
            case 10: return "LINEAR_ACCELERATION";
            case 11: return "ROTATION_VECTOR";
            case 12: return "RELATIVE_HUMIDITY";
            case 13: return "AMBIENT_TEMPERATURE";
            case 14: return "MAGNETIC_FIELD_UNCALIBRATED";
            case 15: return "GAME_ROTATION_VECTOR";
            case 16: return "GYROSCOPE_UNCALIBRATED";
            case 17: return "SIGNIFICANT_MOTION";
            case 18: return "STEP_DETECTOR";
            case 19: return "STEP_COUNTER";
            case 20: return "GEOMAGNETIC_ROTATION_VECTOR";
            case 21: return "HEART_RATE";
            case 22: return "POSE_6DOF";
            case 23: return "STATIONARY_DETECT";
            case 24: return "MOTION_DETECT";
            case 25: return "HEART_BEAT";
            case 26: return "LOW_LATENCY_OFFBODY_DETECT";
            case 27: return "ACCELEROMETER_UNCALIBRATED";
            default: return "TYPE_" + type;
        }
    }

    /** 将 SensorHub 最新原始读数格式化为多行（按传感器类型升序）。 */
    public static String sensorValuesText(Map<Integer, String> values, Map<Integer, String> names) {
        if (values == null || values.isEmpty()) return "（暂无传感器读数）";
        TreeMap<Integer, String> sorted = new TreeMap<>(values);
        StringBuilder sb = new StringBuilder();
        for (Map.Entry<Integer, String> e : sorted.entrySet()) {
            int type = e.getKey() == null ? -1 : e.getKey();
            String val = e.getValue() == null ? "" : e.getValue();
            String name = names == null ? null : names.get(type);
            if (sb.length() > 0) sb.append('\n');
            sb.append("  ").append(sensorTypeName(type)).append('(').append(type).append(") = ")
                    .append(val);
            if (name != null && !name.trim().isEmpty()) {
                sb.append(" @").append(name.trim());
            }
        }
        return sb.toString();
    }

    /** 生成完整调试报告文本（固定分区顺序）。 */
    public static String build(Data d) {
        if (d == null) return "";
        StringBuilder sb = new StringBuilder();
        long t = d.nowMs > 0 ? d.nowMs : System.currentTimeMillis();
        SimpleDateFormat df = new SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US);

        sb.append("时间 ").append(df.format(new Date(t)))
                .append(" · 刷新 ").append(Math.max(0, d.windowRefreshMs)).append(" ms\n");
        sb.append("版本 ").append(txt(d.appVersion))
                .append(" · 设备 ").append(txt(d.deviceInfo)).append('\n');

        // ---------- 定位 GNSS ----------
        sb.append("\n── 定位 GNSS ──\n");
        if (d.hasFix) {
            String state;
            if (d.fixCached) state = "未记录中 · 上次缓存定位";
            else if (d.running && d.paused) state = "已暂停 · 保留上次定位";
            else if (d.running) state = "已定位";
            else state = "上次定位";
            if (d.fixAgeMs >= 0) state += " · " + ageLabel(d.fixAgeMs);
            sb.append("状态 ").append(state).append('\n');
            sb.append(String.format(Locale.US, "坐标 %.6f, %.6f\n", d.lat, d.lon));
            sb.append(String.format(Locale.US, "海拔 %.1f m（%s）· 累计爬升 %.1f m\n",
                    d.alt, altSourceLabel(d.altSource), d.elevGain));
            String acc = d.accuracy > 0 ? String.format(Locale.US, "±%.1f m", d.accuracy) : "—";
            sb.append(String.format(Locale.US, "精度 %s · 速度 %.2f m/s（%.1f km/h）· 航向 %d°\n",
                    acc, d.speed, d.speed * 3.6, normBearing(d.bearing)));
            sb.append("提供方 ").append(txt(d.provider))
                    .append(" · 星座 ").append(txt(d.constellation)).append('\n');
            sb.append(String.format(Locale.US,
                    "卫星 GPS %d · 北斗 %d · GLONASS %d · Galileo %d\n",
                    d.gpsSats, d.beidouSats, d.glonassSats, d.galileoSats));
            if (d.pressure > 0) {
                sb.append(String.format(Locale.US, "气压 %.2f hPa\n", d.pressure));
            } else {
                sb.append("气压 —\n");
            }
        } else {
            sb.append(d.running
                    ? "状态 记录中 · 暂无定位（等待 GNSS 首次定位）\n"
                    : "状态 无定位（未开始记录）\n");
            sb.append("坐标 —\n");
        }

        // ---------- 记录 / 运动 ----------
        sb.append("\n── 记录 / 运动 ──\n");
        String svc;
        if (d.paused) svc = "已暂停（不采点）";
        else if (d.running) svc = "记录中";
        else svc = "未运行（未开始记录）";
        sb.append("服务 ").append(svc)
                .append(" · 自动暂停 ").append(d.autoPaused ? "是" : "否").append('\n');
        sb.append("运动 ").append(txt(d.workout))
                .append(" · 文件 ").append(txt(d.fileName)).append('\n');
        sb.append(String.format(Locale.US,
                "轨迹点 %d · 距离 %s · 运动用时 %s · 卡路里 %.1f kcal\n",
                d.points, distanceLabel(d.distM), durationLabel(d.movingS), d.kcal));
        String hr;
        if (d.hr > 0) {
            hr = String.format(Locale.US, "心率 %d（平均 %d / 最大 %d）bpm",
                    d.hr, d.avgHr, d.maxHr);
        } else if (d.avgHr > 0 || d.maxHr > 0) {
            hr = String.format(Locale.US, "心率 —（平均 %d / 最大 %d）", d.avgHr, d.maxHr);
        } else {
            hr = "心率 —";
        }
        String dev = txt(d.hrDevice);
        String state = txt(d.hrState);
        if (!"—".equals(state)) dev += " · " + state;
        if (d.hrRssi != 0) dev += " · RSSI " + d.hrRssi + " dBm";
        sb.append(hr).append(" · 设备 ").append(dev).append('\n');
        sb.append(String.format(Locale.US,
                "步数 %d（%s）· 步频 %d / 平均 %d · 跳绳 %d · 计圈 %d\n",
                d.steps, txt(d.stepSource),
                d.cadence, d.avgCadence, d.jumps, d.lapCount));

        // ---------- 传感器 ----------
        sb.append("\n── 传感器 ──\n");
        sb.append("数据源 ").append(d.serviceSensors
                ? "记录服务 SensorHub" : "独立预览 SensorHub（未记录）").append('\n');
        if (d.sensorStatus != null && !d.sensorStatus.trim().isEmpty()) {
            sb.append(d.sensorStatus.trim()).append('\n');
        }
        sb.append("原始最新值：\n");
        sb.append(sensorValuesText(d.sensorValues, d.sensorNames)).append('\n');

        // ---------- 系统 / 权限 ----------
        sb.append("\n── 系统 / 权限 ──\n");
        sb.append("电量 ").append(d.batteryPct >= 0 ? d.batteryPct + "%" : "—")
                .append(" · ").append(d.charging ? "充电中" : "未充电")
                .append(" · 屏幕 ").append(d.screenOn ? "点亮" : "熄灭")
                .append(" · 定位开关 ").append(d.gpsEnabled ? "开" : "关")
                .append(" · 蓝牙 ").append(txt(d.bluetooth)).append('\n');
        sb.append("权限 ").append(txt(d.permissions)).append('\n');
        sb.append("存储 ").append(txt(d.storage)).append('\n');

        // ---------- 实验 / 插件 ----------
        sb.append("\n── 实验性 / 插件 ──\n");
        sb.append("实验性功能 ").append(d.experimentalOn ? "已开启" : "已关闭")
                .append(" · 插件系统 ").append(d.pluginSystemOn ? "已开启" : "已关闭")
                .append("（授权 ").append(d.pluginGrants)
                .append(" 个 · JSON 插件 ").append(d.jsonPlugins).append(" 个）\n");
        sb.append("调试窗口 刷新 ").append(Math.max(0, d.windowRefreshMs)).append(" ms\n");

        // ---------- 日志 ----------
        sb.append("\n── 最近原样日志（末尾）──\n");
        String tail = d.logTail == null ? "" : d.logTail.trim();
        sb.append(tail.isEmpty() ? "（暂无日志）" : tail).append('\n');
        return sb.toString();
    }
}
