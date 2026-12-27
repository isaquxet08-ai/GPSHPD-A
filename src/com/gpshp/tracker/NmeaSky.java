package com.gpshp.tracker;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * v1.9.16 BETA · NMEA 卫星解析（纯逻辑，可单测）。
 *
 * 解析 GNSS 芯片输出的 GGA / GSA / GSV 报文，得到卫星方位角、仰角、信噪比与
 * HDOP / PDOP / VDOP。GSV 支持一星多句（最多 4 星/句）与多 talker 合并。
 * 只读原文，不修改 RawLogger 保存的原样日志。
 */
public final class NmeaSky {
    private NmeaSky() {}

    public static final int CONST_UNKNOWN = 0;
    public static final int CONST_GPS = 1;
    public static final int CONST_BEIDOU = 2;
    public static final int CONST_GLONASS = 3;
    public static final int CONST_GALILEO = 4;
    public static final int CONST_QZSS = 5;
    public static final int CONST_IRNSS = 6;

    /** 单颗卫星（方位 0-360，仰角 0-90，信噪比 dBHz 或 GSV C/N0）。 */
    public static final class Sat {
        public String id;
        public int constellation;
        public float azim;
        public float elev;
        public float snr;
        public boolean used;

        public Sat(String id, int constellation, float azim, float elev, float snr, boolean used) {
            this.id = id;
            this.constellation = constellation;
            this.azim = azim;
            this.elev = elev;
            this.snr = snr;
            this.used = used;
        }
    }

    /** 一次解析周期累积出的天空状态。 */
    public static final class Fix {
        public int quality = 0;
        public int satsUsed = 0;
        public float hdop = -1f;
        public float pdop = -1f;
        public float vdop = -1f;
        public final List<Sat> sats = new ArrayList<>();
        /** 按 PRN 合并/更新一颗星（高 SNR 优先）。 */
        public void put(Sat s) {
            if (s == null || s.id == null) return;
            for (int i = 0; i < sats.size(); i++) {
                Sat old = sats.get(i);
                if (old.id.equals(s.id) && old.constellation == s.constellation) {
                    if (s.snr > old.snr || (s.snr == old.snr && s.used)) {
                        old.azim = s.azim;
                        old.elev = s.elev;
                        old.snr = s.snr;
                        old.used |= s.used;
                    }
                    return;
                }
            }
            sats.add(s);
        }
        public void clearSats() { sats.clear(); }
    }

    /** GSV 多句缓存：key = talker + ':' + signalId。 */
    private static final Map<String, Map<Integer, String[]>> GSV_PARTS =
            new HashMap<>();

    /** 解析 talker 前缀（$GPGGA → GP，$BDGSV → BD）。返回 null 表示非 NMEA 语句。 */
    public static String talker(String sentence) {
        if (sentence == null || sentence.length() < 6 || sentence.charAt(0) != '$') return null;
        int comma = sentence.indexOf(',');
        if (comma < 6) return null;
        return sentence.substring(1, 3);
    }

    public static String sentenceType(String sentence) {
        if (sentence == null || sentence.length() < 6 || sentence.charAt(0) != '$') return null;
        int comma = sentence.indexOf(',');
        if (comma < 6) return null;
        return sentence.substring(3, comma);
    }

    /** 标准 NMEA 校验和（XOR，* 之后的 2 位十六进制）。 */
    public static boolean validChecksum(String sentence) {
        if (sentence == null || sentence.length() < 8) return false;
        int star = sentence.indexOf('*');
        if (star < 5 || star + 2 >= sentence.length()) return false;
        int xor = 0;
        for (int i = 1; i < star; i++) xor ^= sentence.charAt(i);
        int expect = hexVal(sentence.charAt(star + 1)) * 16 + hexVal(sentence.charAt(star + 2));
        return expect >= 0 && xor == expect;
    }

    private static int hexVal(char c) {
        if (c >= '0' && c <= '9') return c - '0';
        if (c >= 'A' && c <= 'F') return c - 'A' + 10;
        if (c >= 'a' && c <= 'f') return c - 'a' + 10;
        return -1;
    }

    /** 由 talker 推断星座（GN 组合系统视作 GPS 兜底，具体以卫星 PRN 修正）。 */
    public static int constellationOfTalker(String talker) {
        if (talker == null) return CONST_UNKNOWN;
        if ("GP".equals(talker)) return CONST_GPS;
        if ("BD".equals(talker)) return CONST_BEIDOU;
        if ("GL".equals(talker)) return CONST_GLONASS;
        if ("GA".equals(talker)) return CONST_GALILEO;
        if ("QZ".equals(talker)) return CONST_QZSS;
        if ("IR".equals(talker)) return CONST_IRNSS;
        return CONST_UNKNOWN;
    }

    /** v1.9.18：明确 talker 优先于 PRN，修 MTK 平台 201-202 北斗/QZSS 重叠号段误判。 */
    public static int constellationOf(String talker, int prn) {
        int c = constellationOfTalker(talker);
        if (c == CONST_UNKNOWN) c = constellationOfPrn(prn);
        return c;
    }

    /** 由 PRN 号修正星座：GPS 1-32、SBAS 33-64、GLONASS 65-96、QZSS 193-202、BeiDou 201-263、Galileo 301-336。 */
    public static int constellationOfPrn(int prn) {
        if (prn >= 1 && prn <= 32) return CONST_GPS;
        if (prn >= 65 && prn <= 96) return CONST_GLONASS;
        if (prn >= 193 && prn <= 202) return CONST_QZSS;
        if (prn >= 201 && prn <= 263) return CONST_BEIDOU;
        if (prn >= 301 && prn <= 336) return CONST_GALILEO;
        return CONST_UNKNOWN;
    }

    public static String constellationName(int c) {
        switch (c) {
            case CONST_GPS: return "GPS";
            case CONST_BEIDOU: return "北斗";
            case CONST_GLONASS: return "GLONASS";
            case CONST_GALILEO: return "Galileo";
            case CONST_QZSS: return "QZSS";
            case CONST_IRNSS: return "IRNSS";
            default: return "其他";
        }
    }

    /** 将 Android GnssStatus.CONSTELLATION_* 映射到本类常量。 */
    public static int constellationFromAndroid(int c) {
        try {
            if (c == android.location.GnssStatus.CONSTELLATION_GPS) return CONST_GPS;
            if (c == android.location.GnssStatus.CONSTELLATION_BEIDOU) return CONST_BEIDOU;
            if (c == android.location.GnssStatus.CONSTELLATION_GLONASS) return CONST_GLONASS;
            if (c == android.location.GnssStatus.CONSTELLATION_GALILEO) return CONST_GALILEO;
            if (c == android.location.GnssStatus.CONSTELLATION_QZSS) return CONST_QZSS;
            if (c == android.location.GnssStatus.CONSTELLATION_IRNSS) return CONST_IRNSS;
        } catch (Throwable ignored) { }
        return CONST_UNKNOWN;
    }

    /** 喂入一句 NMEA，更新 fix。返回是否识别并处理。 */
    public static synchronized boolean feed(String sentence, Fix fix) {
        if (sentence == null || fix == null) return false;
        int star = sentence.indexOf('*');
        String body = star > 0 ? sentence.substring(0, star) : sentence;
        String talker = talker(body);
        String type = sentenceType(body);
        if (talker == null || type == null) return false;
        String[] f = body.split(",", -1);
        if ("GGA".equals(type)) {
            // $xxGGA,time,lat,lon,quality,numSat,hdop,alt,...
            if (f.length > 8) {
                fix.quality = parseInt(f[6]);
                fix.satsUsed = parseInt(f[7]);
                float hdop = parseFloat(f[8]);
                if (hdop > 0) fix.hdop = hdop;
            }
            return true;
        }
        if ("GSA".equals(type)) {
            // $xxGSA,mode,fixType,prn1..prn12,pdop,hdop,vdop
            if (f.length >= 18) {
                for (int i = 3; i <= 14; i++) {
                    int prn = parseInt(f[i]);
                    if (prn > 0) {
                        int c = constellationOf(talker, prn);
                        fix.put(new Sat("P" + prn, c, 0f, 0f, -1f, true));
                    }
                }
                float pdop = parseFloat(f[15]);
                float hdop = parseFloat(f[16]);
                float vdop = parseFloat(f[17]);
                if (pdop > 0) fix.pdop = pdop;
                if (hdop > 0) fix.hdop = hdop;
                if (vdop > 0) fix.vdop = vdop;
            }
            return true;
        }
        if ("GSV".equals(type)) {
            // $xxGSV,totalMsg,msgNo,totalSats, [prn,elev,azim,snr] x4, signalId
            if (f.length < 4) return false;
            int totalMsg = parseInt(f[1]);
            int msgNo = parseInt(f[2]);
            if (totalMsg < 1 || totalMsg > 9 || msgNo < 1 || msgNo > totalMsg) return false;
            String signalId = f.length > 20 ? f[20].trim() : "";
            String key = talker + ":" + signalId;
            Map<Integer, String[]> group = GSV_PARTS.get(key);
            if (group == null) {
                group = new HashMap<>();
                GSV_PARTS.put(key, group);
            }
            if (GSV_PARTS.size() > 12) GSV_PARTS.clear();
            group.put(msgNo, f);
            if (group.size() != totalMsg) return false;
            int defaultConst = constellationOfTalker(talker);
            for (int m = 1; m <= totalMsg; m++) {
                String[] msg = group.get(m);
                if (msg == null) return false;
                for (int i = 4; i + 3 < msg.length && i <= 19; i += 4) {
                    int prn = parseInt(msg[i]);
                    if (prn <= 0) continue;
                    float elev = parseFloat(msg[i + 1]);
                    float azim = parseFloat(msg[i + 2]);
                    float snr = parseFloat(msg[i + 3]);
                    int c = constellationOf(talker, prn);
                    if (c == CONST_UNKNOWN) c = defaultConst;
                    if (c == CONST_UNKNOWN) c = CONST_GPS;
                    // 匹配 GSA 中已标记为参与定位的星
                    boolean used = false;
                    for (int k = 0; k < fix.sats.size(); k++) {
                        Sat s = fix.sats.get(k);
                        if (s.id.equals("P" + prn)) { used = true; break; }
                    }
                    fix.put(new Sat("P" + prn, c, azim, elev, snr, used));
                }
            }
            group.clear();
            return true;
        }
        return false;
    }

    /** 清空 GSV 多句缓存（开始新一轮采集时调用）。 */
    public static void reset() {
        synchronized (GSV_PARTS) { GSV_PARTS.clear(); }
    }

    private static int parseInt(String s) {
        if (s == null) return 0;
        s = s.trim();
        if (s.length() == 0) return 0;
        try { return Integer.parseInt(s); } catch (NumberFormatException e) { return 0; }
    }

    private static float parseFloat(String s) {
        if (s == null) return -1f;
        s = s.trim();
        if (s.length() == 0) return -1f;
        try { return Float.parseFloat(s); } catch (NumberFormatException e) { return -1f; }
    }
}
