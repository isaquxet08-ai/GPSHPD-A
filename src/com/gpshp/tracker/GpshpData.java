package com.gpshp.tracker;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.StringReader;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * GPSHP 自定义 .data 文件格式（UTF-8 文本，v1.0）
 *
 * HEADER|GPSHP|1.0|保存时间
 * ACCOUNT|账户名|账户ID
 * SESSION|会话ID|开始时间|最后保存时间|ACTIVE|STOPPED
 * NAV|GPS|BEIDOU|GLONASS|GALILEO|NETWORK
 * ALT|SOURCE=BAROMETER|GNSS|P0_HPA=1013.25
 * POINT|时间戳ms|纬度|经度|海拔m|精度m|速度m/s|provider|星座|GPS星数|北斗星数|气压hPa|高度来源
 * ...
 * v1.2 运动模式：新增 WORKOUT 行、LAP 行，POINT 行末尾追加 hr|cadence，FOOTER 末尾追加运动统计。
 * v1.3 跳绳：LAP 末尾追加 jumps，FOOTER 末尾追加 JUMPS；跳绳会话可没有 POINT 行（室内无 GNSS）。
 * FOOTER|POINTS=n|DISTANCE_M=x|DURATION_S=y|ELEV_GAIN_M=x|ELEV_LOSS_M=x|MAX_ALT_M=x|MIN_ALT_M=x
 *        |STEPS=n|STEP_SOURCE=...|START=t|END=t|WORKOUT=RUN|MOVING_S=x|CALORIES=x|AVG_HR=x|MAX_HR=x|AVG_CADENCE=x|JUMPS=x
 * v1.1/v1.0 向后兼容：旧版 11/13 字段 POINT 行照常解析；新增字段缺省为 0 / GNSS / FREE。
 */
public class GpshpData {
    public static final String FORMAT_VERSION = "1.3";
    public static final String COORD_SYSTEM = "WGS-84";

    public String accountName = "GPSHP 用户";
    public String accountId = "";
    public String sessionId = "";
    public String startTime = "";
    public String lastSaveTime = "";
    public String status = "ACTIVE";
    public String navSystems = "GPS|BEIDOU";
    public String altSource = "GNSS";
    public double p0Hpa = 1013.25;
    public int steps = 0;
    public String stepSource = "SENSOR";
    public final List<TrackPoint> points = new ArrayList<>();
    /** 全传感器原始读数汇总行（每 2 秒一条），与 .data 同文件保存。 */
    public final List<String> sensorRecords = new ArrayList<>();
    /** v1.9.13 扩展插件 / 规则引擎写入的标记点（不计入距离，只记录位置 + 时间 + 标签）。 */
    public final List<Waypoint> waypoints = new ArrayList<>();
    /** v1.9.13 扩展插件 / 规则引擎写入的自定义字段（key-value，导出时附加）。 */
    public final Map<String, String> fields = new LinkedHashMap<>();

    /** v1.2 运动模式设置与统计。 */
    public String workoutType = "FREE";
    public String goalType = "NONE";
    public double goalValue = 0;
    public double weightKg = 60;
    public boolean autoPause = false;
    public boolean voiceAnnounce = true;
    public long movingSeconds = 0;
    /** v1.3 跳绳累计次数（其它运动为 0）。 */
    public int jumps = 0;
    public final List<Lap> laps = new ArrayList<>();

    /** 计圈记录（自动每 1 km / 5 km / 400 m，或手动计圈）。 */
    public static class Lap {
        public int index;
        public long startMs;
        public long durationMs;
        public double distanceM;
        public int avgHr;
        public int cadence;
        /** v1.3：跳绳圈次数（其它运动为 0）。 */
        public int jumps;
        public String kind = "auto";
    }

    /** v1.9.13 标记点：扩展插件 markWaypoint 或规则引擎 mark 动作写入。 */
    public static class Waypoint {
        public long time;
        public double lat;
        public double lon;
        public double alt;
        public String tag = "";
        public String note = "";
    }

    public static String nowString() {
        return new SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.CHINA).format(new Date());
    }

    public static String todayString() {
        return new SimpleDateFormat("yyyyMMdd", Locale.CHINA).format(new Date());
    }

    /** 默认文件名按保存时间命名，包含年份。 */
    public static String defaultFileName(long timeMillis) {
        return "GPSHP_" + new SimpleDateFormat("yyyyMMdd_HHmmss", Locale.CHINA)
                .format(new Date(timeMillis)) + ".data";
    }

    public static String fileNameOf(String content) {
        GpshpData d = parse(content);
        if (!d.lastSaveTime.isEmpty()) {
            try {
                Date dt = new SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.CHINA).parse(d.lastSaveTime);
                if (dt != null) return defaultFileName(dt.getTime());
            } catch (Exception ignored) { }
        }
        return defaultFileName(System.currentTimeMillis());
    }

    public double totalDistanceMeters() {
        double sum = 0;
        for (int i = 1; i < points.size(); i++) {
            double d = TrackPoint.distanceMeters(points.get(i - 1), points.get(i));
            if (d < 200) sum += d; // 过滤漂移跳点
        }
        return sum;
    }

    public long durationSeconds() {
        if (points.size() < 2) {
            // 跳绳可在室内无 GNSS 完成：没有轨迹点时用保存的运动用时作为会话时长
            return movingSeconds > 0 ? movingSeconds : 0;
        }
        long diff = points.get(points.size() - 1).time - points.get(0).time;
        return diff > 0 ? diff / 1000 : 0;
    }

    /** 累计爬升（米）：2m 阈值去噪、>100m 单点突变视为异常不累计。 */
    public double altitudeGainMeters() { return altitudeDelta(true); }

    /** 累计下降（米）。 */
    public double altitudeLossMeters() { return altitudeDelta(false); }

    private double altitudeDelta(boolean gain) {
        double sum = 0;
        double prev = Double.NaN;
        for (TrackPoint p : points) {
            if (p == null || !Double.isFinite(p.alt)) continue;
            if (!Double.isNaN(prev)) {
                double d = p.alt - prev;
                if (Math.abs(d) > 2.0 && Math.abs(d) < 100.0) {
                    if (gain && d > 0) sum += d;
                    if (!gain && d < 0) sum -= d;
                }
            }
            prev = p.alt;
        }
        return sum;
    }

    public double maxAltitude() {
        double m = Double.NaN;
        for (TrackPoint p : points) {
            if (p != null && Double.isFinite(p.alt) && Math.abs(p.alt) < 10000) {
                m = Double.isNaN(m) ? p.alt : Math.max(m, p.alt);
            }
        }
        return Double.isNaN(m) ? 0 : m;
    }

    public double minAltitude() {
        double m = Double.NaN;
        for (TrackPoint p : points) {
            if (p != null && Double.isFinite(p.alt) && Math.abs(p.alt) < 10000) {
                m = Double.isNaN(m) ? p.alt : Math.min(m, p.alt);
            }
        }
        return Double.isNaN(m) ? 0 : m;
    }

    /** 运动用时（不含暂停 / 自动暂停）；旧版文件没有 MOVING_S 时回退到总时长。 */
    public long movingSeconds() {
        if (movingSeconds > 0) return movingSeconds;
        return durationSeconds();
    }

    public double calories() {
        if (Workout.isJump(workoutType)) {
            long sec = movingSeconds();
            if (jumps > 0) return Workout.jumpCalories(jumps, sec, weightKg);
        }
        return Workout.estimateCalories(workoutType, points, weightKg);
    }

    /** 跳绳平均频次（次/分）：按总次数与运动用时计算；无次数时回退到点的平均频次。 */
    public int avgJumpRate() {
        if (jumps > 0) return Workout.averageJumpRate(jumps, movingSeconds());
        return avgCadence();
    }

    /** 是否是有内容的跳绳会话（含室内无轨迹点、仅计数的情况）。 */
    public boolean hasJumpSession() {
        return Workout.isJump(workoutType) && (jumps > 0 || movingSeconds > 0);
    }

    /** 是否有可保存 / 可展示的会话内容：轨迹点非空，或跳绳会话已有次数/用时。 */
    public boolean hasSession() {
        return !points.isEmpty() || hasJumpSession();
    }

    /** FOOTER 中保存的平均 / 最大心率（无轨迹点的跳绳会话也能回读）。 */
    public int footerAvgHr = 0;
    public int footerMaxHr = 0;

    public int avgHr() {
        int v = Workout.avgHr(points);
        return v > 0 ? v : footerAvgHr;
    }

    public int maxHr() {
        int v = Workout.maxHr(points);
        return v > 0 ? v : footerMaxHr;
    }

    public int avgCadence() { return Workout.avgCadence(points); }

    public boolean hasAltitudeData() {
        for (TrackPoint p : points) {
            if (p != null && Double.isFinite(p.alt) && Math.abs(p.alt) < 10000) return true;
        }
        return false;
    }

    public StringBuilder toBuilder() {
        String saveTime = lastSaveTime.isEmpty() ? nowString() : lastSaveTime;
        StringBuilder sb = new StringBuilder();
        sb.append("# GPSHP DATA FORMAT v").append(FORMAT_VERSION).append('\n');
        sb.append("HEADER|GPSHP|").append(FORMAT_VERSION).append('|').append(saveTime).append('\n');
        sb.append("ACCOUNT|").append(esc(accountName)).append('|').append(esc(accountId)).append('\n');
        sb.append("SESSION|").append(esc(sessionId)).append('|').append(startTime)
                .append('|').append(saveTime).append('|').append(status).append('\n');
        sb.append("NAV|").append(navSystems).append('\n');
        sb.append("ALT|SOURCE=").append(altSource)
                .append("|P0_HPA=").append(String.format(Locale.US, "%.2f", p0Hpa)).append('\n');
        sb.append("WORKOUT|TYPE=").append(Workout.normalizeType(workoutType))
                .append("|GOAL_TYPE=").append(Workout.normalizeGoal(goalType))
                .append("|GOAL_VALUE=").append(String.format(Locale.US, "%.2f", goalValue))
                .append("|WEIGHT_KG=").append(String.format(Locale.US, "%.1f", weightKg))
                .append("|AUTO_PAUSE=").append(autoPause ? 1 : 0)
                .append("|VOICE=").append(voiceAnnounce ? 1 : 0).append('\n');
        for (TrackPoint p : points) {
            sb.append("POINT|").append(p.time)
                    .append('|').append(String.format(Locale.US, "%.7f", p.lat))
                    .append('|').append(String.format(Locale.US, "%.7f", p.lon))
                    .append('|').append(String.format(Locale.US, "%.1f", p.alt))
                    .append('|').append(String.format(Locale.US, "%.1f", p.accuracy))
                    .append('|').append(String.format(Locale.US, "%.2f", p.speed))
                    .append('|').append(esc(p.provider))
                    .append('|').append(esc(p.constellation))
                    .append('|').append(p.gpsSats)
                    .append('|').append(p.beidouSats)
                    .append('|').append(String.format(Locale.US, "%.2f", p.pressureHpa))
                    .append('|').append(esc(p.altSource))
                    .append('|').append(p.hr)
                    .append('|').append(p.cadence).append('\n');
        }
        for (String s : sensorRecords) sb.append(s).append('\n');
        for (Waypoint w : waypoints) {
            sb.append("WAYPOINT|").append(w.time)
                    .append('|').append(String.format(Locale.US, "%.7f", w.lat))
                    .append('|').append(String.format(Locale.US, "%.7f", w.lon))
                    .append('|').append(String.format(Locale.US, "%.1f", w.alt))
                    .append('|').append(esc(w.tag))
                    .append('|').append(esc(w.note)).append('\n');
        }
        for (Map.Entry<String, String> e : fields.entrySet()) {
            sb.append("FIELD|").append(esc(e.getKey())).append('|').append(esc(e.getValue())).append('\n');
        }
        for (Lap l : laps) {
            sb.append("LAP|").append(l.index)
                    .append('|').append(l.startMs)
                    .append('|').append(l.durationMs)
                    .append('|').append(String.format(Locale.US, "%.1f", l.distanceM))
                    .append('|').append(l.avgHr)
                    .append('|').append(l.cadence)
                    .append('|').append(esc(l.kind))
                    .append('|').append(l.jumps).append('\n');
        }
        sb.append("FOOTER|POINTS=").append(points.size())
                .append("|DISTANCE_M=").append(String.format(Locale.US, "%.1f", totalDistanceMeters()))
                .append("|DURATION_S=").append(durationSeconds())
                .append("|ELEV_GAIN_M=").append(String.format(Locale.US, "%.1f", altitudeGainMeters()))
                .append("|ELEV_LOSS_M=").append(String.format(Locale.US, "%.1f", altitudeLossMeters()))
                .append("|MAX_ALT_M=").append(String.format(Locale.US, "%.1f", maxAltitude()))
                .append("|MIN_ALT_M=").append(String.format(Locale.US, "%.1f", minAltitude()))
                .append("|STEPS=").append(steps)
                .append("|STEP_SOURCE=").append(stepSource)
                .append("|START=").append(startTime)
                .append("|END=").append(saveTime)
                .append("|WORKOUT=").append(Workout.normalizeType(workoutType))
                .append("|MOVING_S=").append(movingSeconds)
                .append("|CALORIES=").append(String.format(Locale.US, "%.1f", calories()))
                .append("|AVG_HR=").append(avgHr())
                .append("|MAX_HR=").append(maxHr())
                .append("|AVG_CADENCE=").append(avgCadence())
                .append("|JUMPS=").append(jumps).append('\n');
        return sb;
    }

    public String serialize() {
        return toBuilder().toString();
    }

    public static GpshpData parse(String content) {
        GpshpData data = new GpshpData();
        if (content == null || content.length() == 0) return data;
        BufferedReader br = new BufferedReader(new StringReader(content));
        String line;
        try {
            while ((line = br.readLine()) != null) {
                line = line.trim();
                if (line.length() == 0 || line.startsWith("#")) continue;
                String[] f = line.split("\\|", -1);
                switch (f[0]) {
                    case "HEADER":
                        if (f.length > 3) data.lastSaveTime = f[3];
                        break;
                    case "ACCOUNT":
                        if (f.length > 1) data.accountName = unesc(f[1]);
                        if (f.length > 2) data.accountId = unesc(f[2]);
                        break;
                    case "SESSION":
                        if (f.length > 1) data.sessionId = unesc(f[1]);
                        if (f.length > 2) data.startTime = f[2];
                        if (f.length > 3) data.lastSaveTime = f[3];
                        if (f.length > 4) data.status = f[4];
                        break;
                    case "NAV":
                        if (f.length > 1) data.navSystems = f[1];
                        break;
                    case "ALT":
                        for (int i = 1; i < f.length; i++) {
                            if (f[i].startsWith("SOURCE=")) data.altSource = f[i].substring(7);
                            else if (f[i].startsWith("P0_HPA=")) {
                                try { data.p0Hpa = Double.parseDouble(f[i].substring(7)); }
                                catch (NumberFormatException ignored) { }
                            }
                        }
                        break;
                    case "WORKOUT":
                        for (int i = 1; i < f.length; i++) {
                            try {
                                if (f[i].startsWith("TYPE=")) data.workoutType = Workout.normalizeType(f[i].substring(5));
                                else if (f[i].startsWith("GOAL_TYPE=")) data.goalType = Workout.normalizeGoal(f[i].substring(10));
                                else if (f[i].startsWith("GOAL_VALUE=")) data.goalValue = Double.parseDouble(f[i].substring(11));
                                else if (f[i].startsWith("WEIGHT_KG=")) data.weightKg = Double.parseDouble(f[i].substring(10));
                                else if (f[i].startsWith("AUTO_PAUSE=")) data.autoPause = "1".equals(f[i].substring(11));
                                else if (f[i].startsWith("VOICE=")) data.voiceAnnounce = "1".equals(f[i].substring(6));
                            } catch (NumberFormatException ignored) { }
                        }
                        break;
                    case "LAP":
                        if (f.length >= 7) {
                            try {
                                Lap l = new Lap();
                                l.index = parseInt(f[1]);
                                l.startMs = parseLong(f[2]);
                                l.durationMs = parseLong(f[3]);
                                l.distanceM = Double.parseDouble(f[4]);
                                l.avgHr = parseInt(f[5]);
                                l.cadence = parseInt(f[6]);
                                l.kind = f.length > 7 ? unesc(f[7]) : "auto";
                                l.jumps = f.length > 8 ? parseInt(f[8]) : 0;
                                data.laps.add(l);
                            } catch (NumberFormatException ignored) { }
                        }
                        break;
                    case "POINT":
                        if (f.length >= 5) {
                            try {
                                TrackPoint p = new TrackPoint();
                                p.time = Long.parseLong(f[1]);
                                p.lat = Double.parseDouble(f[2]);
                                p.lon = Double.parseDouble(f[3]);
                                p.alt = f.length > 4 ? Double.parseDouble(f[4]) : 0;
                                p.accuracy = f.length > 5 ? Float.parseFloat(f[5]) : 0;
                                p.speed = f.length > 6 ? Float.parseFloat(f[6]) : 0;
                                p.provider = f.length > 7 ? unesc(f[7]) : "gps";
                                p.constellation = f.length > 8 ? unesc(f[8]) : "UNKNOWN";
                                p.gpsSats = f.length > 9 ? parseInt(f[9]) : 0;
                                p.beidouSats = f.length > 10 ? parseInt(f[10]) : 0;
                                if (f.length > 11) {
                                    try { p.pressureHpa = Double.parseDouble(f[11]); }
                                    catch (NumberFormatException ignored) { }
                                }
                                if (f.length > 12 && f[12].length() > 0) p.altSource = unesc(f[12]);
                                else p.altSource = data.altSource;
                                if (f.length > 13) p.hr = parseInt(f[13]);
                                if (f.length > 14) p.cadence = parseInt(f[14]);
                                data.points.add(p);
                            } catch (NumberFormatException ignored) { }
                        }
                        break;
                    case "SENSOR":
                        data.sensorRecords.add(line);
                        break;
                    case "WAYPOINT":
                        if (f.length >= 6) {
                            try {
                                Waypoint w = new Waypoint();
                                w.time = parseLong(f[1]);
                                w.lat = Double.parseDouble(f[2]);
                                w.lon = Double.parseDouble(f[3]);
                                w.alt = f.length > 4 ? Double.parseDouble(f[4]) : 0;
                                w.tag = unesc(f[5]);
                                w.note = f.length > 6 ? unesc(f[6]) : "";
                                data.waypoints.add(w);
                            } catch (NumberFormatException ignored) { }
                        }
                        break;
                    case "FIELD":
                        if (f.length >= 3) {
                            data.fields.put(unesc(f[1]), unesc(f[2]));
                        }
                        break;
                    case "FOOTER":
                        for (int i = 1; i < f.length; i++) {
                            try {
                                if (f[i].startsWith("STEPS=")) data.steps = parseInt(f[i].substring(6));
                                else if (f[i].startsWith("STEP_SOURCE=")) data.stepSource = f[i].substring(12);
                                else if (f[i].startsWith("WORKOUT=")) data.workoutType = Workout.normalizeType(f[i].substring(8));
                                else if (f[i].startsWith("MOVING_S=")) data.movingSeconds = parseLong(f[i].substring(9));
                                else if (f[i].startsWith("JUMPS=")) data.jumps = parseInt(f[i].substring(6));
                                else if (f[i].startsWith("AVG_HR=")) data.footerAvgHr = parseInt(f[i].substring(7));
                                else if (f[i].startsWith("MAX_HR=")) data.footerMaxHr = parseInt(f[i].substring(7));
                            } catch (NumberFormatException ignored) { }
                        }
                        break;
                    default:
                        break;
                }
            }
        } catch (IOException ignored) { }
        return data;
    }

    private static int parseInt(String s) {
        try { return Integer.parseInt(s.trim()); } catch (Exception e) { return 0; }
    }

    private static long parseLong(String s) {
        try { return Long.parseLong(s.trim()); } catch (Exception e) { return 0L; }
    }

    private static String esc(String s) {
        if (s == null) return "";
        return s.replace("|", "/").replace("\n", " ").replace("\r", " ");
    }

    private static String unesc(String s) {
        return s == null ? "" : s.trim();
    }
}
