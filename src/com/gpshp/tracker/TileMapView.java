package com.gpshp.tracker;

import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PointF;
import android.graphics.RectF;
import android.os.AsyncTask;
import android.os.Environment;
import android.util.AttributeSet;
import android.util.LruCache;
import android.view.MotionEvent;
import android.view.View;

import java.io.BufferedInputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * 免费 OSM 瓦片地图 + 红线轨迹绘制 + 右上角账户与坐标轴信息浮层。
 * 无网络时自动降级为经纬网格底图，红线轨迹始终可见。
 */
public class TileMapView extends View {
    private static final int TILE = 256;
    private static final int RED = Color.parseColor("#E53935");
    private static final String[] TILE_HOSTS = {
            "https://tile.openstreetmap.org/",
            "https://a.tile.openstreetmap.org/",
            "https://b.tile.openstreetmap.org/"
    };
    /** 底图模式：0 街道地图（OSM），1 卫星影像（Esri World Imagery，免费且无需 API Key）。 */
    public static final int MAP_STREET = 0;
    public static final int MAP_SATELLITE = 1;
    /** 活动图 PNG 尺寸与地图区域（统一由 ExportPlan 定义，导出视野计算与渲染共用）。 */
    static final int EXPORT_W = ExportPlan.IMG_W, EXPORT_H = ExportPlan.IMG_H,
            EXPORT_HEADER = ExportPlan.HEADER_H, EXPORT_MAP_H = ExportPlan.MAP_H;
    private static final String[] SAT_HOSTS = {
            "https://server.arcgisonline.com/ArcGIS/rest/services/World_Imagery/MapServer/tile/",
            "https://services.arcgisonline.com/ArcGIS/rest/services/World_Imagery/MapServer/tile/"
    };

    // 复用所有 Paint 对象，避免缩放/拖动时每帧分配导致 GC 卡顿
    private static final Paint TILE_PAINT = new Paint(Paint.ANTI_ALIAS_FLAG);
    private static final Paint BG_PAINT = colorPaint(Color.parseColor("#EAEFF3"));
    private static final Paint OUTLINE_PAINT = strokePaint(Color.WHITE, 14f);
    private static final Paint LINE_PAINT = strokePaint(RED, 9f);
    private static final Paint DOT_PAINT = new Paint(Paint.ANTI_ALIAS_FLAG);
    private static final Paint ARROW_PAINT = colorPaint(Color.parseColor("#1E88E5"));
    // v1.7.2 绑定手环/手表的黄色示意箭头（RSSI 距离示意，非真实方位）
    private static final Paint COMPANION_ARROW_PAINT = colorPaint(Color.parseColor("#FFD54F"));
    private static final Paint COMPANION_ARROW_OUTLINE = strokePaint(Color.parseColor("#7A4F00"), 3f);
    private static final Paint COMPANION_LABEL_BG = colorPaint(Color.parseColor("#DD1F1A12"));
    private static final Paint COMPANION_LABEL_TITLE = textPaint(Color.parseColor("#FFE082"), 30f, true);
    private static final Paint COMPANION_LABEL_SUB = textPaint(Color.parseColor("#FFF3CD"), 24f, false);
    private static final Paint GRID_PAINT = strokePaint(Color.parseColor("#D5DDE4"), 1f);
    private static final Paint GRID_TEXT_PAINT = textPaint(Color.parseColor("#9AA7B2"), 18f, false);
    private static final Paint OVERLAY_BG = colorPaint(Color.parseColor("#B8212121"));
    private static final Paint OVERLAY_BG_HI = colorPaint(Color.parseColor("#CCB71C1C"));
    private static final Paint OVERLAY_TITLE = textPaint(Color.WHITE, 24f, true);
    private static final Paint OVERLAY_INFO = textPaint(Color.parseColor("#EEEEEE"), 19f, false);
    private static final Paint OVERLAY_SUB = textPaint(Color.parseColor("#FFCDD2"), 17f, false);
    private static final Paint LEGEND_BG = colorPaint(Color.parseColor("#B8212121"));
    private static final Paint LEGEND_LINE = strokePaint(RED, 7f);
    private static final Paint LEGEND_TEXT = textPaint(Color.WHITE, 19f, false);
    private static final Paint CREDIT_LIGHT = textPaint(Color.parseColor("#E6FFFFFF"), 15f, false);
    private static final Paint CREDIT_DARK = textPaint(Color.parseColor("#CC37474F"), 15f, false);
    // v1.9.0 夜间模式配色（仅屏幕显示生效；活动图导出固定走日间配色）
    private static final Paint NIGHT_BG = colorPaint(Color.parseColor("#12161C"));
    private static final Paint NIGHT_GRID = strokePaint(Color.parseColor("#2A3340"), 1f);
    private static final Paint NIGHT_GRID_TEXT = textPaint(Color.parseColor("#5B6B7C"), 18f, false);
    private static final Paint NIGHT_OVERLAY_BG = colorPaint(Color.parseColor("#CC0E1116"));
    private static final Paint NIGHT_OVERLAY_BG_HI = colorPaint(Color.parseColor("#CC8E1B1B"));
    private static final Paint NIGHT_OVERLAY_SUB = textPaint(Color.parseColor("#FFB3B8"), 17f, false);
    private static final Paint NIGHT_SCRIM = colorPaint(Color.parseColor("#7A0A1018"));
    private static volatile boolean nightMode = false;
    private static final android.graphics.Rect FB_SRC = new android.graphics.Rect();
    private static final android.graphics.Rect FB_DST = new android.graphics.Rect();
    // v1.9.1 实验性功能：周围广播设备的彩色箭头（仅屏幕显示，不进入活动图导出）
    private List<NearbyArrow> nearbyArrows = new ArrayList<>();
    private static final Paint NEARBY_ARROW_PAINT = new Paint(Paint.ANTI_ALIAS_FLAG);
    private static final Paint NEARBY_NAME_STROKE = new Paint(Paint.ANTI_ALIAS_FLAG);
    private static final Paint NEARBY_NAME_FILL = new Paint(Paint.ANTI_ALIAS_FLAG);
    static {
        CREDIT_LIGHT.setShadowLayer(4f, 0f, 1f, Color.parseColor("#99000000"));
        CREDIT_DARK.setShadowLayer(3f, 0f, 1f, Color.parseColor("#CCFFFFFF"));
        TILE_PAINT.setFilterBitmap(true);
        NEARBY_ARROW_PAINT.setStyle(Paint.Style.FILL);
        NEARBY_NAME_STROKE.setStyle(Paint.Style.STROKE);
        NEARBY_NAME_STROKE.setStrokeWidth(4f);
        NEARBY_NAME_STROKE.setColor(Color.parseColor("#D9000000"));
        NEARBY_NAME_STROKE.setTextAlign(Paint.Align.CENTER);
        NEARBY_NAME_STROKE.setFakeBoldText(true);
        NEARBY_NAME_STROKE.setStrokeJoin(Paint.Join.ROUND);
        NEARBY_NAME_FILL.setStyle(Paint.Style.FILL);
        NEARBY_NAME_FILL.setTextAlign(Paint.Align.CENTER);
        NEARBY_NAME_FILL.setFakeBoldText(true);
    }

    /** v1.9.1 实验性功能：地图上显示的周围广播设备（与本机箭头同形状，颜色按光谱色相区分）。 */
    public static class NearbyArrow {
        public String name;
        public double lat, lon;
        /** 对方手机朝向（度，0=北）；无方位时为 0。 */
        public float bearing;
        /** 光谱色相 0-359。 */
        public int hue;
    }
    // 速度着色：慢蓝 / 步行绿 / 快橙 / 很快红（白描边共用 OUTLINE_PAINT）
    private static final Paint SPEED_SLOW = strokePaint(Color.parseColor("#1E88E5"), 9f);
    private static final Paint SPEED_WALK = strokePaint(Color.parseColor("#43A047"), 9f);
    private static final Paint SPEED_FAST = strokePaint(Color.parseColor("#FB8C00"), 9f);
    private static final Paint SPEED_FASTER = strokePaint(Color.parseColor("#E53935"), 9f);

    private static Paint colorPaint(int color) {
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        p.setColor(color);
        p.setStyle(Paint.Style.FILL);
        return p;
    }
    private static Paint strokePaint(int color, float width) {
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        p.setColor(color);
        p.setStyle(Paint.Style.STROKE);
        p.setStrokeWidth(width);
        p.setStrokeCap(Paint.Cap.ROUND);
        p.setStrokeJoin(Paint.Join.ROUND);
        return p;
    }
    private static Paint textPaint(int color, float size, boolean bold) {
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        p.setColor(color);
        p.setTextSize(size);
        p.setFakeBoldText(bold);
        return p;
    }

    /** v1.9.0 夜间模式开关：压暗底图、换深色浮层配色，仅影响屏幕显示。 */
    public static void setNightMode(boolean on) { nightMode = on; }

    public static boolean isNightMode() { return nightMode; }

    // 轨迹 Path 缓存：相对首个轨迹点做偏移，避免 Z19 下 float 世界坐标精度丢失
    private final Path worldPath = new Path();
    private int cachedPathZoom = -1, cachedPathSize = -1;
    private double cachedLastLat = Double.NaN, cachedLastLon = Double.NaN;
    private double pathBaseX = 0, pathBaseY = 0;

    private List<TrackPoint> points = new ArrayList<>();
    private TrackPoint currentLocation;
    // v1.7.2 心率设备（手环/手表）RSSI 距离示意状态：仅连接成功且收到心率广播时显示
    private boolean companionConnected = false;
    private String companionName = "";
    private double companionDistM = -1;
    private String companionRange = "";
    private float bearing = 0f;
    private static final String PREF_STATE = "gpshp_state";
    private static final String KEY_LAST_FIX_LAT = "last_fix_lat";
    private static final String KEY_LAST_FIX_LON = "last_fix_lon";
    /** 默认中心仍为北京；若本机有上次定位记录，init() 会改用它，避免冷启动总是先看到北京。 */
    private double centerLat = 39.9042;
    private double centerLon = 116.4074;
    private int zoom = 13;
    private boolean follow = true;
    /** v1.8.2 首次定位前的持久提示：定位成功后由 appendPoint/setLocation 自动清除。 */
    private String locatingHint = "";

    private String accountName = "GPSHP 用户";
    private String accountId = "";
    private int gpsSats = 0;
    private int beidouSats = 0;
    private String providerText = "等待定位";
    private String saveNotice = "";
    private long noticeUntil = 0;
    private boolean highlightInfo = false;
    private boolean speedColorMode = false;
    private float replayFraction = 1f;

    private float lastTouchX, lastTouchY;
    private float lastSpan = 0;
    private boolean dragging = false;
    private long lastTapTime = 0;

    public TileMapView(Context c) { super(c); init(); }
    public TileMapView(Context c, AttributeSet a) { super(c, a); init(); }
    public TileMapView(Context c, AttributeSet a, int def) { super(c, a, def); init(); }

    private void init() {
        setBackgroundColor(Color.parseColor("#EAEFF3"));
        setClickable(true);
        // v1.8.2 冷启动默认中心：优先上次最后定位位置，没有记录时才回退北京
        try {
            SharedPreferences sp = getContext().getSharedPreferences(PREF_STATE, Context.MODE_PRIVATE);
            double lat = parseDouble(sp.getString(KEY_LAST_FIX_LAT, ""), Double.NaN);
            double lon = parseDouble(sp.getString(KEY_LAST_FIX_LON, ""), Double.NaN);
            if (isValidGeo(lat, lon)) {
                centerLat = lat;
                centerLon = lon;
            }
        } catch (Throwable ignored) { }
    }

    /** 经纬度是否合法（用于上次定位与默认中心校验）。 */
    public static boolean isValidGeo(double lat, double lon) {
        return !Double.isNaN(lat) && !Double.isNaN(lon)
                && !Double.isInfinite(lat) && !Double.isInfinite(lon)
                && lat >= -90.0 && lat <= 90.0 && lon >= -180.0 && lon <= 180.0;
    }

    private static double parseDouble(String s, double fallback) {
        if (s == null || s.length() == 0) return fallback;
        try { return Double.parseDouble(s); } catch (Throwable t) { return fallback; }
    }

    /** 记住最后一次有效定位（只存本机 SharedPreferences，不联网、不写 .data 以外任何地方）。 */
    public static void saveLastFix(Context ctx, double lat, double lon) {
        if (ctx == null || !isValidGeo(lat, lon)) return;
        try {
            ctx.getApplicationContext().getSharedPreferences(PREF_STATE, Context.MODE_PRIVATE)
                    .edit()
                    .putString(KEY_LAST_FIX_LAT, Double.toString(lat))
                    .putString(KEY_LAST_FIX_LON, Double.toString(lon))
                    .apply();
        } catch (Throwable ignored) { }
    }

    public void setTrack(GpshpData data) { setTrack(data, false); }

    /** fit=true 时（加载历史记录）自动居中并缩放，确保整条红线一定出现在视野内。 */
    public void setTrack(GpshpData data, boolean fit) {
        points.clear();
        if (fit) clearHrCompanionInternal();
        if (data != null && data.points != null) points.addAll(data.points);
        cachedPathZoom = -1;
        cachedPathSize = -1;
        cachedLastLat = Double.NaN;
        cachedLastLon = Double.NaN;
        if (!points.isEmpty()) {
            currentLocation = points.get(points.size() - 1);
            if (fit) {
                fitTrack();
            } else if (follow) {
                centerOn(currentLocation.lat, currentLocation.lon, false);
            }
        }
        invalidate();
    }

    /** 按轨迹范围自动计算中心点与缩放级别，并恢复跟随。 */
    public void fitTrack() {
        if (points.isEmpty()) return;
        double minLat = 90, maxLat = -90, minLon = 180, maxLon = -180;
        for (TrackPoint p : points) {
            minLat = Math.min(minLat, p.lat); maxLat = Math.max(maxLat, p.lat);
            minLon = Math.min(minLon, p.lon); maxLon = Math.max(maxLon, p.lon);
        }
        double cLat = (minLat + maxLat) / 2;
        double cLon = (minLon + maxLon) / 2;
        double span = Math.max(maxLat - minLat, (maxLon - minLon) * Math.cos(Math.toRadians(cLat)));
        int w = Math.max(1, getWidth()), h = Math.max(1, getHeight());
        int target = (int) Math.max(80, Math.min(w, h) * 0.72);
        int z = 19;
        for (; z >= 3; z--) {
            double px = span / 360.0 * TILE * (1 << z);
            if (px < target) break;
        }
        zoom = Math.max(3, Math.min(19, z));
        follow = true;
        centerOn(cLat, cLon, false);
        invalidate();
    }

    /** 实时追加一个定位点并立即刷新红线，避免等保存后才显示轨迹。 */
    public void appendPoint(TrackPoint p, float newBearing, boolean autoCenter) {
        if (p == null) return;
        points.add(p);
        currentLocation = p;
        bearing = newBearing;
        locatingHint = "";
        if (autoCenter && follow) centerOn(p.lat, p.lon, false);
        invalidate();
    }

    public void clearTrack() {
        points.clear();
        clearHrCompanionInternal();
        locatingHint = "";
        cachedPathZoom = -1;
        cachedPathSize = -1;
        cachedLastLat = Double.NaN;
        cachedLastLon = Double.NaN;
        invalidate();
    }

    public List<TrackPoint> getTrack() { return points; }

    public void setAccount(String name, String id) {
        this.accountName = name == null || name.length() == 0 ? "GPSHP 用户" : name;
        this.accountId = id == null ? "" : id;
        invalidate();
    }

    /**
     * 设置绑定的 BLE 心率设备（手环/手表）在地图上的黄色示意箭头。
     * 距离仅按蓝牙 RSSI 粗估，BLE 没有方向能力：箭头只表示“设备在附近的大致距离”，不代表方位。
     * 传入 connected=false 或调用 clearHrCompanion() 隐藏。
     */
    public void setHrCompanion(String name, double distM, String range) {
        boolean changed = !companionConnected
                || !eq(companionName, name)
                || Math.abs(companionDistM - distM) > 0.01
                || !eq(companionRange, range);
        companionConnected = true;
        companionName = name == null ? "" : name;
        companionDistM = distM;
        companionRange = range == null ? "" : range;
        if (changed) invalidate();
    }

    public void clearHrCompanion() {
        boolean had = companionConnected;
        clearHrCompanionInternal();
        if (had) invalidate();
    }

    private void clearHrCompanionInternal() {
        companionConnected = false;
        companionName = "";
        companionDistM = -1;
        companionRange = "";
    }

    private static boolean eq(String a, String b) {
        return a == null ? b == null : a.equals(b);
    }

    /** v1.9.1 实验性功能：更新地图上周围广播设备的彩色箭头列表（只更新变化的帧）。 */
    public void setNearbyArrows(List<NearbyArrow> list) {
        List<NearbyArrow> copy = new ArrayList<>();
        if (list != null) {
            for (NearbyArrow a : list) {
                if (a == null) continue;
                NearbyArrow c = new NearbyArrow();
                c.name = a.name;
                c.lat = a.lat;
                c.lon = a.lon;
                c.bearing = a.bearing;
                c.hue = a.hue;
                copy.add(c);
            }
        }
        boolean changed = copy.size() != nearbyArrows.size();
        if (!changed) {
            for (int i = 0; i < copy.size(); i++) {
                NearbyArrow a = copy.get(i), b = nearbyArrows.get(i);
                if (!eq(a.name, b.name) || a.lat != b.lat || a.lon != b.lon
                        || a.bearing != b.bearing || a.hue != b.hue) {
                    changed = true;
                    break;
                }
            }
        }
        if (!changed) return;
        nearbyArrows = copy;
        invalidate();
    }

    public void clearNearbyArrows() {
        if (nearbyArrows.isEmpty()) return;
        nearbyArrows = new ArrayList<>();
        invalidate();
    }

    public int nearbyArrowCount() { return nearbyArrows.size(); }

    public void setSatellites(int gps, int beidou, String provider) {
        this.gpsSats = gps;
        this.beidouSats = beidou;
        this.providerText = provider;
        invalidate();
    }

    public void setLocation(TrackPoint p, float bearing, boolean autoCenter) {
        this.currentLocation = p;
        this.bearing = bearing;
        if (p != null) {
            locatingHint = "";
            if (autoCenter && follow) centerOn(p.lat, p.lon, false);
        }
        invalidate();
    }

    /** 单独刷新蓝色方位箭头朝向（罗盘高频更新，不追加轨迹点）。 */
    public void setBearing(float newBearing) {
        this.bearing = newBearing;
        invalidate();
    }

    public void setFollow(boolean f) { this.follow = f; }
    public boolean isFollow() { return follow; }

    /** 速度着色：按每段速度着色（蓝慢→绿步行→橙→红快），关闭恢复红线。 */
    public void setSpeedColorMode(boolean on) {
        this.speedColorMode = on;
        invalidate();
    }
    public boolean isSpeedColorMode() { return speedColorMode; }

    /**
     * 回放进度 0..1：只绘制前 fraction 比例的轨迹点，并把地图移到回放位置。
     * fraction >= 1 时显示完整轨迹。
     */
    public void setReplayFraction(float fraction) {
        replayFraction = Math.max(0f, Math.min(1f, fraction));
        if (replayFraction < 1f && !points.isEmpty()) {
            int idx = (int) Math.min(points.size() - 1, Math.max(0, Math.floor(replayFraction * (points.size() - 1))));
            TrackPoint p = points.get(idx);
            currentLocation = p;
            if (follow) centerOn(p.lat, p.lon, false);
        } else if (replayFraction >= 1f && !points.isEmpty()) {
            currentLocation = points.get(points.size() - 1);
            if (follow) centerOn(currentLocation.lat, currentLocation.lon, false);
        }
        invalidate();
    }
    public float getReplayFraction() { return replayFraction; }

    /**
     * 手动预缓存当前区域周边瓦片到磁盘（radius 为每级瓦片半径）。
     * v1.8.2 起：正常缩放时下载周边 Z3–Z19 全部缩放级别；国家 / 大陆级缩放只下载当前级别。
     */
    public int startPrecache(int radiusTiles) {
        int z = TilePlan.clampZoom(zoom);
        return TileCache.precache(z, centerLat, centerLon, Math.max(1, radiusTiles));
    }

    /** 按当前屏幕视野（外扩 pad 圈）补齐当前模式、当前缩放级别的缺失瓦片；返回需下载数量。 */
    public int startPrecacheVisible(int pad) {
        int w = getWidth(), h = getHeight();
        if (w <= 0 || h <= 0) return 0;
        return TileCache.precacheVisible(w, h, zoom, centerLat, centerLon, Math.max(0, pad));
    }
    public static boolean isPrecaching() { return TileCache.isPrecaching(); }
    public static void setMapMode(int mode) { TileCache.setMode(mode); }
    public static int getMapMode() { return TileCache.getMode(); }
    public static String mapModeName() {
        return TileCache.getMode() == MAP_SATELLITE ? "卫星影像" : "街道地图";
    }
    public static String precacheProgress() { return TileCache.precacheProgressText(); }
    /** 活动图导出前补齐底图瓦片时的进度文字（如「正在下载卫星影像底图 3/12 块」）。 */
    public static String exportBaseProgress() { return TileCache.exportProgressText(); }
    /** 活动图导出前补齐底图瓦片：返回仍缺失的瓦片数（0 完整，-1 目录不可写，-2 已有任务在跑）。阻塞，须在后台线程调用。 */
    public static int ensureExportBaseMap(GpshpData data) {
        if (data == null || data.points == null || data.points.isEmpty()) return 0;
        ExportPlan plan = ExportPlan.compute(data);
        return TileCache.ensureForExport(TileCache.getMode(), plan.z, plan.cLat, plan.cLon,
                EXPORT_W, EXPORT_MAP_H);
    }
    public static long tileCacheBytes() { return TileCache.cacheSizeBytes(); }
    public static int clearTileCache() { return TileCache.clearDiskCache(); }
    public static int cachedTileCount() { return TileCache.cachedTileCount(); }
    public int gpsCount() { return gpsSats; }
    public int beidouCount() { return beidouSats; }

    public void setSaveNotice(String text) {
        this.saveNotice = text;
        this.noticeUntil = System.currentTimeMillis() + 6000;
        this.highlightInfo = true;
        invalidate();
    }

    /** v1.8.2 首次定位前持续显示“正在搜索卫星，定位后自动跳转”，首个定位点到达后自动消失。 */
    public void setLocatingHint(String text) {
        this.locatingHint = text == null ? "" : text;
        invalidate();
    }

    private String activeNotice() {
        long now = System.currentTimeMillis();
        if (now < noticeUntil && saveNotice != null && saveNotice.length() > 0) return saveNotice;
        return locatingHint == null ? "" : locatingHint;
    }

    private boolean isNoticeHighlighted() {
        long now = System.currentTimeMillis();
        return (highlightInfo && now < noticeUntil)
                || (locatingHint != null && locatingHint.length() > 0);
    }

    public void centerOn(double lat, double lon, boolean refresh) {
        this.centerLat = lat;
        this.centerLon = lon;
        if (refresh) invalidate();
    }

    public void zoomBy(int delta) {
        zoom = Math.max(3, Math.min(19, zoom + delta));
        invalidate();
    }

    public int getZoom() { return zoom; }
    public double getCenterLat() { return centerLat; }
    public double getCenterLon() { return centerLon; }

    private static double worldX(double lon, int z) {
        return (lon + 180.0) / 360.0 * TILE * (1 << z);
    }

    private static double worldY(double lat, int z) {
        double rad = Math.max(-85.05112878, Math.min(85.05112878, lat)) * Math.PI / 180.0;
        return (1.0 - Math.log(Math.tan(rad) + 1.0 / Math.cos(rad)) / Math.PI) / 2.0
                * TILE * (1 << z);
    }

    private static double lonFromWorldX(double x, int z) {
        return x / (TILE * (1 << z)) * 360.0 - 180.0;
    }

    private static double latFromWorldY(double y, int z) {
        double n = Math.PI - 2.0 * Math.PI * y / (TILE * (1 << z));
        return 180.0 / Math.PI * Math.atan(0.5 * (Math.exp(n) - Math.exp(-n)));
    }

    private static PointF toScreen(double lat, double lon, int w, int h, int z,
                                   double cwx, double cwy) {
        return new PointF(
                (float) (w / 2.0 + worldX(lon, z) - cwx),
                (float) (h / 2.0 + worldY(lat, z) - cwy));
    }

    private void ensureWorldPath(int z) {
        int n = points.size();
        TrackPoint last = n > 0 ? points.get(n - 1) : null;
        double lastLat = last == null ? Double.NaN : last.lat;
        double lastLon = last == null ? Double.NaN : last.lon;
        if (z == cachedPathZoom && n == cachedPathSize
                && lastLat == cachedLastLat && lastLon == cachedLastLon) return;
        worldPath.reset();
        if (n > 0) {
            pathBaseX = worldX(points.get(0).lon, z);
            pathBaseY = worldY(points.get(0).lat, z);
            for (TrackPoint tp : points) {
                float x = (float) (worldX(tp.lon, z) - pathBaseX);
                float y = (float) (worldY(tp.lat, z) - pathBaseY);
                if (worldPath.isEmpty()) worldPath.moveTo(x, y);
                else worldPath.lineTo(x, y);
            }
        } else {
            pathBaseX = 0;
            pathBaseY = 0;
        }
        cachedPathZoom = z;
        cachedPathSize = n;
        cachedLastLat = lastLat;
        cachedLastLon = lastLon;
    }

    @Override
    protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        int w = getWidth(), h = getHeight();
        if (w <= 0 || h <= 0) return;
        ensureWorldPath(zoom);
        if (replayFraction < 1f && !points.isEmpty()) {
            int n = points.size();
            int idx = (int) Math.min(n, Math.max(1, Math.round(replayFraction * n)));
            List<TrackPoint> shown = new ArrayList<>(points.subList(0, idx));
            render(canvas, w, h, shown, centerLat, centerLon, zoom,
                    currentLocation, bearing, true, accountName, accountId,
                    gpsSats, beidouSats, providerText,
                    activeNotice(), isNoticeHighlighted(),
                    null, 0, 0, speedColorMode, nightMode);
            return;
        }
        render(canvas, w, h, points, centerLat, centerLon, zoom,
                currentLocation, bearing, true, accountName, accountId,
                gpsSats, beidouSats, providerText,
                activeNotice(), isNoticeHighlighted(),
                worldPath, pathBaseX, pathBaseY, speedColorMode, nightMode);
        // v1.7.2 绑定设备的黄色箭头（仅实时屏幕显示，不进入活动图导出）
        if (companionConnected && currentLocation != null) {
            drawHrCompanion(canvas, w, h, worldX(centerLon, zoom), worldY(centerLat, zoom));
        }
        // v1.9.1 实验性功能：周围广播设备的彩色箭头 + 昵称（仅实时屏幕显示）
        if (!nearbyArrows.isEmpty()) {
            drawNearbyArrows(canvas, w, h, worldX(centerLon, zoom), worldY(centerLat, zoom));
        }
    }

    /** 绘制周围广播设备的彩色箭头（与本机箭头同形状同大小，光谱色相区分）+ 下方昵称。 */
    private void drawNearbyArrows(Canvas canvas, int w, int h, double cwx, double cwy) {
        if (nearbyArrows.isEmpty()) return;
        float u = Math.max(1f, getResources().getDisplayMetrics().density);
        for (NearbyArrow a : nearbyArrows) {
            if (!isValidGeo(a.lat, a.lon)) continue;
            PointF s = toScreen(a.lat, a.lon, w, h, zoom, cwx, cwy);
            if (s.x < -40f || s.x > w + 40f || s.y < -40f || s.y > h + 40f) continue;
            int hue = ((a.hue % 360) + 360) % 360;
            int color = Color.HSVToColor(new float[]{hue, 0.9f, 0.95f});
            NEARBY_ARROW_PAINT.setColor(color);
            canvas.save();
            canvas.translate(s.x, s.y);
            canvas.rotate(a.bearing);
            Path tri = new Path();
            tri.moveTo(0, -26f);
            tri.lineTo(16f, 16f);
            tri.lineTo(0, 8f);
            tri.lineTo(-16f, 16f);
            tri.close();
            canvas.drawPath(tri, NEARBY_ARROW_PAINT);
            canvas.restore();
            // 中心小圆点与本机箭头一致（白圈 + 设备色）
            drawDot(canvas, s.x, s.y, 8f, color, Color.WHITE);
            // 箭头下方跟名字（先描边再填充，浅色地图上也清晰）
            String label = a.name == null ? "" : a.name.trim();
            if (label.isEmpty()) label = "GPSHP 用户";
            if (label.length() > 12) label = label.substring(0, 11) + "…";
            float textSize = 12f * u;
            NEARBY_NAME_STROKE.setTextSize(textSize);
            NEARBY_NAME_FILL.setTextSize(textSize);
            NEARBY_NAME_FILL.setColor(color);
            float ty = s.y + 32f * u;
            if (ty > h - 6f * u) ty = s.y - 30f * u;
            float tx = Math.max(36f * u, Math.min(w - 36f * u, s.x));
            canvas.drawText(label, tx, ty, NEARBY_NAME_STROKE);
            canvas.drawText(label, tx, ty, NEARBY_NAME_FILL);
        }
    }

    /** 绘制绑定手环/手表的黄色示意箭头与距离标签（固定偏移，非真实方位）。 */
    private void drawHrCompanion(Canvas canvas, int w, int h, double cwx, double cwy) {
        PointF s = toScreen(currentLocation.lat, currentLocation.lon, w, h, zoom, cwx, cwy);
        if (s.x < -80 || s.x > w + 80 || s.y < -80 || s.y > h + 80) return;
        float u = Math.max(1f, getResources().getDisplayMetrics().density);
        double dist = companionDistM > 0 ? companionDistM : 0;
        // 视觉偏移随估算距离略增：只是示意“在附近”，绝非方位角（BLE 无法测向）
        float offDp = 26f + (float) Math.min(46f, dist * 3.5f);
        float dx = s.x + offDp * u * 0.72f;
        float dy = s.y - offDp * u * 0.72f;
        float edge = 46f * u;
        dx = Math.max(edge, Math.min(w - edge, dx));
        dy = Math.max(edge, Math.min(h - edge, dy));

        // 黄色箭头：固定朝上
        canvas.save();
        canvas.translate(dx, dy);
        Path tri = new Path();
        tri.moveTo(0, -14f * u);
        tri.lineTo(9f * u, 10f * u);
        tri.lineTo(0, 5f * u);
        tri.lineTo(-9f * u, 10f * u);
        tri.close();
        COMPANION_ARROW_OUTLINE.setStrokeWidth(2.5f * u);
        canvas.drawPath(tri, COMPANION_ARROW_OUTLINE);
        canvas.drawPath(tri, COMPANION_ARROW_PAINT);
        canvas.restore();

        // 标签：设备名 + 距离区间 + 明确标注“非方位”
        String rawName = companionName == null ? "" : companionName.trim();
        if (rawName.isEmpty() || BleHrClient.UNNAMED_DEVICE.equals(rawName)) rawName = "手环/手表";
        if (rawName.length() > 12) rawName = rawName.substring(0, 11) + "…";
        String range = companionRange == null || companionRange.isEmpty() ? "距离估算中" : companionRange;
        String line1 = rawName + " · " + range;
        String line2 = "蓝牙距离示意 · 非方位";
        COMPANION_LABEL_TITLE.setTextSize(11f * u);
        COMPANION_LABEL_SUB.setTextSize(9f * u);
        float pad = 7f * u, gap = 4f * u, lineH = 14f * u;
        float w1 = COMPANION_LABEL_TITLE.measureText(line1);
        float w2 = COMPANION_LABEL_SUB.measureText(line2);
        float boxW = Math.max(w1, w2) + pad * 2f;
        float boxH = pad * 2f + lineH + gap + lineH;
        float bx = dx + 15f * u;
        if (bx + boxW > w - 8f * u) bx = dx - 15f * u - boxW;
        if (bx < 8f * u) bx = 8f * u;
        float by = dy - boxH / 2f;
        if (by < 8f * u) by = 8f * u;
        if (by + boxH > h - 8f * u) by = h - 8f * u - boxH;
        RectF box = new RectF(bx, by, bx + boxW, by + boxH);
        canvas.drawRoundRect(box, 6f * u, 6f * u, COMPANION_LABEL_BG);
        COMPANION_ARROW_OUTLINE.setStrokeWidth(1.2f * u);
        canvas.drawRoundRect(box, 6f * u, 6f * u, COMPANION_ARROW_OUTLINE);
        canvas.drawText(line1, bx + pad, by + pad + 11f * u, COMPANION_LABEL_TITLE);
        canvas.drawText(line2, bx + pad, by + pad + lineH + gap + 9.5f * u, COMPANION_LABEL_SUB);
    }

    /** 共用的地图渲染：屏幕视图与 PNG 活动图导出都使用此逻辑。 */
    public static void render(Canvas canvas, int w, int h, List<TrackPoint> pts,
                              double cLat, double cLon, int z,
                              TrackPoint current, float bearing,
                              boolean drawOverlay, String accName, String accId,
                              int gpsSats, int beidouSats, String provider,
                              String saveNotice, boolean highlight) {
        render(canvas, w, h, pts, cLat, cLon, z, current, bearing, drawOverlay,
                accName, accId, gpsSats, beidouSats, provider, saveNotice, highlight, null, 0, 0, false,
                nightMode);
    }

    private static void render(Canvas canvas, int w, int h, List<TrackPoint> pts,
                               double cLat, double cLon, int z,
                               TrackPoint current, float bearing,
                               boolean drawOverlay, String accName, String accId,
                               int gpsSats, int beidouSats, String provider,
                               String saveNotice, boolean highlight, Path cachedPath,
                               double baseX, double baseY, boolean speedColored, boolean night) {
        double cwx = worldX(cLon, z);
        double cwy = worldY(cLat, z);
        canvas.drawColor(night ? NIGHT_BG.getColor() : BG_PAINT.getColor());

        // 1. 免费 OSM 瓦片底图
        int maxTile = 1 << z;
        double leftWorld = cwx - w / 2.0;
        double topWorld = cwy - h / 2.0;
        int x0 = (int) Math.floor(leftWorld / TILE);
        int y0 = (int) Math.floor(topWorld / TILE);
        int x1 = (int) Math.floor((leftWorld + w) / TILE);
        int y1 = (int) Math.floor((topWorld + h) / TILE);
        int modeNow = TileCache.getMode();
        int drawn = 0, total = 0;
        for (int x = x0; x <= x1; x++) {
            for (int y = y0; y <= y1; y++) {
                if (y < 0 || y >= maxTile) continue;
                total++;
                int tx = ((x % maxTile) + maxTile) % maxTile;
                Bitmap bmp = TileCache.get(modeNow, z, tx, y);
                float dx = (float) (x * TILE - leftWorld);
                float dy = (float) (y * TILE - topWorld);
                if (bmp != null) {
                    canvas.drawBitmap(bmp, dx, dy, TILE_PAINT);
                    drawn++;
                } else if (drawTileFallback(canvas, modeNow, z, tx, y, dx, dy)) {
                    // 当前级别瓦片未就绪：父级放大 / 子级拼合临时垫底，缩放瞬间不再空白
                    drawn++;
                }
            }
        }
        if (night && drawn > 0) canvas.drawRect(0f, 0f, (float) w, (float) h, NIGHT_SCRIM);
        if (drawn < total) drawGrid(canvas, w, h, cLat, cLon, z, night);

        // 2. 红线轨迹（白描边 + 红色主线）：使用世界坐标 Path 缓存，平移时免逐点重算
        if (pts != null && pts.size() > 0) {
            float scale = Math.max(1f, Math.min(2.2f, w / 720f));
            Path path = cachedPath;
            if (path == null) {
                path = new Path();
                for (TrackPoint tp : pts) {
                    float x = (float) worldX(tp.lon, z);
                    float y = (float) worldY(tp.lat, z);
                    if (path.isEmpty()) path.moveTo(x, y);
                    else path.lineTo(x, y);
                }
            }
            OUTLINE_PAINT.setStrokeWidth(14f * scale);
            LINE_PAINT.setStrokeWidth(9f * scale);
            canvas.save();
            canvas.translate((float) (w / 2.0 - cwx + baseX), (float) (h / 2.0 - cwy + baseY));
            canvas.drawPath(path, OUTLINE_PAINT);
            if (!speedColored) {
                canvas.drawPath(path, LINE_PAINT);
            } else {
                // 按速度着色：每段用对应速度的颜色绘制（慢蓝 / 步行绿 / 快橙 / 很快红）
                float lw = 9f * scale;
                SPEED_SLOW.setStrokeWidth(lw);
                SPEED_WALK.setStrokeWidth(lw);
                SPEED_FAST.setStrokeWidth(lw);
                SPEED_FASTER.setStrokeWidth(lw);
                for (int i = 1; i < pts.size(); i++) {
                    TrackPoint a = pts.get(i - 1), b = pts.get(i);
                    float sx0 = (float) (worldX(a.lon, z) - (cachedPath != null ? baseX : 0));
                    float sy0 = (float) (worldY(a.lat, z) - (cachedPath != null ? baseY : 0));
                    float sx1 = (float) (worldX(b.lon, z) - (cachedPath != null ? baseX : 0));
                    float sy1 = (float) (worldY(b.lat, z) - (cachedPath != null ? baseY : 0));
                    Paint sp = b.speed <= 0.5f ? SPEED_SLOW
                            : (b.speed <= 1.8f ? SPEED_WALK
                            : (b.speed <= 3.5f ? SPEED_FAST : SPEED_FASTER));
                    canvas.drawLine(sx0, sy0, sx1, sy1, sp);
                }
            }
            canvas.restore();

            PointF start = toScreen(pts.get(0).lat, pts.get(0).lon, w, h, z, cwx, cwy);
            PointF end = toScreen(pts.get(pts.size() - 1).lat, pts.get(pts.size() - 1).lon, w, h, z, cwx, cwy);
            drawDot(canvas, start.x, start.y, 9f * scale, Color.parseColor("#43A047"), Color.WHITE);
            if (pts.size() > 1) drawDot(canvas, end.x, end.y, 9f * scale, RED, Color.WHITE);
        }

        // 3. 当前位置与方位箭头
        if (current != null) {
            PointF s = toScreen(current.lat, current.lon, w, h, z, cwx, cwy);
            if (s.x > -60 && s.x < w + 60 && s.y > -60 && s.y < h + 60) {
                canvas.save();
                canvas.translate(s.x, s.y);
                canvas.rotate(bearing);
                Path tri = new Path();
                tri.moveTo(0, -26f);
                tri.lineTo(16f, 16f);
                tri.lineTo(0, 8f);
                tri.lineTo(-16f, 16f);
                tri.close();
                canvas.drawPath(tri, ARROW_PAINT);
                canvas.restore();
                drawDot(canvas, s.x, s.y, 8f, Color.parseColor("#1E88E5"), Color.WHITE);
            }
        }

        if (!drawOverlay) return;

        // 4. 右上角账户信息与坐标轴位置浮层
        Paint bg = night ? (highlight ? NIGHT_OVERLAY_BG_HI : NIGHT_OVERLAY_BG)
                : (highlight ? OVERLAY_BG_HI : OVERLAY_BG);
        Paint title = OVERLAY_TITLE;
        Paint info = OVERLAY_INFO;
        Paint sub = night ? NIGHT_OVERLAY_SUB : OVERLAY_SUB;

        String latLon = current != null
                ? String.format(java.util.Locale.US, "LAT %.6f  LON %.6f", current.lat, current.lon)
                : "LAT --.------  LON ---.------";
        String nav = String.format("GPS %d 星 · 北斗 %d 星", gpsSats, beidouSats);
        String subLine = "坐标系 WGS-84 · " + nav
                + (provider != null && provider.length() > 0 ? " · " + provider : "");
        String head = accName + (accId != null && accId.length() > 0 ? "  [" + accId + "]" : "");

        float pad = 18f, line = 29f;
        float noticeW = (saveNotice != null && saveNotice.length() > 0) ? sub.measureText(saveNotice) : 0f;
        float boxW = Math.min(w - 28f, Math.max(330f,
                Math.max(title.measureText(head),
                        Math.max(info.measureText(latLon), info.measureText(subLine))) + pad * 2));
        if (noticeW + pad * 2 > boxW) boxW = Math.min(w - 28f, noticeW + pad * 2);
        float boxH = (saveNotice != null && saveNotice.length() > 0) ? pad * 2 + line * 4 : pad * 2 + line * 3;
        float bx = w - boxW - 14f, by = 14f;
        RectF rect = new RectF(bx, by, bx + boxW, by + boxH);
        canvas.drawRoundRect(rect, 14f, 14f, bg);
        canvas.drawText(head, bx + pad, by + pad + 20f, title);
        canvas.drawText(latLon, bx + pad, by + pad + 20f + line, info);
        canvas.drawText(subLine, bx + pad, by + pad + 20f + line * 2, info);
        if (saveNotice != null && saveNotice.length() > 0) {
            canvas.drawText(saveNotice, bx + pad, by + pad + 20f + line * 3, sub);
        }

        // 5. 左下角图例（红线轨迹 / GPS+北斗）
        float lw = Math.max(250f, 80f + LEGEND_TEXT.measureText("GPSHP 轨迹 · GPS+北斗") + 18f);
        float lh = 56f;
        canvas.drawRoundRect(new RectF(14f, h - lh - 14f, 14f + lw, h - 14f), 12f, 12f,
                night ? NIGHT_OVERLAY_BG : LEGEND_BG);
        canvas.drawLine(28f, h - 42f, 68f, h - 42f, LEGEND_LINE);
        canvas.drawText("GPSHP 轨迹 · GPS+北斗", 80f, h - 35f, LEGEND_TEXT);

        // 6. 右下角底图署名（OSM 与 Esri 均要求标注来源；完全没有瓦片时只显示经纬网格，不标注）
        if (drawn > 0) {
            int mode = TileCache.getMode();
            String credit = mode == MAP_SATELLITE ? "影像 © Esri · Maxar · Earthstar" : "© OpenStreetMap contributors";
            Paint cp = (night || mode == MAP_SATELLITE) ? CREDIT_LIGHT : CREDIT_DARK;
            canvas.drawText(credit, w - 16f - cp.measureText(credit), h - 18f, cp);
        }
    }

    /**
     * 当前级别瓦片未下载完成时，用已缓存的父级瓦片放大或 z+1 的 4 个子瓦片拼合临时垫底。
     * 只读取内存/磁盘已有缓存（TileCache.peek），不会额外发网络请求，因此缩放瞬间不会闪空白网格。
     */
    private static boolean drawTileFallback(Canvas canvas, int mode, int z, int tx, int y,
                                            float dx, float dy) {
        // 1) 放大场景：向上找最近的已缓存父级瓦片（最多 4 级）
        for (int d = 1; d <= 4 && z - d >= 2; d++) {
            int pz = z - d;
            int mask = (1 << d) - 1;
            Bitmap pb = TileCache.peek(mode, pz, tx >> d, y >> d);
            if (pb != null) {
                float cell = TILE / (float) (1 << d);
                int sx = (int) ((tx & mask) * cell);
                int sy = (int) ((y & mask) * cell);
                FB_SRC.set(sx, sy, sx + Math.round(cell), sy + Math.round(cell));
                FB_DST.set(Math.round(dx), Math.round(dy),
                        Math.round(dx) + TILE, Math.round(dy) + TILE);
                canvas.drawBitmap(pb, FB_SRC, FB_DST, TILE_PAINT);
                return true;
            }
        }
        // 2) 缩小场景：z+1 的 4 个子瓦片都已缓存时拼成一块
        if (z + 1 <= 19) {
            Bitmap[] kids = new Bitmap[4];
            for (int i = 0; i < 4; i++) {
                kids[i] = TileCache.peek(mode, z + 1, tx * 2 + (i & 1), y * 2 + (i >> 1));
                if (kids[i] == null) return false;
            }
            int half = TILE / 2;
            int lx = Math.round(dx), ty = Math.round(dy);
            for (int i = 0; i < 4; i++) {
                int ox = (i & 1) * half, oy = (i >> 1) * half;
                FB_DST.set(lx + ox, ty + oy, lx + ox + half, ty + oy + half);
                canvas.drawBitmap(kids[i], null, FB_DST, TILE_PAINT);
            }
            return true;
        }
        return false;
    }

    private static void drawGrid(Canvas c, int w, int h, double cLat, double cLon, int z, boolean night) {
        Paint grid = night ? NIGHT_GRID : GRID_PAINT;
        Paint text = night ? NIGHT_GRID_TEXT : GRID_TEXT_PAINT;
        for (int x = 0; x < w; x += 64) c.drawLine(x, 0, x, h, grid);
        for (int y = 0; y < h; y += 64) c.drawLine(0, y, w, y, grid);
        c.drawText(String.format(java.util.Locale.US, "WGS-84  %.5f, %.5f  Z%d", cLat, cLon, z), 16f, 28f, text);
    }

    private static void drawDot(Canvas c, float x, float y, float r, int fill, int stroke) {
        DOT_PAINT.setStyle(Paint.Style.FILL);
        DOT_PAINT.setColor(stroke);
        c.drawCircle(x, y, r + 3f, DOT_PAINT);
        DOT_PAINT.setColor(fill);
        c.drawCircle(x, y, r, DOT_PAINT);
    }

    /** 生成红线活动图 PNG（含地图、轨迹、统计信息与账户坐标轴）。 */
    public static Bitmap exportActivityBitmap(Context ctx, GpshpData data,
                                              String accountName, String accountId) {
        int w = EXPORT_W, h = EXPORT_H;
        Bitmap bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
        Canvas canvas = new Canvas(bmp);
        canvas.drawColor(Color.WHITE);

        Paint header = new Paint(Paint.ANTI_ALIAS_FLAG);
        header.setColor(RED);
        canvas.drawRect(0, 0, w, 180, header);
        Paint ht = new Paint(Paint.ANTI_ALIAS_FLAG);
        ht.setColor(Color.WHITE);
        ht.setTextSize(52f);
        ht.setFakeBoldText(true);
        boolean workout = Workout.isWorkout(data.workoutType);
        canvas.drawText(workout ? "GPSHP 运动轨迹图" : "GPSHP 活动轨迹图", 56, 92, ht);
        Paint hs = new Paint(Paint.ANTI_ALIAS_FLAG);
        hs.setColor(Color.parseColor("#FFEBEE"));
        hs.setTextSize(26f);
        canvas.drawText((workout ? Workout.label(data.workoutType) + "  ·  " : "")
                + (accountName == null ? "GPSHP 用户" : accountName)
                + (accountId != null && accountId.length() > 0 ? "  ·  " + accountId : "")
                + "  ·  " + data.lastSaveTime, 56, 146, hs);

        int mapTop = EXPORT_HEADER, mapH = EXPORT_MAP_H;
        canvas.save();
        canvas.translate(0, mapTop);
        canvas.clipRect(0, 0, w, mapH);
        List<TrackPoint> pts = data.points;
        ExportPlan plan = ExportPlan.compute(data);
        double cLat = plan.cLat, cLon = plan.cLon;
        int z = plan.z;
        int gps = 0, bei = 0;
        for (TrackPoint p : pts) { gps = Math.max(gps, p.gpsSats); bei = Math.max(bei, p.beidouSats); }
        render(canvas, w, mapH, pts, cLat, cLon, z,
                pts.isEmpty() ? null : pts.get(pts.size() - 1), 0f,
                true, accountName, accountId, gps, bei, "GPS+北斗",
                (workout ? Workout.label(data.workoutType) : "活动图") + " · "
                        + (data.lastSaveTime.isEmpty() ? GpshpData.nowString() : data.lastSaveTime), true,
                null, 0, 0, false, false);
        canvas.restore();

        // 底部统计卡
        int by = mapTop + mapH;
        Paint card = new Paint();
        card.setColor(Color.parseColor("#FAFAFA"));
        canvas.drawRect(0, by, w, h, card);
        Paint divider = new Paint();
        divider.setColor(RED);
        canvas.drawRect(0, by, w, by + 6, divider);

        double dist = data.totalDistanceMeters();
        long dur = data.durationSeconds();
        String distStr = dist >= 1000 ? String.format(java.util.Locale.US, "%.2f km", dist / 1000) : String.format(java.util.Locale.US, "%.0f m", dist);
        String durStr = String.format(java.util.Locale.US, "%02d:%02d:%02d", dur / 3600, (dur % 3600) / 60, dur % 60);
        long moving = data.movingSeconds();
        String movingStr = Workout.formatHms(moving);
        String pace = Workout.paceText(Workout.avgPaceSecPerKm(moving, dist));

        Paint label = new Paint(Paint.ANTI_ALIAS_FLAG);
        label.setColor(Color.parseColor("#757575"));
        label.setTextSize(24f);
        Paint value = new Paint(Paint.ANTI_ALIAS_FLAG);
        value.setColor(Color.parseColor("#212121"));
        value.setTextSize(44f);
        value.setFakeBoldText(true);
        String kcalStr = String.format(java.util.Locale.US, "%.0f kcal", data.calories());
        boolean jump = Workout.isJump(data.workoutType);
        String[] labels;
        String[] values;
        if (jump) {
            labels = new String[]{"跳绳次数", "运动用时", "平均频次", "卡路里"};
            values = new String[]{data.jumps + " 次", movingStr,
                    data.avgJumpRate() + " 次/分", kcalStr};
        } else if (workout) {
            labels = new String[]{"总距离", "运动用时", "平均配速", "卡路里"};
            values = new String[]{distStr, movingStr, pace, kcalStr};
        } else {
            labels = new String[]{"总距离", "用时", "平均配速", "轨迹点数"};
            values = new String[]{distStr, durStr, pace, String.valueOf(pts.size())};
        }
        for (int i = 0; i < 4; i++) {
            float x = 56 + i * 252;
            canvas.drawText(labels[i], x, by + 80, label);
            canvas.drawText(values[i], x, by + 145, value);
        }
        Paint foot = new Paint(Paint.ANTI_ALIAS_FLAG);
        foot.setColor(Color.parseColor("#616161"));
        foot.setTextSize(24f);
        String first = pts.isEmpty() ? "--" : String.format(java.util.Locale.US, "%.6f, %.6f", pts.get(0).lat, pts.get(0).lon);
        String last = pts.isEmpty() ? "--" : String.format(java.util.Locale.US, "%.6f, %.6f", pts.get(pts.size() - 1).lat, pts.get(pts.size() - 1).lon);
        canvas.drawText("起点 WGS-84: " + first, 56, by + 215, foot);
        canvas.drawText("终点 WGS-84: " + last, 56, by + 250, foot);
        String altSrc = "BAROMETER".equals(data.altSource) ? "气压计" : "GPS/北斗";
        double curAlt = data.hasAltitudeData() ? pts.get(pts.size() - 1).alt : 0;
        String stepSrc = ("SENSOR".equals(data.stepSource) || "STEP_COUNTER".equals(data.stepSource)
                || "STEP_DETECTOR".equals(data.stepSource)) ? "传感器" : "估算";
        String typeLine = jump
                ? "运动 跳绳"
                        + (data.avgJumpRate() > 0 ? " · 平均频次 " + data.avgJumpRate() + " 次/分" : "")
                        + (data.avgHr() > 0 ? " · 心率 均" + data.avgHr() + "/最大" + data.maxHr() : "")
                : workout
                ? "运动 " + Workout.label(data.workoutType)
                        + (data.avgCadence() > 0 ? " · 步频 " + data.avgCadence() + " spm" : "")
                        + (data.avgHr() > 0 ? " · 心率 均" + data.avgHr() + "/最大" + data.maxHr() : "")
                : "定位来源：GPS / 北斗 / 网络（免费） · 红线为行走轨迹";
        canvas.drawText(typeLine, 56, by + 285, foot);
        foot.setTextSize(workout ? 21f : 24f);
        canvas.drawText(jump
                ? String.format(java.util.Locale.US,
                        "跳绳 %d 次 · 卡路里 %.0f kcal · 海拔 %.1f m（%s） · 爬升 +%.1f m",
                        data.jumps, data.calories(), curAlt, altSrc, data.altitudeGainMeters())
                : workout
                ? String.format(java.util.Locale.US,
                        "卡路里 %.0f kcal · 海拔 %.1f m（%s） · 爬升 +%.1f m · 步数 %d（%s）",
                        data.calories(), curAlt, altSrc, data.altitudeGainMeters(), data.steps, stepSrc)
                : String.format(java.util.Locale.US,
                        "海拔 %.1f m（%s） · 累计爬升 +%.1f m · 步数 %d（%s）",
                        curAlt, altSrc, data.altitudeGainMeters(), data.steps, stepSrc), 56, by + 320, foot);
        foot.setTextSize(24f);
        // 底图来源判定：导出区域瓦片缓存命中过半视为 OSM 底图，否则为离线经纬网格
        int tileTotal = 0, tileHit = 0;
        try {
            int maxTile = 1 << z;
            double cwx = worldX(cLon, z), cwy = worldY(cLat, z);
            double left = cwx - w / 2.0, top = cwy - mapH / 2.0;
            int x0 = (int) Math.floor(left / TILE), y0 = (int) Math.floor(top / TILE);
            int x1 = (int) Math.floor((left + w) / TILE), y1 = (int) Math.floor((top + mapH) / TILE);
            for (int tx = x0; tx <= x1; tx++) {
                for (int ty = y0; ty <= y1; ty++) {
                    if (ty < 0 || ty >= maxTile) continue;
                    tileTotal++;
                    int wx = ((tx % maxTile) + maxTile) % maxTile;
                    if (TileCache.hasCached(z, wx, ty)) tileHit++;
                }
            }
        } catch (Throwable ignored) { }
        int mapMode = TileCache.getMode();
        String baseName = mapMode == MAP_SATELLITE ? "Esri 卫星影像" : "OSM 街道地图";
        boolean baseOk = tileTotal > 0 && tileHit * 2 >= tileTotal;
        String baseMap = baseOk ? baseName : "离线经纬网格";
        canvas.drawText("设备 " + android.os.Build.MANUFACTURER + " " + android.os.Build.MODEL
                + " · 底图 " + baseMap + " · WGS-84", 56, by + 355, foot);
        foot.setTextSize(21f);
        // 只有真的画上了瓦片才写在线底图署名，避免「经纬网格」却标注 Esri/OSM 的不一致
        String creditLine = baseOk
                ? "底图来源：" + (mapMode == MAP_SATELLITE
                        ? "Esri World Imagery（© Esri, Maxar, Earthstar Geographics）"
                        : "OpenStreetMap 贡献者（ODbL）")
                : "底图来源：离线经纬网格（" + (mapMode == MAP_SATELLITE ? "卫星影像" : "街道地图")
                        + "瓦片未取到，联网后重新导出）";
        canvas.drawText(creditLine, 56, by + 390, foot);
        return bmp;
    }

    @Override
    public boolean onTouchEvent(MotionEvent e) {
        int action = e.getActionMasked();
        if (action == MotionEvent.ACTION_DOWN) {
            dragging = true;
            follow = false;
            lastTouchX = e.getX(0);
            lastTouchY = e.getY(0);
            lastSpan = 0;
            long now = System.currentTimeMillis();
            if (now - lastTapTime < 300) zoomBy(1);
            lastTapTime = now;
            return true;
        }
        if (action == MotionEvent.ACTION_POINTER_DOWN && e.getPointerCount() >= 2) {
            lastSpan = span(e);
            return true;
        }
        if (action == MotionEvent.ACTION_MOVE) {
            if (e.getPointerCount() >= 2) {
                float s = span(e);
                if (lastSpan > 10 && s > lastSpan * 1.12f) { zoomBy(1); lastSpan = s; }
                else if (lastSpan > 10 && s < lastSpan * 0.89f) { zoomBy(-1); lastSpan = s; }
                return true;
            }
            if (dragging) {
                float dx = e.getX(0) - lastTouchX;
                float dy = e.getY(0) - lastTouchY;
                lastTouchX = e.getX(0);
                lastTouchY = e.getY(0);
                double cwx = worldX(centerLon, zoom) - dx;
                double cwy = worldY(centerLat, zoom) - dy;
                centerLon = lonFromWorldX(cwx, zoom);
                centerLat = latFromWorldY(cwy, zoom);
                postInvalidateOnAnimation();
            }
            return true;
        }
        if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
            dragging = false;
            return true;
        }
        return super.onTouchEvent(e);
    }

    private static float span(MotionEvent e) {
        float dx = e.getX(0) - e.getX(1);
        float dy = e.getY(0) - e.getY(1);
        return (float) Math.sqrt(dx * dx + dy * dy);
    }

    /** 异步下载并缓存 OSM 免费瓦片（带磁盘缓存）。 */
    static class TileCache {
        private static final int MAX_MEM_BYTES = 8 * 1024 * 1024;
        private static final LruCache<String, Bitmap> MEM = new LruCache<String, Bitmap>(MAX_MEM_BYTES) {
            @Override protected int sizeOf(String key, Bitmap value) {
                return value == null ? 0 : value.getByteCount();
            }
        };
        private static final Set<String> LOADING = new HashSet<>();
        /** 已确认无影像的瓦片（Esri 占位图），内存 + 磁盘 .nodata 标记，重启后仍记得，不再重复请求。 */
        private static final Set<String> NO_DATA = new HashSet<>();
        private static final Object LOCK = new Object();
        private static final java.util.concurrent.ExecutorService DOWNLOADER =
                java.util.concurrent.Executors.newFixedThreadPool(2);

        static volatile int MODE = MAP_STREET;

        static int getMode() { return MODE; }

        static void setMode(int mode) {
            int m = mode == MAP_SATELLITE ? MAP_SATELLITE : MAP_STREET;
            if (MODE != m) {
                MODE = m;
                MEM.evictAll();
                synchronized (LOCK) { LOADING.clear(); }
            }
            invalidateStatic();
        }

        static File tilesRoot() {
            return new File(Environment.getExternalStorageDirectory(), "GPSHP/tiles");
        }

        static File diskDir(int mode) {
            try {
                File dir = tilesRoot();
                if (mode == MAP_SATELLITE) dir = new File(dir, "sat");
                if (!dir.exists()) dir.mkdirs();
                return dir.exists() && dir.canWrite() ? dir : null;
            } catch (Throwable t) { return null; }
        }

        static String key(int mode, int z, int x, int y) { return mode + "/" + z + "/" + x + "/" + y; }

        static String tileName(int mode, int z, int x, int y) {
            return z + "_" + x + "_" + y + (mode == MAP_SATELLITE ? ".jpg" : ".png");
        }

        static volatile boolean PC_RUNNING = false;
        static volatile int PC_TOTAL = 0, PC_DONE = 0;

        /** 导出活动图前补齐底图瓦片的进度（独立于地图页面的自动预取，不重叠计数）。 */
        static volatile boolean EXPORT_RUNNING = false;
        static volatile int EXPORT_TOTAL = 0, EXPORT_DONE = 0;
        static final long EXPORT_TIMEOUT_MS = 15000L;

        static Bitmap get(int mode, int z, int x, int y) {
            String k = key(mode, z, x, y);
            Bitmap b = MEM.get(k);
            if (b != null) return b;
            // 该级别该位置已确认无影像（Esri 返回「Map data not yet available」占位图）：不再重复下载，
            // 只保证上一级父瓦片已排队/已缓存，由 drawTileFallback 用父级真实影像放大垫底
            if (isNoData(mode, z, x, y)) {
                if (mode == MAP_SATELLITE && z > 2) enqueueParentTile(mode, z, x, y);
                return null;
            }
            File dir = diskDir(mode);
            if (dir != null) {
                File f = new File(dir, tileName(mode, z, x, y));
                if (f.exists() && f.length() > 0) {
                    try {
                        b = BitmapFactory.decodeFile(f.getAbsolutePath());
                        if (b != null) {
                            // 旧版本可能把 Esri 占位图当正常瓦片缓存过：读到就识别、删除并标记无影像
                            if (mode == MAP_SATELLITE && isEsriPlaceholder(f.length(), b)) {
                                b.recycle();
                                f.delete();
                                markNoData(mode, z, x, y);
                                return null;
                            }
                            MEM.put(k, b);
                            return b;
                        }
                    } catch (Throwable ignored) { }
                }
            }
            synchronized (LOCK) {
                if (!LOADING.add(k)) return null;
            }
            try { DOWNLOADER.execute(new TileTask(mode, z, x, y, k, dir, false)); }
            catch (Throwable ignored) { synchronized (LOCK) { LOADING.remove(k); } }
            return null;
        }

        /** 只读已有缓存（内存/磁盘），不发网络请求；缩放瞬间的父/子级瓦片垫底用。 */
        static Bitmap peek(int mode, int z, int x, int y) {
            String k = key(mode, z, x, y);
            Bitmap b = MEM.get(k);
            if (b != null) return b;
            File dir = diskDir(mode);
            if (dir == null) return null;
            File f = new File(dir, tileName(mode, z, x, y));
            if (f.exists() && f.length() > 0) {
                try {
                    b = BitmapFactory.decodeFile(f.getAbsolutePath());
                    if (b != null) {
                        if (mode == MAP_SATELLITE && isEsriPlaceholder(f.length(), b)) {
                            b.recycle();
                            f.delete();
                            markNoData(mode, z, x, y);
                            return null;
                        }
                        MEM.put(k, b);
                        return b;
                    }
                } catch (Throwable ignored) { }
            }
            return null;
        }

        static boolean isNoData(int mode, int z, int x, int y) {
            String k = key(mode, z, x, y);
            synchronized (LOCK) {
                if (NO_DATA.contains(k)) return true;
            }
            File dir = diskDir(mode);
            if (dir == null) return false;
            if (new File(dir, tileName(mode, z, x, y) + ".nodata").exists()) {
                synchronized (LOCK) { NO_DATA.add(k); }
                return true;
            }
            return false;
        }

        static void markNoData(int mode, int z, int x, int y) {
            String k = key(mode, z, x, y);
            synchronized (LOCK) { NO_DATA.add(k); }
            try {
                File dir = diskDir(mode);
                if (dir != null) new File(dir, tileName(mode, z, x, y) + ".nodata").createNewFile();
            } catch (Throwable ignored) { }
        }

        /**
         * 识别 Esri World Imagery 的「暂无影像」占位图：
         * 偏远/农村地区放大到 Z19 等超出影像覆盖的级别时，服务器仍返回 HTTP 200 的 256×256 JPEG，
         * 内容是浅灰底 + “Map data not yet available” 文字（约 2–4 KB、几乎全灰、亮度标准差很小）。
         * 真实影像即使是大海/云层也不会整块都是均匀亮灰，因此用「小文件 + 几乎全灰 + 亮灰底 + 低方差」判定。
         */
        static boolean isEsriPlaceholder(long byteLen, Bitmap b) {
            try {
                if (b == null || byteLen <= 0 || byteLen > 9000) return false;
                int w = b.getWidth(), h = b.getHeight();
                if (w <= 0 || h <= 0) return false;
                int stepX = Math.max(1, w / 32), stepY = Math.max(1, h / 32);
                int n = 0, gray = 0, bright = 0, lumSum = 0, lumSq = 0;
                for (int y = 0; y < h; y += stepY) {
                    for (int x = 0; x < w; x += stepX) {
                        int p = b.getPixel(x, y);
                        int r = (p >> 16) & 0xFF, g = (p >> 8) & 0xFF, bl = p & 0xFF;
                        int mx = Math.max(r, Math.max(g, bl)), mn = Math.min(r, Math.min(g, bl));
                        int lum = (r * 77 + g * 150 + bl * 29) >> 8;
                        n++;
                        lumSum += lum;
                        lumSq += lum * lum;
                        if (mx - mn <= 14) gray++;
                        if (lum >= 170) bright++;
                    }
                }
                if (n == 0) return false;
                double grayRatio = gray / (double) n;
                double brightRatio = bright / (double) n;
                double mean = lumSum / (double) n;
                double sd = Math.sqrt(Math.max(0, lumSq / (double) n - mean * mean));
                return grayRatio > 0.97 && brightRatio > 0.9 && mean > 180 && mean < 235 && sd < 18;
            } catch (Throwable t) {
                return false;
            }
        }

        /** 卫星瓦片在某级别确认无影像后，若父级（z-1）还没缓存则顺手下载，供放大垫底显示真实影像。 */
        static void enqueueParentTile(int mode, int z, int x, int y) {
            if (z <= 2) return;
            int pz = z - 1, px = x >> 1, py = y >> 1;
            if (peek(mode, pz, px, py) != null || isNoData(mode, pz, px, py)) return;
            String pk = key(mode, pz, px, py);
            boolean queued;
            synchronized (LOCK) { queued = LOADING.add(pk); }
            if (!queued) return;
            File dir = diskDir(mode);
            if (dir == null) { synchronized (LOCK) { LOADING.remove(pk); } return; }
            try { DOWNLOADER.execute(new TileTask(mode, pz, px, py, pk, dir, false)); }
            catch (Throwable t) { synchronized (LOCK) { LOADING.remove(pk); } }
        }

        /** 把某个缩放级别中心 ±radius 圈内缺失的瓦片加入待下载列表（元素为 {z, x, y}）。 */
        private static void addAroundTiles(int mode, int z, double lat, double lon,
                                           int radius, File dir, List<int[]> todo) {
            int n = 1 << z;
            int cx = (int) Math.floor(TileMapView.worldX(lon, z) / TILE);
            int cy = (int) Math.floor(TileMapView.worldY(lat, z) / TILE);
            for (int dx = -radius; dx <= radius; dx++) {
                for (int dy = -radius; dy <= radius; dy++) {
                    int x = ((cx + dx) % n + n) % n;
                    int y = cy + dy;
                    if (y < 0 || y >= n) continue;
                    File f = new File(dir, tileName(mode, z, x, y));
                    if (f.exists() && f.length() > 0) continue;
                    if (isNoData(mode, z, x, y)) continue; // 已确认无影像的块不再重复下载
                    todo.add(new int[]{z, x, y});
                }
            }
        }

        /**
         * 预缓存当前区域周边瓦片（已存在的跳过），返回待下载数量；-1 表示已在缓存中，-2 无磁盘目录。
         * v1.8.2：正常缩放时下载周边 Z3–Z19 全部缩放级别；国家 / 大陆级缩放只下载当前级别。
         */
        static int precache(int z, double lat, double lon, int radius) {
            if (PC_RUNNING) return -1;
            final int mode = MODE;
            File dir = diskDir(mode);
            if (dir == null) return -2;
            int cz = TilePlan.clampZoom(z);
            int r = Math.max(0, radius);
            List<int[]> todo = new ArrayList<>();
            // 当前级别优先排队（界面先补齐），再补其他缩放级别
            addAroundTiles(mode, cz, lat, lon, r, dir, todo);
            for (int lz : TilePlan.levels(cz)) {
                if (lz != cz) addAroundTiles(mode, lz, lat, lon, r, dir, todo);
            }
            return enqueueTiles(mode, todo, dir);
        }

        /**
         * 按可见像素范围补齐瓦片（外扩 pad 圈），只下载缺失的。
         * v1.8.2：当前级别按可见视野补齐；非国家 / 大陆级缩放时，其他缩放级别再各补中心周边 3×3 圈，
         * 便于缩放到其他级别离线查看。返回待下载数量；-1 正在缓存，-2 无磁盘目录。
         */
        static int precacheVisible(int w, int h, int z, double lat, double lon, int pad) {
            if (PC_RUNNING) return -1;
            final int mode = MODE;
            File dir = diskDir(mode);
            if (dir == null) return -2;
            int cz = TilePlan.clampZoom(z);
            int n = 1 << cz;
            double cwx = TileMapView.worldX(lon, cz), cwy = TileMapView.worldY(lat, cz);
            double left = cwx - w / 2.0, top = cwy - h / 2.0;
            int x0 = (int) Math.floor(left / TILE) - pad;
            int y0 = (int) Math.floor(top / TILE) - pad;
            int x1 = (int) Math.floor((left + w) / TILE) + pad;
            int y1 = (int) Math.floor((top + h) / TILE) + pad;
            List<int[]> todo = new ArrayList<>();
            for (int y = y0; y <= y1; y++) {
                if (y < 0 || y >= n) continue;
                for (int x = x0; x <= x1; x++) {
                    int tx = ((x % n) + n) % n;
                    File f = new File(dir, tileName(mode, cz, tx, y));
                    if (f.exists() && f.length() > 0) continue;
                    if (isNoData(mode, cz, tx, y)) continue; // 已确认无影像的块不再重复下载
                    todo.add(new int[]{cz, tx, y});
                }
            }
            // 其他缩放级别：各补中心周边至少 3×3 圈（国家标准只补当前级别）
            int extraRadius = Math.max(1, pad);
            for (int lz : TilePlan.levels(cz)) {
                if (lz != cz) addAroundTiles(mode, lz, lat, lon, extraRadius, dir, todo);
            }
            return enqueueTiles(mode, todo, dir);
        }

        /** todo 元素为 {z, x, y}；所有缩放级别共用同一组进度计数。 */
        static int enqueueTiles(final int mode, List<int[]> todo, File dir) {
            if (todo.isEmpty()) return 0;
            synchronized (TileCache.class) {
                PC_TOTAL = todo.size();
                PC_DONE = 0;
                PC_RUNNING = true;
            }
            for (int[] t : todo) {
                int tz = t[0], tx = t[1], ty = t[2];
                String k = key(mode, tz, tx, ty);
                synchronized (LOCK) {
                    if (!LOADING.add(k)) {
                        synchronized (TileCache.class) {
                            PC_DONE++;
                            if (PC_DONE >= PC_TOTAL) PC_RUNNING = false;
                        }
                        continue;
                    }
                }
                try { DOWNLOADER.execute(new TileTask(mode, tz, tx, ty, k, dir, true)); }
                catch (Throwable e) {
                    synchronized (LOCK) { LOADING.remove(k); }
                    synchronized (TileCache.class) {
                        PC_DONE++;
                        if (PC_DONE >= PC_TOTAL) PC_RUNNING = false;
                    }
                }
            }
            return todo.size();
        }

        static boolean isPrecaching() { return PC_RUNNING; }
        static String precacheProgressText() { return "已下载 " + PC_DONE + "/" + PC_TOTAL + " 块"; }
        static boolean isExportRunning() { return EXPORT_RUNNING; }

        static String exportProgressText() {
            String name = MODE == MAP_SATELLITE ? "卫星影像" : "街道地图";
            if (!EXPORT_RUNNING) {
                if (EXPORT_TOTAL == 0) return "正在检查" + name + "底图瓦片…";
                return name + "底图瓦片已就绪（" + EXPORT_TOTAL + " 块）";
            }
            return "正在下载" + name + "底图 " + Math.min(EXPORT_DONE, EXPORT_TOTAL) + "/" + EXPORT_TOTAL + " 块…";
        }

        /**
         * 活动图导出前，把导出视野（w×h，中心 cLat/cLon，缩放 z）需要的底图瓦片补齐：
         * 只下载缺失的，最多 4 线程并发，整体最多等 EXPORT_TIMEOUT_MS 毫秒。
         * 返回仍缺失的瓦片数（0 = 底图完整）；-1 = 瓦片目录不可写；-2 = 已有导出补图任务在跑。
         */
        static int ensureForExport(final int mode, final int z, final double cLat, final double cLon,
                                   final int w, final int h) {
            synchronized (TileCache.class) {
                if (EXPORT_RUNNING) return -2;
            }
            final File dir = diskDir(mode);
            if (dir == null) return -1;
            final int n = 1 << z;
            double cwx = TileMapView.worldX(cLon, z), cwy = TileMapView.worldY(cLat, z);
            double left = cwx - w / 2.0, top = cwy - h / 2.0;
            int x0 = (int) Math.floor(left / TILE), y0 = (int) Math.floor(top / TILE);
            int x1 = (int) Math.floor((left + w) / TILE), y1 = (int) Math.floor((top + h) / TILE);
            final List<int[]> missing = new ArrayList<>();
            int total = 0;
            for (int y = y0; y <= y1; y++) {
                if (y < 0 || y >= n) continue;
                for (int x = x0; x <= x1; x++) {
                    total++;
                    int tx = ((x % n) + n) % n;
                    if (peek(mode, z, tx, y) == null) missing.add(new int[]{tx, y});
                }
            }
            synchronized (TileCache.class) {
                EXPORT_TOTAL = total;
                EXPORT_DONE = total - missing.size();
                EXPORT_RUNNING = !missing.isEmpty();
            }
            if (missing.isEmpty()) return 0;
            final java.util.concurrent.CountDownLatch latch =
                    new java.util.concurrent.CountDownLatch(missing.size());
            java.util.concurrent.ExecutorService pool =
                    java.util.concurrent.Executors.newFixedThreadPool(Math.min(4, missing.size()));
            for (final int[] t : missing) {
                final String k = key(mode, z, t[0], t[1]);
                try {
                    pool.execute(new Runnable() {
                        @Override public void run() {
                            try {
                                if (peek(mode, z, t[0], t[1]) == null) {
                                    fetchTile(mode, z, t[0], t[1], dir, k);
                                }
                            } catch (Throwable ignored) {
                            } finally {
                                synchronized (TileCache.class) { EXPORT_DONE++; }
                                latch.countDown();
                            }
                        }
                    });
                } catch (Throwable e) {
                    synchronized (TileCache.class) { EXPORT_DONE++; }
                    latch.countDown();
                }
            }
            try { latch.await(EXPORT_TIMEOUT_MS, java.util.concurrent.TimeUnit.MILLISECONDS); }
            catch (InterruptedException ignored) { }
            pool.shutdownNow();
            int still = 0;
            for (int[] t : missing) {
                if (peek(mode, z, t[0], t[1]) == null) still++;
            }
            synchronized (TileCache.class) {
                EXPORT_RUNNING = false;
                EXPORT_DONE = total - still;
            }
            return still;
        }

        /** 列出所有「无影像」标记文件（.nodata），清空缓存时一并删除以便重新探测。 */
        static List<File> listNoDataFiles(File dir) {
            List<File> out = new ArrayList<>();
            if (dir == null || !dir.exists()) return out;
            File[] fs = dir.listFiles();
            if (fs == null) return out;
            for (File f : fs) {
                if (f.isDirectory()) out.addAll(listNoDataFiles(f));
                else if (f.isFile() && f.getName().endsWith(".nodata")) out.add(f);
            }
            return out;
        }

        static List<File> listTileFiles(File dir) {
            List<File> out = new ArrayList<>();
            if (dir == null || !dir.exists()) return out;
            File[] fs = dir.listFiles();
            if (fs == null) return out;
            for (File f : fs) {
                if (f.isDirectory()) out.addAll(listTileFiles(f));
                else if (f.isFile() && (f.getName().endsWith(".png") || f.getName().endsWith(".jpg"))) out.add(f);
            }
            return out;
        }

        /** 瓦片磁盘缓存上限：自动下载会持续累积，超过上限时按最久未使用（文件修改时间）淘汰旧瓦片。 */
        private static final long MAX_CACHE_BYTES = 80L * 1024 * 1024;
        private static final java.util.concurrent.atomic.AtomicInteger SAVE_COUNTER =
                new java.util.concurrent.atomic.AtomicInteger();

        static void afterTileSaved() {
            if ((SAVE_COUNTER.incrementAndGet() % 48) != 0) return;
            trimCache(MAX_CACHE_BYTES);
        }

        static void trimCache(long maxBytes) {
            try {
                List<File> all = listTileFiles(tilesRoot());
                long total = 0;
                for (File f : all) total += f.length();
                if (total <= maxBytes) return;
                java.util.Collections.sort(all, new java.util.Comparator<File>() {
                    @Override public int compare(File a, File b) {
                        return Long.compare(a.lastModified(), b.lastModified());
                    }
                });
                long target = maxBytes * 8 / 10;
                for (File f : all) {
                    if (total <= target) break;
                    long len = f.length();
                    if (f.delete()) total -= len;
                }
            } catch (Throwable ignored) { }
        }

        static long cacheSizeBytes() {
            long total = 0;
            try {
                for (File f : listTileFiles(tilesRoot())) total += f.length();
            } catch (Throwable ignored) { }
            return total;
        }

        static int cachedTileCount() {
            try { return listTileFiles(tilesRoot()).size(); } catch (Throwable ignored) { }
            return 0;
        }

        static int clearDiskCache() {
            int deleted = 0;
            try {
                for (File f : listTileFiles(tilesRoot())) if (f.delete()) deleted++;
                for (File f : listNoDataFiles(tilesRoot())) f.delete();
                MEM.evictAll();
                synchronized (LOCK) { LOADING.clear(); NO_DATA.clear(); }
                synchronized (TileCache.class) { PC_RUNNING = false; PC_DONE = 0; PC_TOTAL = 0;
                    EXPORT_RUNNING = false; EXPORT_DONE = 0; EXPORT_TOTAL = 0; }
                invalidateStatic();
            } catch (Throwable ignored) { }
            return deleted;
        }

        static boolean hasCached(int z, int x, int y) {
            int mode = MODE;
            if (MEM.get(key(mode, z, x, y)) != null) return true;
            File dir = diskDir(mode);
            if (dir == null) return false;
            File f = new File(dir, tileName(mode, z, x, y));
            return f.exists() && f.length() > 0;
        }

        static String urlFor(int mode, int z, int x, int y, int attempt) {
            if (mode == MAP_SATELLITE) {
                String base = SAT_HOSTS[attempt % SAT_HOSTS.length];
                // Esri World Imagery：顺序为 {z}/{y}/{x}，免费、无需 API Key
                return base + z + "/" + y + "/" + x;
            }
            return TILE_HOSTS[(x + y + attempt) % TILE_HOSTS.length] + z + "/" + x + "/" + y + ".png";
        }

        /**
         * 下载并解码单块瓦片：成功后写入内存缓存与磁盘（先写 .tmp 再改名，避免读到半截文件）。
         * 最多尝试两个镜像/主机，失败返回 null。地图实时加载与活动图导出补图共用。
         */
        static Bitmap fetchTile(int mode, int z, int x, int y, File dir, String k) {
            for (int attempt = 0; attempt < 2; attempt++) {
                HttpURLConnection conn = null;
                try {
                    conn = (HttpURLConnection) new URL(urlFor(mode, z, x, y, attempt)).openConnection();
                    conn.setConnectTimeout(5000);
                    conn.setReadTimeout(6000);
                    conn.setRequestProperty("User-Agent", "GPSHP-Tracker/1.0 (free map tiles)");
                    if (conn.getResponseCode() == 200) {
                        InputStream is = new BufferedInputStream(conn.getInputStream());
                        java.io.ByteArrayOutputStream bos = new java.io.ByteArrayOutputStream();
                        byte[] buf = new byte[8192];
                        int r;
                        while ((r = is.read(buf)) > 0) bos.write(buf, 0, r);
                        is.close();
                        byte[] data = bos.toByteArray();
                        Bitmap b = BitmapFactory.decodeByteArray(data, 0, data.length);
                        if (b != null) {
                            if (mode == MAP_SATELLITE && isEsriPlaceholder(data.length, b)) {
                                // 无影像占位图：不缓存、不当底图画出来，记为无数据，让父级瓦片放大垫底
                                markNoData(mode, z, x, y);
                                return null;
                            }
                            MEM.put(k, b);
                            if (dir != null) {
                                try {
                                    String name = tileName(mode, z, x, y);
                                    File f = new File(dir, name);
                                    // 唯一临时名：导出补图与地图实时加载可能同时下载同一块
                                    File tmp = new File(dir, name + "." + Thread.currentThread().getId() + ".tmp");
                                    FileOutputStream fos = new FileOutputStream(tmp);
                                    try { fos.write(data); fos.flush(); } finally { fos.close(); }
                                    if (!tmp.renameTo(f)) {
                                        // 个别文件系统不支持覆盖改名：退回直接写
                                        FileOutputStream fos2 = new FileOutputStream(f, false);
                                        try { fos2.write(data); fos2.flush(); } finally { fos2.close(); }
                                        tmp.delete();
                                    }
                                    afterTileSaved();
                                } catch (Throwable ignored) { }
                            }
                            return b;
                        }
                    }
                } catch (Throwable e2) {
                    // 切换备用镜像重试
                } finally {
                    if (conn != null) conn.disconnect();
                }
            }
            return null;
        }

        static class TileTask implements Runnable {
            final int mode, z, x, y;
            final String k;
            final File dir;
            final boolean precacheTask;
            TileTask(int mode, int z, int x, int y, String k, File dir, boolean precacheTask) {
                this.mode = mode; this.z = z; this.x = x; this.y = y; this.k = k; this.dir = dir;
                this.precacheTask = precacheTask;
            }

            @Override public void run() {
                Bitmap result = null;
                try {
                    result = fetchTile(mode, z, x, y, dir, k);
                } catch (Throwable ignored) { } finally {
                    synchronized (LOCK) { LOADING.remove(k); }
                    if (precacheTask) {
                        synchronized (TileCache.class) {
                            PC_DONE++;
                            if (PC_DONE >= PC_TOTAL) PC_RUNNING = false;
                        }
                    }
                    if (result == null && mode == MAP_SATELLITE && z > 2 && isNoData(mode, z, x, y)) {
                        // 该缩放级别没有影像：顺手取上一级父瓦片，放大时用父级真实影像垫底
                        enqueueParentTile(mode, z, x, y);
                    }
                    if (result != null) invalidateStatic();
                }
            }
        }

        static View view;
        static void invalidateStatic() {
            if (view != null) view.postInvalidate();
        }
    }

    @Override protected void onAttachedToWindow() {
        super.onAttachedToWindow();
        TileCache.view = this;
    }

    @Override protected void onDetachedFromWindow() {
        super.onDetachedFromWindow();
        if (TileCache.view == this) TileCache.view = null;
    }
}
