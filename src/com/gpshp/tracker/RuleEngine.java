package com.gpshp.tracker;

import java.util.ArrayList;
import java.util.List;

/**
 * v1.9.13 声明式规则引擎：JSON 声明「条件 → 动作」规则，宿主按状态评估并触发。
 *
 * 定位：
 *  · 与 DEX 扩展插件（B2 路线）并存——DEX 能执行任意代码但风险高、门槛高；
 *    规则引擎是声明式的，不加载代码，安全，门槛低（只需 BETA + 插件系统开关）；
 *  · 规则文件放 GPSHP/BETA/plugins/rules/*.json，宿主扫描加载；
 *  · 规则只在记录中评估，暂停 / 停止时不触发；
 *  · 每条规则可声明 once（只触发一次）或 every（每次达到条件都触发，如每 1 km 计圈）。
 *
 * 规则格式（JSON）：
 * <pre>
 * {
 *   "rules": [
 *     {
 *       "id": "auto_lap_1km",
 *       "name": "每公里自动计圈",
 *       "when": { "metric": "distance", "op": ">=", "value": 1000, "every": true },
 *       "then": "lap"
 *     },
 *     {
 *       "id": "slow_pause",
 *       "name": "速度过低持续暂停",
 *       "when": { "metric": "speed", "op": "<", "value": 0.5 },
 *       "then": "pause",
 *       "once": false
 *     }
 *   ]
 * }
 * </pre>
 *
 * 支持的 metric：distance / speed / heartRate / points / duration
 * 支持的 op：>= / > / <= / < / ==
 * 支持的 action：lap / pause / resume / mark / stop / field
 *
 * 本版限制：
 *  · 不支持 for_seconds（持续 N 秒才触发）——需状态保持，留待后续；
 *  · every 模式下 distance/duration 类单调递增 metric 每次越过阈值触发一次，
 *    触发后阈值自动 +value 形成周期（如每 1000 米）；
 *  · speed/heartRate 类非单调 metric，every 模式下每次满足条件都触发（可能频繁）。
 */
public final class RuleEngine {
    private RuleEngine() {}

    /** 规则评估所需的运行时状态快照。 */
    public static class Status {
        public boolean tracking;
        public boolean paused;
        public int pointCount;
        public double distanceMeters;
        public double speedMps;
        public int heartRate;
        public long movingSeconds;
        public Status() {}
        public Status(boolean t, boolean p, int pc, double d, double s, int hr, long ms) {
            this.tracking = t; this.paused = p; this.pointCount = pc;
            this.distanceMeters = d; this.speedMps = s; this.heartRate = hr;
            this.movingSeconds = ms;
        }
    }

    /** 一条规则。fired / nextThreshold 由引擎维护，不需 JSON 声明。 */
    public static class Rule {
        public String id;
        public String name;
        public String metric;
        public String op;
        public double value;
        public boolean every;
        public String action;
        /** once 模式：是否已触发过。 */
        public boolean fired;
        /** every 模式 + 单调递增 metric：下次触发阈值（初始 = value）。 */
        public double nextThreshold;
    }

    /**
     * 评估所有规则，返回需要执行的动作列表。
     * 调用方（TrackService）负责实际执行动作（lap / pause / mark 等）。
     */
    public static List<String> evaluate(List<Rule> rules, Status s) {
        List<String> actions = new ArrayList<>();
        if (rules == null || s == null || !s.tracking || s.paused) return actions;
        for (Rule r : rules) {
            if (r == null || r.id == null || r.action == null) continue;
            if (!r.every && r.fired) continue;
            double v = metricValue(r.metric, s);
            if (Double.isNaN(v)) continue;
            boolean match = matchOp(r.op, v, r.value);
            if (!match) continue;
            // 触发
            if (!r.every) {
                r.fired = true;
            } else if (isMonotonic(r.metric)) {
                // 单调递增 metric：阈值 += value，形成周期触发
                if (r.nextThreshold == 0) r.nextThreshold = r.value;
                while (v >= r.nextThreshold) {
                    r.nextThreshold += r.value;
                }
            }
            actions.add(r.action);
        }
        return actions;
    }

    /** 重置所有规则的 fired / nextThreshold（新记录开始时调）。 */
    public static void resetAll(List<Rule> rules) {
        if (rules == null) return;
        for (Rule r : rules) {
            if (r == null) continue;
            r.fired = false;
            r.nextThreshold = 0;
        }
    }

    /** metric 是否单调递增（distance / duration / points）。 */
    public static boolean isMonotonic(String metric) {
        return "distance".equals(metric) || "duration".equals(metric) || "points".equals(metric);
    }

    private static double metricValue(String metric, Status s) {
        if (metric == null) return Double.NaN;
        switch (metric) {
            case "distance": return s.distanceMeters;
            case "speed": return s.speedMps;
            case "heartRate": return s.heartRate;
            case "points": return s.pointCount;
            case "duration": return s.movingSeconds;
            default: return Double.NaN;
        }
    }

    private static boolean matchOp(String op, double v, double threshold) {
        if (op == null) return false;
        switch (op) {
            case ">=": return v >= threshold;
            case ">":  return v > threshold;
            case "<=": return v <= threshold;
            case "<":  return v < threshold;
            case "==": return v == threshold;
            default: return false;
        }
    }

    /** 校验规则合法性（id/metric/op/action 非空，metric/op 合法）。 */
    public static boolean isValid(Rule r) {
        if (r == null || r.id == null || r.id.isEmpty()) return false;
        if (r.metric == null) return false;
        if (r.op == null) return false;
        if (r.action == null) return false;
        switch (r.metric) {
            case "distance": case "speed": case "heartRate":
            case "points": case "duration": break;
            default: return false;
        }
        switch (r.op) {
            case ">=": case ">": case "<=": case "<": case "==": break;
            default: return false;
        }
        switch (r.action) {
            case "lap": case "pause": case "resume":
            case "mark": case "stop": case "field": break;
            default: return false;
        }
        return true;
    }
}
