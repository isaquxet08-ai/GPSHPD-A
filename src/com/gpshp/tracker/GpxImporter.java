package com.gpshp.tracker;

import java.text.SimpleDateFormat;
import java.util.Calendar;
import java.util.Date;
import java.util.Locale;
import java.util.TimeZone;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * v1.9.0 轻量 GPX 导入：只解析轨迹点（trkpt / rtept）的经纬度、海拔、时间与心率，
 * 不依赖第三方 XML 库（纯字符串 + 正则），不联网；无命名空间依赖，兼容常见运动 App 导出的 GPX。
 */
public class GpxImporter {
    private static final Pattern POINT = Pattern.compile(
            "<(trkpt|rtept)\\b([^>]*)>([\\s\\S]*?)</\\1>", Pattern.CASE_INSENSITIVE);
    private static final Pattern ATTR_LAT = Pattern.compile(
            "\\blat\\s*=\\s*[\"']([^\"']*)[\"']", Pattern.CASE_INSENSITIVE);
    private static final Pattern ATTR_LON = Pattern.compile(
            "\\blon\\s*=\\s*[\"']([^\"']*)[\"']", Pattern.CASE_INSENSITIVE);
    private static final Pattern TAG_ELE = Pattern.compile(
            "<ele>\\s*([^<]+?)\\s*</ele>", Pattern.CASE_INSENSITIVE);
    private static final Pattern TAG_TIME = Pattern.compile(
            "<time>\\s*([^<]+?)\\s*</time>", Pattern.CASE_INSENSITIVE);
    private static final Pattern TAG_HR = Pattern.compile(
            "<(?:[A-Za-z0-9_]+:)?hr>\\s*(-?\\d+)", Pattern.CASE_INSENSITIVE);
    private static final Pattern ISO = Pattern.compile(
            "^(\\d{4})-(\\d{2})-(\\d{2})[T ](\\d{2}):(\\d{2}):(\\d{2})(?:\\.(\\d+))?(Z|[+-]\\d{2}:?\\d{2})?$");

    private GpxImporter() { }

    public static boolean looksLikeGpx(String text) {
        if (text == null) return false;
        String lower = text.toLowerCase(Locale.ROOT);
        return lower.contains("<gpx") && (lower.contains("<trkpt") || lower.contains("<rtept"));
    }

    /** 解析 GPX 文本为 GpshpData（workoutType=FREE、accountName=GPX 导入）；解析失败时 points 为空。 */
    public static GpshpData parse(String xml) {
        GpshpData d = new GpshpData();
        d.accountName = "GPX 导入";
        d.accountId = "";
        d.workoutType = Workout.FREE;
        d.goalType = Workout.GOAL_NONE;
        d.status = "STOPPED";
        if (xml == null || xml.isEmpty()) {
            d.startTime = GpshpData.nowString();
            d.lastSaveTime = d.startTime;
            return d;
        }
        Matcher m = POINT.matcher(xml);
        long lastTime = -1;
        while (m.find()) {
            String attrs = m.group(2);
            String inner = m.group(3);
            Double lat = num(attr(attrs, ATTR_LAT));
            Double lon = num(attr(attrs, ATTR_LON));
            if (lat == null || lon == null || lat < -90 || lat > 90 || lon < -180 || lon > 180) continue;
            double alt = 0;
            Double e = num(tag(inner, TAG_ELE));
            if (e != null && Double.isFinite(e)) alt = e;
            long t = parseIsoTime(tag(inner, TAG_TIME));
            if (t <= 0) t = lastTime > 0 ? lastTime + 1000L : System.currentTimeMillis();
            if (lastTime > 0 && t < lastTime) t = lastTime;
            lastTime = t;
            TrackPoint p = new TrackPoint(t, lat, lon, alt, 0f, 0f, "gpx", "GPX", 0, 0);
            p.altSource = "GNSS";
            Double hr = num(tag(inner, TAG_HR));
            if (hr != null && hr > 0 && hr <= 300) p.hr = (int) Math.round(hr);
            d.points.add(p);
        }
        if (!d.points.isEmpty()) {
            long first = d.points.get(0).time;
            long last = d.points.get(d.points.size() - 1).time;
            d.startTime = formatTime(first);
            d.lastSaveTime = formatTime(last);
            d.movingSeconds = Math.max(0, (last - first) / 1000);
        } else {
            d.startTime = GpshpData.nowString();
            d.lastSaveTime = d.startTime;
        }
        return d;
    }

    /** 解析 ISO-8601 时间（支持 Z、±HH:MM、毫秒）；无法解析返回 -1。 */
    public static long parseIsoTime(String s) {
        if (s == null) return -1;
        String v = s.trim();
        if (v.isEmpty()) return -1;
        Matcher m = ISO.matcher(v);
        if (!m.matches()) return -1;
        try {
            Calendar c = Calendar.getInstance(TimeZone.getTimeZone("UTC"));
            c.clear();
            c.set(Integer.parseInt(m.group(1)), Integer.parseInt(m.group(2)) - 1, Integer.parseInt(m.group(3)),
                    Integer.parseInt(m.group(4)), Integer.parseInt(m.group(5)), Integer.parseInt(m.group(6)));
            String frac = m.group(7);
            int ms = 0;
            if (frac != null && !frac.isEmpty()) {
                String f = (frac + "000").substring(0, 3);
                ms = Integer.parseInt(f);
            }
            c.set(Calendar.MILLISECOND, ms);
            long time = c.getTimeInMillis();
            String tz = m.group(8);
            if (tz != null && !tz.equalsIgnoreCase("Z")) {
                int sign = tz.charAt(0) == '-' ? -1 : 1;
                String digits = tz.substring(1).replace(":", "");
                int hh = Integer.parseInt(digits.substring(0, 2));
                int mm = digits.length() >= 4 ? Integer.parseInt(digits.substring(2, 4)) : 0;
                time -= sign * (hh * 60L + mm) * 60000L;
            }
            return time;
        } catch (Throwable t) {
            return -1;
        }
    }

    private static String attr(String attrs, Pattern p) {
        Matcher m = p.matcher(attrs);
        return m.find() ? m.group(1) : null;
    }

    private static String tag(String inner, Pattern p) {
        Matcher m = p.matcher(inner);
        return m.find() ? m.group(1) : null;
    }

    private static Double num(String s) {
        if (s == null) return null;
        try { return Double.parseDouble(s.trim()); } catch (Throwable t) { return null; }
    }

    private static String formatTime(long ms) {
        return new SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.CHINA).format(new Date(ms));
    }
}
