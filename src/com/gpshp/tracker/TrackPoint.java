package com.gpshp.tracker;

/** 单个 GPSHP 轨迹点：包含 WGS-84 坐标、精度、速度与 GPS/北斗卫星信息。 */
public class TrackPoint {
    public long time;
    public double lat;
    public double lon;
    public double alt;
    public float accuracy;
    public float speed;
    public String provider;
    public String constellation;
    public int gpsSats;
    public int beidouSats;
    /** v1.1 新增：原始气压（hPa），0 表示本机无气压计。 */
    public double pressureHpa;
    /** v1.1 新增：高度来源 BAROMETER / GNSS。 */
    public String altSource = "GNSS";
    /** v1.2 新增：心率（bpm，0 表示未连接心率设备）。 */
    public int hr = 0;
    /** v1.2 新增：步频（步/分钟，0 表示无数据）。 */
    public int cadence = 0;

    public TrackPoint() {
        provider = "gps";
        constellation = "UNKNOWN";
    }

    public TrackPoint(long time, double lat, double lon, double alt, float accuracy,
                      float speed, String provider, String constellation, int gpsSats, int beidouSats) {
        this.time = time;
        this.lat = lat;
        this.lon = lon;
        this.alt = alt;
        this.accuracy = accuracy;
        this.speed = speed;
        this.provider = provider == null ? "gps" : provider;
        this.constellation = constellation == null ? "UNKNOWN" : constellation;
        this.gpsSats = gpsSats;
        this.beidouSats = beidouSats;
    }

    public TrackPoint(long time, double lat, double lon, double alt, float accuracy,
                      float speed, String provider, String constellation, int gpsSats, int beidouSats,
                      double pressureHpa, String altSource) {
        this(time, lat, lon, alt, accuracy, speed, provider, constellation, gpsSats, beidouSats);
        this.pressureHpa = pressureHpa;
        this.altSource = altSource == null ? "GNSS" : altSource;
    }

    /** 两点间球面距离（米），Haversine 公式。 */
    public static double distanceMeters(TrackPoint a, TrackPoint b) {
        if (a == null || b == null) return 0;
        final double r = 6371000.0;
        double dLat = Math.toRadians(b.lat - a.lat);
        double dLon = Math.toRadians(b.lon - a.lon);
        double lat1 = Math.toRadians(a.lat);
        double lat2 = Math.toRadians(b.lat);
        double h = Math.sin(dLat / 2) * Math.sin(dLat / 2)
                + Math.cos(lat1) * Math.cos(lat2)
                * Math.sin(dLon / 2) * Math.sin(dLon / 2);
        return 2 * r * Math.asin(Math.min(1.0, Math.sqrt(h)));
    }
}
