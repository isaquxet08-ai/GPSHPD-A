package com.gpshp.tracker;

import android.content.Context;

import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;
import java.util.TimeZone;

/**
 * 轨迹导出：把 GPSHP .data 转成通用格式，便于导入两步路、高德、Google Earth 等。
 * - GPX 1.1：GPS 设备/户外软件通用
 * - KML：Google Earth / 奥维等
 * - CSV：Excel / 表格分析
 * 保存到 GPSHP/exports/（与 .data 同根目录，不覆盖原 .data）。
 */
public class TrackExporter {
    public static final String EXPORT_DIR = "exports";

    public static String toGpx(GpshpData d) {
        StringBuilder sb = new StringBuilder();
        sb.append("<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n");
        sb.append("<gpx version=\"1.1\" creator=\"GPSHP Tracker\" ")
                .append("xmlns=\"http://www.topografix.com/GPX/1/1\" ")
                .append("xmlns:xsi=\"http://www.w3.org/2001/XMLSchema-instance\" ")
                .append("xmlns:gpxtpx=\"http://www.garmin.com/xmlschemas/TrackPointExtension/v1\" ")
                .append("xsi:schemaLocation=\"http://www.topografix.com/GPX/1/1 ")
                .append("http://www.topografix.com/GPX/1/1/gpx.xsd\">\n");
        sb.append("  <metadata><name>")
                .append(esc(gpxName(d)))
                .append("</name><time>")
                .append(isoTime(firstTime(d)))
                .append("</time></metadata>\n");
        sb.append("  <trk>\n    <name>").append(esc(gpxName(d))).append("</name>\n")
                .append("    <type>").append(gpxType(d)).append("</type>\n    <trkseg>\n");
        for (TrackPoint p : d.points) {
            sb.append(String.format(Locale.US,
                    "      <trkpt lat=\"%.7f\" lon=\"%.7f\"><ele>%.1f</ele><time>%s</time>",
                    p.lat, p.lon, p.alt, isoTime(p.time)));
            if (p.speed > 0) sb.append(String.format(Locale.US, "<speed>%.2f</speed>", p.speed));
            if (p.accuracy > 0) sb.append(String.format(Locale.US, "<hdop>%.1f</hdop>", p.accuracy));
            if (p.hr > 0 || p.cadence > 0) {
                sb.append("<extensions><gpxtpx:TrackPointExtension>");
                if (p.hr > 0) sb.append("<gpxtpx:hr>").append(p.hr).append("</gpxtpx:hr>");
                if (p.cadence > 0) sb.append("<gpxtpx:cad>").append(p.cadence).append("</gpxtpx:cad>");
                sb.append("</gpxtpx:TrackPointExtension></extensions>");
            }
            sb.append("</trkpt>\n");
        }
        sb.append("    </trkseg>\n  </trk>\n</gpx>\n");
        return sb.toString();
    }

    public static String toKml(GpshpData d) {
        StringBuilder sb = new StringBuilder();
        sb.append("<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n");
        sb.append("<kml xmlns=\"http://www.opengis.net/kml/2.2\">\n<Document>\n");
        sb.append("  <name>").append(esc(gpxName(d))).append("</name>\n");
        sb.append("  <Style id=\"track\"><LineStyle><color>ff0000ff</color><width>4</width></LineStyle></Style>\n");
        sb.append("  <Placemark>\n    <name>").append(esc(gpxName(d))).append("</name>\n")
                .append("    <styleUrl>#track</styleUrl>\n")
                .append("    <LineString>\n      <tessellate>1</tessellate>\n")
                .append("      <altitudeMode>absolute</altitudeMode>\n      <coordinates>\n");
        for (TrackPoint p : d.points) {
            sb.append(String.format(Locale.US, "        %.7f,%.7f,%.1f\n", p.lon, p.lat, p.alt));
        }
        sb.append("      </coordinates>\n    </LineString>\n  </Placemark>\n</Document>\n</kml>\n");
        return sb.toString();
    }

    public static String toCsv(GpshpData d) {
        StringBuilder sb = new StringBuilder();
        sb.append("time_iso,time_ms,lat,lon,alt_m,accuracy_m,speed_mps,provider,constellation,")
                .append("gps_sats,beidou_sats,pressure_hpa,alt_source,hr_bpm,cadence_spm\n");
        for (TrackPoint p : d.points) {
            sb.append(isoTime(p.time)).append(',')
                    .append(p.time).append(',')
                    .append(String.format(Locale.US, "%.7f", p.lat)).append(',')
                    .append(String.format(Locale.US, "%.7f", p.lon)).append(',')
                    .append(String.format(Locale.US, "%.1f", p.alt)).append(',')
                    .append(String.format(Locale.US, "%.1f", p.accuracy)).append(',')
                    .append(String.format(Locale.US, "%.2f", p.speed)).append(',')
                    .append(csv(p.provider)).append(',')
                    .append(csv(p.constellation)).append(',')
                    .append(p.gpsSats).append(',')
                    .append(p.beidouSats).append(',')
                    .append(String.format(Locale.US, "%.2f", p.pressureHpa)).append(',')
                    .append(csv(p.altSource)).append(',')
                    .append(p.hr > 0 ? String.valueOf(p.hr) : "").append(',')
                    .append(p.cadence > 0 ? String.valueOf(p.cadence) : "").append('\n');
        }
        return sb.toString();
    }

    /** 导出轨迹并写入公共存储 GPSHP/exports/，返回实际路径。format 取 GPX / KML / CSV。 */
    public static String export(Context ctx, GpshpData d, String format) throws Exception {
        if (d == null || d.points.isEmpty()) throw new IllegalArgumentException("暂无轨迹点可导出");
        String fmt = format == null ? "GPX" : format.toUpperCase(Locale.US);
        String content;
        String ext;
        if ("KML".equals(fmt)) { content = toKml(d); ext = "kml"; }
        else if ("CSV".equals(fmt)) { content = toCsv(d); ext = "csv"; }
        else { content = toGpx(d); ext = "gpx"; fmt = "GPX"; }
        String stamp = new SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(new Date());
        String name = "GPSHP_TRACK_" + stamp + "." + ext;
        String path = TrackStore.appendLog(ctx, EXPORT_DIR, name, content);
        RawLogger.write(ctx, "EVENT", "EXPORT_OK|format=" + fmt + "|file=" + name
                + "|points=" + d.points.size() + "|path=" + path);
        return path;
    }

    /** GPX 1.1 轨迹类型：跑步 / 快走 / 徒步 / 骑行 / 冲刺等映射到通用运动类型。 */
    private static String gpxType(GpshpData d) {
        String t = Workout.normalizeType(d.workoutType);
        if (Workout.RUN.equals(t) || Workout.SPRINT.equals(t)) return "running";
        if (Workout.TRAIL.equals(t)) return "trail_running";
        if (Workout.WALK.equals(t)) return "walking";
        if (Workout.HIKING.equals(t)) return "hiking";
        if (Workout.CYCLING.equals(t)) return "cycling";
        if (Workout.JUMP.equals(t)) return "jump_rope";
        return "walking";
    }

    private static String gpxName(GpshpData d) {
        String n = (d.accountName == null || d.accountName.isEmpty()) ? "GPSHP 用户" : d.accountName;
        if (d.accountId != null && !d.accountId.isEmpty()) n += " [" + d.accountId + "]";
        if (d.startTime != null && !d.startTime.isEmpty()) n += " " + d.startTime;
        return n;
    }

    private static long firstTime(GpshpData d) {
        return d.points.isEmpty() ? System.currentTimeMillis() : d.points.get(0).time;
    }

    private static String isoTime(long ms) {
        if (ms <= 0) ms = System.currentTimeMillis();
        SimpleDateFormat f = new SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", Locale.US);
        f.setTimeZone(TimeZone.getTimeZone("UTC"));
        return f.format(new Date(ms));
    }

    private static String csv(String s) {
        if (s == null) return "";
        if (s.indexOf(',') >= 0 || s.indexOf('"') >= 0) {
            return "\"" + s.replace("\"", "\"\"") + "\"";
        }
        return s;
    }

    private static String esc(String s) {
        if (s == null) return "";
        return s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")
                .replace("\"", "&quot;");
    }
}
