package com.gpshp.tracker;

/**
 * v1.8.2 瓦片预下载范围规划（纯逻辑，方便单元测试）。
 *
 * 规则：
 * - 正常缩放时，预下载周边「全部缩放级别」（Z3–Z19）的瓦片，便于离线查看不同缩放级别；
 * - 缩小到国家 / 大陆级（Z ≤ 5，整屏可覆盖约 45° 经度）时，只下载当前缩放级别，
 *   避免在极低缩放级别下为了覆盖整个屏幕而把全世界都排进下载队列。
 */
public final class TilePlan {
    public static final int MIN_ZOOM = 3;
    public static final int MAX_ZOOM = 19;
    /** Z≤5：在常见手机屏幕上约覆盖 45° 以上经度，属于国家 / 大陆级视野。 */
    public static final int COUNTRY_LEVEL_MAX_ZOOM = 5;

    private TilePlan() { }

    public static int clampZoom(int zoom) {
        return Math.max(MIN_ZOOM, Math.min(MAX_ZOOM, zoom));
    }

    /** 当前缩放是否属于「国家 / 大陆级」视野（只下当前级别）。 */
    public static boolean isCountryLevelZoom(int zoom) {
        return clampZoom(zoom) <= COUNTRY_LEVEL_MAX_ZOOM;
    }

    /** 需要预下载的缩放级别：国家 / 大陆级只返回当前级别；其他返回 Z3–Z19 全部级别。 */
    public static int[] levels(int currentZoom) {
        int cz = clampZoom(currentZoom);
        if (cz <= COUNTRY_LEVEL_MAX_ZOOM) return new int[]{cz};
        int count = MAX_ZOOM - MIN_ZOOM + 1;
        int[] out = new int[count];
        for (int i = 0; i < count; i++) out[i] = MIN_ZOOM + i;
        return out;
    }
}
