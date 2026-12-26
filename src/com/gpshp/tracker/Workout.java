package com.gpshp.tracker;

import java.util.List;
import java.util.Locale;

/**
 * v1.7.0 运动模式核心计算（纯 Java，无 Android 依赖，便于 JVM 回归测试）。
 * 负责运动类型、配速 / 速度、卡路里、心率统计与心率区间、计圈距离等。
 */
public class Workout {
    public static final String FREE = "FREE";
    public static final String RUN = "RUN";
    public static final String WALK = "WALK";
    public static final String HIKING = "HIKING";
    public static final String CYCLING = "CYCLING";
    public static final String TRAIL = "TRAIL";
    public static final String SPRINT = "SPRINT";
    public static final String JUMP = "JUMP";
    /** 运动模式选择界面显示的类型（跑步类为主 + 跳绳）。 */
    public static final String[] TYPES = {FREE, RUN, WALK, TRAIL, SPRINT, JUMP};
    /** 所有可识别的类型（含保留的 HIKING / CYCLING，用于兼容旧数据与统计）。 */
    private static final String[] ALL_TYPES = {FREE, RUN, WALK, HIKING, CYCLING, TRAIL, SPRINT, JUMP};

    public static final String GOAL_NONE = "NONE";
    public static final String GOAL_DISTANCE = "DISTANCE";
    public static final String GOAL_TIME = "TIME";
    public static final String GOAL_CALORIES = "CALORIES";
    public static final String GOAL_JUMPS = "JUMPS";

    public static String normalizeType(String type) {
        if (type == null) return FREE;
        for (String t : ALL_TYPES) if (t.equalsIgnoreCase(type.trim())) return t;
        return FREE;
    }

    public static String normalizeGoal(String goal) {
        if (GOAL_DISTANCE.equalsIgnoreCase(goal)) return GOAL_DISTANCE;
        if (GOAL_TIME.equalsIgnoreCase(goal)) return GOAL_TIME;
        if (GOAL_CALORIES.equalsIgnoreCase(goal)) return GOAL_CALORIES;
        if (GOAL_JUMPS.equalsIgnoreCase(goal)) return GOAL_JUMPS;
        return GOAL_NONE;
    }

    public static String label(String type) {
        switch (normalizeType(type)) {
            case RUN: return "室外跑步";
            case WALK: return "快走/散步";
            case HIKING: return "徒步";
            case CYCLING: return "骑行";
            case TRAIL: return "越野跑";
            case SPRINT: return "冲刺/间歇";
            case JUMP: return "跳绳";
            default: return "自由记录";
        }
    }

    /** 是否选择了具体运动类型（否则为自由轨迹记录）。 */
    public static boolean isWorkout(String type) {
        return !FREE.equals(normalizeType(type));
    }

    public static boolean isCycling(String type) {
        return CYCLING.equals(normalizeType(type));
    }

    public static boolean isJump(String type) {
        return JUMP.equals(normalizeType(type));
    }

    /** 自动计圈距离（米）：跑步/快走/徒步 1 km，骑行 5 km，冲刺/间歇 400 m，跳绳/自由记录不计距离圈。 */
    public static int lapDistanceMeters(String type) {
        switch (normalizeType(type)) {
            case CYCLING: return 5000;
            case SPRINT: return 400;
            case RUN: case WALK: case HIKING: case TRAIL: return 1000;
            default: return 0;
        }
    }

    /** 步幅（米）：仅用于无计步传感器时由速度估算步频。 */
    public static double strideMeters(String type, double speedMps) {
        String t = normalizeType(type);
        if (t.equals(RUN) || t.equals(TRAIL)) return speedMps >= 3.0 ? 1.05 : 0.85;
        if (t.equals(SPRINT)) return 1.25;
        if (t.equals(WALK) || t.equals(HIKING)) return 0.68;
        if (t.equals(JUMP)) return 0.0;
        return 0.72;
    }

    /** 配速文本：5'32"；无有效数据返回 -'--"。 */
    public static String paceText(double secPerKm) {
        if (!(secPerKm > 0) || Double.isNaN(secPerKm) || Double.isInfinite(secPerKm) || secPerKm > 359999) {
            return "-'--\"";
        }
        int s = (int) Math.round(secPerKm);
        if (s < 0) s = 0;
        return String.format(Locale.US, "%d'%02d\"", s / 60, s % 60);
    }

    /** 语音播报用的配速：5 分 32 秒。 */
    public static String paceSpeech(double secPerKm) {
        if (!(secPerKm > 0) || Double.isNaN(secPerKm) || Double.isInfinite(secPerKm)) return "配速暂无";
        int s = (int) Math.round(secPerKm);
        return (s / 60) + " 分 " + (s % 60) + " 秒";
    }

    public static String speedKmhText(double mps) {
        if (!(mps > 0) || Double.isNaN(mps)) return "0.0";
        return String.format(Locale.US, "%.1f", mps * 3.6);
    }

    public static String formatHms(long sec) {
        if (sec < 0) sec = 0;
        return String.format(Locale.US, "%02d:%02d:%02d", sec / 3600, (sec % 3600) / 60, sec % 60);
    }

    public static String formatMs(long sec) {
        if (sec < 0) sec = 0;
        return String.format(Locale.US, "%02d:%02d", sec / 60, sec % 60);
    }

    public static String formatSpeechDuration(long sec) {
        if (sec < 0) sec = 0;
        if (sec < 60) return sec + " 秒";
        if (sec < 3600) return (sec / 60) + " 分 " + (sec % 60) + " 秒";
        return (sec / 3600) + " 小时 " + ((sec % 3600) / 60) + " 分";
    }

    public static String distanceText(double meters) {
        if (!(meters > 0)) return "0 m";
        if (meters >= 1000) return String.format(Locale.US, "%.2f km", meters / 1000.0);
        return String.format(Locale.US, "%.0f m", meters);
    }

    /** 平均配速（秒/公里）：用运动用时（不含暂停 / 自动暂停）计算。 */
    public static double avgPaceSecPerKm(long movingSeconds, double distanceM) {
        if (movingSeconds <= 0 || !(distanceM > 5)) return 0;
        return movingSeconds * 1000.0 / distanceM;
    }

    /** 当前配速：取最近约 10 秒的位移（最多回看 15 个点），不足时回退到 GNSS 速度。 */
    public static double currentPaceSecPerKm(List<TrackPoint> pts) {
        if (pts == null || pts.size() < 2) return 0;
        TrackPoint last = pts.get(pts.size() - 1);
        double dist = 0;
        long span = 0;
        int minIdx = Math.max(0, pts.size() - 16);
        for (int i = pts.size() - 1; i > minIdx; i--) {
            TrackPoint a = pts.get(i - 1), b = pts.get(i);
            long dt = b.time - a.time;
            if (dt <= 0 || dt > 15000) break;
            double d = TrackPoint.distanceMeters(a, b);
            if (d < 0 || d > 200) break;
            dist += d;
            span += dt;
            if (span >= 10000) break;
        }
        if (span >= 2000 && dist >= 1.0) return span / dist; // ms / m == s / km
        if (last.speed > 0.4f) return 1000.0 / last.speed;
        return 0;
    }

    public static double currentSpeedMps(List<TrackPoint> pts) {
        double pace = currentPaceSecPerKm(pts);
        return pace > 0 ? 1000.0 / pace : 0;
    }

    public static double weightOrDefault(double kg) {
        return (kg >= 20 && kg <= 300) ? kg : 60.0;
    }

    /**
     * 卡路里估算（千卡）：按分段距离与速度计算，跳过暂停造成的大时间空档。
     * 跑步/越野/冲刺：约 1.036 kcal/kg/km（慢于 1.8 m/s 按快走 0.75）；快走/散步：0.53~0.75；骑行：按速度 MET。
     */
    public static double estimateCalories(String type, List<TrackPoint> pts, double weightKg) {
        if (pts == null || pts.size() < 2) return 0;
        String t = normalizeType(type);
        double w = weightOrDefault(weightKg);
        double kcal = 0;
        for (int i = 1; i < pts.size(); i++) {
            TrackPoint a = pts.get(i - 1), b = pts.get(i);
            long dt = b.time - a.time;
            if (JUMP.equals(t)) {
                // 跳绳：优先用各点记录的频次（次/分）按 MET 估算；总量由 GpshpData.calories 用 JUMPS 精确计算
                if (dt > 200 && dt <= 30000 && b.cadence >= 30 && b.cadence <= 260) {
                    kcal += jumpMet(b.cadence) * 3.5 * w / 200.0 * (dt / 60000.0);
                }
                continue;
            }
            kcal += segmentCalories(t, dt, TrackPoint.distanceMeters(a, b), weightKg);
        }
        return kcal;
    }

    /** 跳绳 MET：慢速（<100 次/分）8.8，中速（100–120）11.8，快速（120–140）12.3，极快 ≥140 12.6，很慢 <60 按 7.0。 */
    public static double jumpMet(double jumpsPerMinute) {
        if (!(jumpsPerMinute > 0)) return 0;
        if (jumpsPerMinute < 60) return 7.0;
        if (jumpsPerMinute < 100) return 8.8;
        if (jumpsPerMinute < 120) return 11.8;
        if (jumpsPerMinute < 140) return 12.3;
        return 12.6;
    }

    /** 单段跳绳卡路里（千卡）：按该段次数与时长换算频次/MET，跳过异常时间空档。 */
    public static double segmentJumpCalories(int jumps, long dtMs, double weightKg) {
        if (jumps <= 0 || dtMs <= 200 || dtMs > 30000) return 0;
        double w = weightOrDefault(weightKg);
        double rate = jumps * 60000.0 / dtMs;
        return jumpMet(rate) * 3.5 * w / 200.0 * (dtMs / 60000.0);
    }

    /** 整次跳绳卡路里（千卡）：按总次数与运动用时计算平均频次后套用 MET。 */
    public static double jumpCalories(int jumps, long seconds, double weightKg) {
        if (jumps <= 0 || seconds <= 0) return 0;
        double w = weightOrDefault(weightKg);
        double rate = jumps * 60.0 / seconds;
        return jumpMet(rate) * 3.5 * w / 200.0 * (seconds / 60.0);
    }

    /** 平均每分钟跳绳次数（次/分）。 */
    public static int averageJumpRate(int jumps, long seconds) {
        if (jumps <= 0 || seconds <= 0) return 0;
        return (int) Math.round(jumps * 60.0 / seconds);
    }

    /** 单段卡路里（千卡），供累计计算与整体估算共用；自动跳过暂停造成的大时间空档。 */
    public static double segmentCalories(String type, long dtMs, double d, double weightKg) {
        if (dtMs <= 200 || dtMs > 30000 || !(d > 0) || d > 200) return 0;
        double w = weightOrDefault(weightKg);
        String t = normalizeType(type);
        if (JUMP.equals(t)) return 0; // 跳绳卡路里按次数/频次计算，与位移无关
        double speed = d / (dtMs / 1000.0);
        double km = d / 1000.0;
        if (RUN.equals(t) || TRAIL.equals(t) || SPRINT.equals(t)) {
            return w * km * (speed >= 1.8 ? 1.036 : 0.75);
        }
        if (WALK.equals(t) || HIKING.equals(t)) {
            return w * km * (speed >= 1.5 ? 0.75 : 0.53);
        }
        if (CYCLING.equals(t)) {
            double met;
            if (speed < 3.3) met = 4.0;
            else if (speed < 4.7) met = 6.0;
            else if (speed < 5.6) met = 7.0;
            else if (speed < 6.7) met = 8.0;
            else met = 10.0;
            return met * 3.5 * w / 200.0 * (dtMs / 60000.0);
        }
        return w * km * 0.6;
    }

    public static int avgHr(List<TrackPoint> pts) {
        if (pts == null) return 0;
        long sum = 0; int n = 0;
        for (TrackPoint p : pts) {
            if (p != null && p.hr >= 30 && p.hr <= 240) { sum += p.hr; n++; }
        }
        return n == 0 ? 0 : (int) Math.round(sum / (double) n);
    }

    public static int maxHr(List<TrackPoint> pts) {
        if (pts == null) return 0;
        int m = 0;
        for (TrackPoint p : pts) if (p != null && p.hr >= 30 && p.hr <= 240 && p.hr > m) m = p.hr;
        return m;
    }

    /** 平均步频（步/分钟）：只统计有效记录（30~260 spm）。 */
    public static int avgCadence(List<TrackPoint> pts) {
        if (pts == null) return 0;
        long sum = 0; int n = 0;
        for (TrackPoint p : pts) {
            if (p != null && p.cadence >= 30 && p.cadence <= 260) { sum += p.cadence; n++; }
        }
        return n == 0 ? 0 : (int) Math.round(sum / (double) n);
    }

    public static int maxHrForAge(int age) {
        int a = (age >= 10 && age <= 100) ? age : 30;
        return 220 - a;
    }

    /** 心率区间 0=无数据/过低，1 热身 <60%，2 燃脂 60–70%，3 有氧 70–80%，4 无氧 80–90%，5 极限 ≥90%。 */
    public static int hrZone(int hr, int age) {
        if (hr < 30 || hr > 240) return 0;
        double ratio = hr / (double) maxHrForAge(age);
        if (ratio < 0.60) return 1;
        if (ratio < 0.70) return 2;
        if (ratio < 0.80) return 3;
        if (ratio < 0.90) return 4;
        return 5;
    }

    public static String hrZoneLabel(int zone) {
        switch (zone) {
            case 1: return "热身";
            case 2: return "燃脂";
            case 3: return "有氧";
            case 4: return "无氧";
            case 5: return "极限";
            default: return "—";
        }
    }
}
