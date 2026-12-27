package com.gpshp.tracker;

import java.util.ArrayList;
import java.util.Calendar;
import java.util.List;
import java.util.TimeZone;

/**
 * v1.9.16 BETA · TLE 解析 + SGP4/SDP4 轨道推算 + 地平坐标（纯 Java，可单测）。
 *
 * 数据源为 CelesTrak 免费公开的 GP/TLE（或用户手动导入的 .tle 文件）。
 * 底层传播算法见 Sgp4Core.java / Sgp4ElsetRec.java（Vallado / Spacetrack Report #3，
 * 经 SatellitesWorks/sgp4 Unlicense 实现整合，无第三方库依赖）。
 *
 * 计算流程：TLE → SGP4 传播得 TEME 位置(km) → GMST 旋转至 ECEF →
 * 观测者 ECEF → ENU → 方位角 / 仰角 / 斜距。
 */
public final class Sgp4 {
    private Sgp4() {}

    public static final double RE_KM = 6378.137;
    public static final double F = 1.0 / 298.257223563;
    private static final double DEG = 180.0 / Math.PI;
    private static final double RAD = Math.PI / 180.0;
    private static final double XPDOTP = 1440.0 / (2.0 * Math.PI);

    /** 一颗带完整轨道根数与已初始化 SGP4 参数的卫星。 */
    public static final class Sat {
        public String name = "";
        public int norad;
        public long epochMs;
        public Sgp4ElsetRec rec;
    }

    /** 某时刻相对观测者的地平坐标。 */
    public static final class Look {
        public float az;       // 0-360°，正北为 0，顺时针
        public float el;       // -90..90°，地平为 0
        public double rangeKm; // 斜距
    }

    /** 解析一组 TLE 三行（名称 / line1 / line2），返回 null 表示格式错误。 */
    public static Sat parseTle(String name, String line1, String line2) {
        if (line1 == null || line2 == null) return null;
        if (line1.length() < 68 || line2.length() < 68) return null;
        if (line1.charAt(0) != '1' || line2.charAt(0) != '2') return null;
        try {
            int id1 = (int) num(line1, 2, 7);
            int id2 = (int) num(line2, 2, 7);
            if (id1 != id2) return null;
            String ep = line1.substring(18, 32).trim();
            if (ep.length() < 7) return null;
            int yr2 = Integer.parseInt(ep.substring(0, 2));
            int year = yr2 > 56 ? 1900 + yr2 : 2000 + yr2;
            int doy = Integer.parseInt(ep.substring(2, 5));
            double dfrac = Double.parseDouble("0" + ep.substring(5).trim());
            Calendar cal = Calendar.getInstance(TimeZone.getTimeZone("UTC"));
            cal.clear();
            cal.set(year, 0, 1, 0, 0, 0);
            long epochMs = cal.getTimeInMillis()
                    + (long) ((doy - 1 + dfrac) * 86400000.0);

            Sgp4ElsetRec rec = new Sgp4ElsetRec();
            rec.satnum = id1;
            rec.epochyr = yr2;
            rec.classification = line1.charAt(7);
            rec.bstar = implicitDecimal(line1.charAt(53), line1, 54, 59)
                    * Math.pow(10.0, num(line1, 59, 61));
            double ndotRaw = implicitDecimal(line1.charAt(33), line1, 35, 44);
            double nddotRaw = implicitDecimal(line1.charAt(44), line1, 45, 50)
                    * Math.pow(10.0, num(line1, 50, 52));
            rec.inclo = num(line2, 8, 16) * RAD;
            rec.nodeo = num(line2, 17, 25) * RAD;
            rec.ecco = implicitDecimal('+', line2, 26, 33);
            rec.argpo = num(line2, 34, 42) * RAD;
            rec.mo = num(line2, 43, 51) * RAD;
            double nRevDay = num(line2, 52, 63);
            rec.no_kozai = nRevDay / XPDOTP;
            rec.ndot = ndotRaw / (XPDOTP * 1440.0);
            rec.nddot = nddotRaw / (XPDOTP * 1440.0 * 1440.0);
            rec.elnum = (long) num(line1, 64, 68);
            rec.revnum = (long) num(line2, 63, 68);

            double jd = epochMs / 86400000.0 + 2440587.5;
            rec.jdsatepoch = Math.floor(jd);
            rec.jdsatepochF = jd - rec.jdsatepoch;
            rec.epochdays = doy + dfrac;

            if (!Sgp4Core.sgp4init('a', rec)) return null;
            Sat s = new Sat();
            s.name = name == null ? ("NORAD " + id1) : name.trim();
            s.norad = id1;
            s.epochMs = epochMs;
            s.rec = rec;
            return s;
        } catch (Throwable t) {
            return null;
        }
    }

    /** 解析整份 TLE 文本（支持 3 行一组或 2 行一组、空行与 CelesTrak 标题行）。 */
    public static List<Sat> parseText(String text) {
        List<Sat> out = new ArrayList<>();
        if (text == null) return out;
        String[] lines = text.split("\r?\n");
        for (int i = 0; i < lines.length; i++) {
            String l = lines[i];
            if (l == null) continue;
            if (l.startsWith("1 ") && l.length() >= 68 && i + 1 < lines.length
                    && lines[i + 1] != null && lines[i + 1].startsWith("2 ")
                    && lines[i + 1].length() >= 68) {
                String nm = i > 0 ? lines[i - 1].trim() : "";
                if (nm.startsWith("1 ") || nm.length() == 0) nm = "NORAD " + (int) num(l, 2, 7);
                Sat s = parseTle(nm, l, lines[i + 1]);
                if (s != null) out.add(s);
                i++;
            }
        }
        return out;
    }

    /** 传播到指定 UTC 时刻，求相对观测者（纬度/经度°，海拔 km）的方位仰角。 */
    public static Look look(Sat sat, long atMs, double obsLatDeg, double obsLonDeg, double obsAltKm) {
        if (sat == null || sat.rec == null) return null;
        double tsince = (atMs - sat.epochMs) / 60000.0;
        double[] r = new double[3];
        double[] v = new double[3];
        if (!Sgp4Core.sgp4(sat.rec, tsince, r, v)) return null;
        double jd = atMs / 86400000.0 + 2440587.5;
        double gmst = Sgp4Core.gstime(jd);
        double cg = Math.cos(gmst), sg = Math.sin(gmst);
        double sx = r[0] * cg + r[1] * sg;
        double sy = -r[0] * sg + r[1] * cg;
        double sz = r[2];

        double[] obs = geodeticToEcef(obsLatDeg, obsLonDeg, obsAltKm);
        double dx = sx - obs[0], dy = sy - obs[1], dz = sz - obs[2];
        double lat = obsLatDeg * RAD, lon = obsLonDeg * RAD;
        double sl = Math.sin(lat), cl = Math.cos(lat);
        double so = Math.sin(lon), co = Math.cos(lon);
        double east = -so * dx + co * dy;
        double north = -sl * co * dx - sl * so * dy + cl * dz;
        double up = cl * co * dx + cl * so * dy + sl * dz;
        double horiz = Math.sqrt(east * east + north * north);
        Look lk = new Look();
        lk.az = (float) ((Math.atan2(east, north) * DEG + 360.0) % 360.0);
        lk.el = (float) (Math.atan2(up, horiz) * DEG);
        lk.rangeKm = Math.sqrt(dx * dx + dy * dy + dz * dz);
        return lk;
    }

    /** 地理坐标（度，km）→ ECEF（km），Bowring 迭代。 */
    public static double[] geodeticToEcef(double latDeg, double lonDeg, double altKm) {
        double e2 = F * (2.0 - F);
        double lat = latDeg * RAD, lon = lonDeg * RAD;
        double sl = Math.sin(lat), cl = Math.cos(lat);
        double n = RE_KM / Math.sqrt(1.0 - e2 * sl * sl);
        double p = (n + altKm) * cl;
        return new double[]{p * Math.cos(lon), p * Math.sin(lon),
                (n * (1.0 - e2) + altKm) * sl};
    }

    /** ECEF(km) → 地理坐标 [latDeg, lonDeg, altKm]。 */
    public static double[] ecefToGeodetic(double x, double y, double z) {
        double e2 = F * (2.0 - F);
        double lon = Math.atan2(y, x);
        double p = Math.sqrt(x * x + y * y);
        double lat = Math.atan2(z, p * (1.0 - e2));
        double h = 0;
        for (int i = 0; i < 6; i++) {
            double sl = Math.sin(lat);
            double n = RE_KM / Math.sqrt(1.0 - e2 * sl * sl);
            h = p / Math.max(1e-9, Math.cos(lat)) - n;
            lat = Math.atan2(z, p * (1.0 - e2 * n / (n + h)));
        }
        return new double[]{lat * DEG, lon * DEG, h};
    }

    /** 从 TLE 名称推断星座（用于雷达图着色）。 */
    public static int constellationOf(String name) {
        if (name == null) return NmeaSky.CONST_UNKNOWN;
        String n = name.toUpperCase(java.util.Locale.US);
        if (n.contains("GPS") || n.contains("NAVSTAR") || n.startsWith("PRN")) return NmeaSky.CONST_GPS;
        if (n.contains("BEIDOU") || n.contains("BDS") || n.startsWith("BD")) return NmeaSky.CONST_BEIDOU;
        if (n.contains("GLONASS") || n.startsWith("COSMOS")) return NmeaSky.CONST_GLONASS;
        if (n.contains("GALILEO") || n.startsWith("GSAT")) return NmeaSky.CONST_GALILEO;
        if (n.contains("QZSS") || n.startsWith("QZS")) return NmeaSky.CONST_QZSS;
        return NmeaSky.CONST_UNKNOWN;
    }

    /** 读取 TLE 固定列浮点数（TLE 无小数点）。 */
    private static double num(String s, int from, int to) {
        String t = s.substring(from, to).trim();
        return Double.parseDouble(t);
    }

    /** 读取隐含小数点的 TLE 数值：首位为符号，之后小数点在符号后。 */
    private static double implicitDecimal(char signChar, String s, int from, int to) {
        String t = s.substring(from, to).trim();
        if (t.length() == 0) t = "0";
        double v = Double.parseDouble("0." + t);
        return (signChar == '-') ? -v : v;
    }
}
