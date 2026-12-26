package com.gpshp.tracker;

/**
 * 活动图导出视野计算（纯 Java，无 Android 依赖，便于 JVM 回归测试）。
 * 导出前补底图瓦片与实际 PNG 渲染都调用同一份计算，保证「补的瓦片」就是「画的区域」。
 */
public class ExportPlan {
    public static final int TILE = 256;
    public static final int IMG_W = 1080, IMG_H = 1560, HEADER_H = 180, MAP_H = 980;
    /** 轨迹宽度占导出地图宽度的比例上限（与历史记录 fitTrack 的 0.72 一致）。 */
    public static final double FIT_FRACTION = 0.72;

    public double cLat = 39.9042, cLon = 116.4074;
    public int z = 13;

    /** 轨迹为空时回退到默认视野（北京 Z13），导出仍可生成空图。 */
    public static ExportPlan compute(GpshpData data) {
        ExportPlan plan = new ExportPlan();
        if (data == null || data.points == null || data.points.isEmpty()) return plan;
        double minLat = 90, maxLat = -90, minLon = 180, maxLon = -180;
        for (TrackPoint p : data.points) {
            minLat = Math.min(minLat, p.lat); maxLat = Math.max(maxLat, p.lat);
            minLon = Math.min(minLon, p.lon); maxLon = Math.max(maxLon, p.lon);
        }
        plan.cLat = (minLat + maxLat) / 2;
        plan.cLon = (minLon + maxLon) / 2;
        double span = Math.max(maxLat - minLat, (maxLon - minLon) * Math.cos(Math.toRadians(plan.cLat)));
        int z = 18;
        for (; z >= 3; z--) {
            double px = span / 360.0 * TILE * (1 << z);
            if (px < IMG_W * FIT_FRACTION) break;
        }
        plan.z = Math.max(3, Math.min(19, z));
        return plan;
    }

    /**
     * 该视野在缩放 z 下需要的瓦片编号范围：返回 {x0, y0, x1, y1}（闭区间）。
     * x 为原始（可能越界，调用方按 (x % n + n) % n 取模），y 越界（<0 或 >= n）的瓦片应跳过。
     */
    public int[] tileRange(int w, int h) {
        double cwx = worldX(cLon, z), cwy = worldY(cLat, z);
        double left = cwx - w / 2.0, top = cwy - h / 2.0;
        return new int[]{
                (int) Math.floor(left / TILE), (int) Math.floor(top / TILE),
                (int) Math.floor((left + w) / TILE), (int) Math.floor((top + h) / TILE)
        };
    }

    public static double worldX(double lon, int z) {
        return (lon + 180.0) / 360.0 * TILE * (1 << z);
    }

    public static double worldY(double lat, int z) {
        double rad = Math.max(-85.05112878, Math.min(85.05112878, lat)) * Math.PI / 180.0;
        return (1.0 - Math.log(Math.tan(rad) + 1.0 / Math.cos(rad)) / Math.PI) / 2.0
                * TILE * (1 << z);
    }
}
