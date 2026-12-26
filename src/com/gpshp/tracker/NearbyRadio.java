package com.gpshp.tracker;

import android.Manifest;
import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothManager;
import android.bluetooth.le.AdvertiseCallback;
import android.bluetooth.le.AdvertiseData;
import android.bluetooth.le.AdvertiseSettings;
import android.bluetooth.le.BluetoothLeAdvertiser;
import android.bluetooth.le.BluetoothLeScanner;
import android.bluetooth.le.ScanCallback;
import android.bluetooth.le.ScanRecord;
import android.bluetooth.le.ScanResult;
import android.bluetooth.le.ScanSettings;
import android.content.Context;
import android.content.pm.PackageManager;
import android.os.Build;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * v1.9.1 实验性功能：向周围广播自己 + 发现周围 GPSHP 设备。
 * 纯离线蓝牙 BLE 广播，不经任何服务器；只广播昵称、最近位置、运动状态和范围半径。
 * 广播包 = 自定义 manufacturer data：
 * [0]      magic 0xA7
 * [1]      flags：bit7-6=版本(01) / bit5-4=状态(空闲/记录中/已暂停) / bit3=有位置 / bit2=有方位
 * [2..5]   纬度 int32 大端（×1e7）
 * [6..9]   经度 int32 大端（×1e7）
 * [10..11] packed：高 5 位=半径编码（×10 米，0=不限）/ 低 9 位=方位角（0-359，511=无）
 * [12..]   昵称 UTF-8（最多 12 字节，按字符边界截断）
 * 总长最多 24 字节，避免 legacy 广播 31 字节上限被系统 flags 挤爆。
 */
public class NearbyRadio {
    /** 测试用的 16-bit 公司 ID（真实广播不解析它）。 */
    public static final int COMPANY_ID = 0xFFFF;
    public static final int DEFAULT_RADIUS_M = 50;
    /** 可选广播范围（米）：默认 50 米。 */
    public static final int[] RADIUS_LEVELS = {10, 30, 50, 100, 200};
    public static final int STATE_IDLE = 0;
    public static final int STATE_RECORDING = 1;
    public static final int STATE_PAUSED = 2;
    public static final int MAX_NAME_BYTES = 12;
    public static final int MAX_PAYLOAD = 24;
    static final int HEADER_LEN = 12;
    private static final byte MAGIC = (byte) 0xA7;
    private static final int VERSION = 1;
    private static final long PEER_TTL_MS = 15000L;
    /** 1 米处参考信号强度（典型 BLE 广播值），仅用于粗估距离。 */
    private static final double RSSI_TX_POWER_AT_1M = -59.0;
    private static final String DEFAULT_NAME = "GPSHP 用户";
    private static final String[] BEARING_NAMES = {"北", "东北", "东", "东南", "南", "西南", "西", "西北"};

    /** 解析出来的广播内容。 */
    public static class Message {
        public final String name;
        public final boolean hasLoc;
        public final double lat, lon;
        public final int state;
        public final int radiusM;
        public final boolean hasBearing;
        public final int bearingDeg;

        public Message(String name, boolean hasLoc, double lat, double lon, int state,
                       int radiusM, boolean hasBearing, int bearingDeg) {
            this.name = name;
            this.hasLoc = hasLoc;
            this.lat = lat;
            this.lon = lon;
            this.state = state;
            this.radiusM = radiusM;
            this.hasBearing = hasBearing;
            this.bearingDeg = bearingDeg;
        }
    }

    /** 扫描到的一台周围设备（含计算出的距离 / 方位，供界面与地图使用）。 */
    public static class Peer {
        public String address;
        public String name;
        public boolean hasLoc;
        public double lat, lon;
        public int state;
        public int radiusM;
        public boolean hasBearing;
        public int bearingDeg;
        public int rssi;
        public long lastSeenMs;
        /** 光谱色相 0-359，同一设备稳定不变。 */
        public int hue;
        public double distanceM = -1;
        public boolean distanceIsGeo;
        public double bearingFromMe = -1;

        public Peer copy() {
            Peer c = new Peer();
            c.address = address;
            c.name = name;
            c.hasLoc = hasLoc;
            c.lat = lat;
            c.lon = lon;
            c.state = state;
            c.radiusM = radiusM;
            c.hasBearing = hasBearing;
            c.bearingDeg = bearingDeg;
            c.rssi = rssi;
            c.lastSeenMs = lastSeenMs;
            c.hue = hue;
            c.distanceM = distanceM;
            c.distanceIsGeo = distanceIsGeo;
            c.bearingFromMe = bearingFromMe;
            return c;
        }
    }

    // ===================== 纯逻辑（可在桌面 JVM 单测） =====================

    public static boolean validGeo(double lat, double lon) {
        return !Double.isNaN(lat) && !Double.isNaN(lon)
                && !Double.isInfinite(lat) && !Double.isInfinite(lon)
                && lat >= -90.0 && lat <= 90.0 && lon >= -180.0 && lon <= 180.0;
    }

    /** 把「米」编码为 5 位单位（每单位 10 米，0 表示不限制）。 */
    public static int encodeRadiusCode(int radiusM) {
        if (radiusM <= 0) return 0;
        int code = (int) Math.round(radiusM / 10.0);
        if (code < 1) code = 1;
        if (code > 31) code = 31;
        return code;
    }

    public static int decodeRadiusCode(int code) {
        if (code <= 0) return 0;
        if (code > 31) code = 31;
        return code * 10;
    }

    public static int clampBearing(float bearing) {
        int b = Math.round(bearing);
        return ((b % 360) + 360) % 360;
    }

    /** 把任意半径值收敛到可选档位里最接近的一档（默认 50 米）。 */
    public static int nearestRadius(int radiusM) {
        if (radiusM <= 0) return DEFAULT_RADIUS_M;
        int best = DEFAULT_RADIUS_M;
        int bestDiff = Integer.MAX_VALUE;
        for (int l : RADIUS_LEVELS) {
            int d = Math.abs(l - radiusM);
            if (d < bestDiff) {
                bestDiff = d;
                best = l;
            }
        }
        return best;
    }

    public static int stateCode(boolean tracking, boolean paused) {
        if (!tracking) return STATE_IDLE;
        return paused ? STATE_PAUSED : STATE_RECORDING;
    }

    public static String stateName(int state) {
        if (state == STATE_RECORDING) return "记录中";
        if (state == STATE_PAUSED) return "已暂停";
        return "空闲";
    }

    /** 按 UTF-8 字节上限截断，绝不拆开多字节字符（不会出现乱码）。 */
    public static String truncateUtf8(String s, int maxBytes) {
        if (s == null || maxBytes <= 0) return "";
        byte[] all = s.getBytes(StandardCharsets.UTF_8);
        if (all.length <= maxBytes) return s;
        int used = 0;
        int end = 0;
        for (int i = 0; i < s.length(); ) {
            int cp = s.codePointAt(i);
            int n = cp < 0x80 ? 1 : (cp < 0x800 ? 2 : (cp < 0x10000 ? 3 : 4));
            if (used + n > maxBytes) break;
            used += n;
            i += Character.charCount(cp);
            end = i;
        }
        return s.substring(0, end);
    }

    private static void putInt(byte[] b, int off, int v) {
        b[off] = (byte) ((v >> 24) & 0xFF);
        b[off + 1] = (byte) ((v >> 16) & 0xFF);
        b[off + 2] = (byte) ((v >> 8) & 0xFF);
        b[off + 3] = (byte) (v & 0xFF);
    }

    private static int getInt(byte[] b, int off) {
        return ((b[off] & 0xFF) << 24) | ((b[off + 1] & 0xFF) << 16)
                | ((b[off + 2] & 0xFF) << 8) | (b[off + 3] & 0xFF);
    }

    public static byte[] buildPayload(String name, int state, boolean hasLoc, double lat, double lon,
                                      int radiusM, boolean hasBearing, int bearingDeg) {
        if (!validGeo(lat, lon)) hasLoc = false;
        String n = name == null ? "" : name.trim();
        if (n.isEmpty()) n = DEFAULT_NAME;
        n = truncateUtf8(n, MAX_NAME_BYTES);
        byte[] nb = n.getBytes(StandardCharsets.UTF_8);
        byte[] out = new byte[HEADER_LEN + nb.length];
        out[0] = MAGIC;
        int flags = ((VERSION & 3) << 6) | ((state & 3) << 4)
                | (hasLoc ? 0x08 : 0) | (hasBearing ? 0x04 : 0);
        out[1] = (byte) flags;
        putInt(out, 2, hasLoc ? (int) Math.round(lat * 1e7) : 0);
        putInt(out, 6, hasLoc ? (int) Math.round(lon * 1e7) : 0);
        int packed = ((encodeRadiusCode(radiusM) & 0x1F) << 9)
                | ((hasBearing ? clampBearing(bearingDeg) : 0x1FF) & 0x1FF);
        out[10] = (byte) ((packed >> 8) & 0xFF);
        out[11] = (byte) (packed & 0xFF);
        System.arraycopy(nb, 0, out, HEADER_LEN, nb.length);
        return out;
    }

    public static Message parsePayload(byte[] d) {
        if (d == null || d.length < HEADER_LEN) return null;
        if (d[0] != MAGIC) return null;
        int flags = d[1] & 0xFF;
        int version = (flags >> 6) & 3;
        if (version != VERSION) return null;
        int state = (flags >> 4) & 3;
        if (state > STATE_PAUSED) state = STATE_IDLE;
        boolean hasLoc = (flags & 0x08) != 0;
        boolean hasBearingFlag = (flags & 0x04) != 0;
        double lat = getInt(d, 2) / 1e7;
        double lon = getInt(d, 6) / 1e7;
        if (hasLoc && !validGeo(lat, lon)) hasLoc = false;
        int packed = ((d[10] & 0xFF) << 8) | (d[11] & 0xFF);
        int radiusM = decodeRadiusCode((packed >>> 9) & 0x1F);
        int bd = packed & 0x1FF;
        boolean hasBearing = hasBearingFlag && bd <= 359;
        int nameLen = d.length - HEADER_LEN;
        String name = nameLen > 0 ? new String(d, HEADER_LEN, nameLen, StandardCharsets.UTF_8).trim() : "";
        if (name.isEmpty()) name = DEFAULT_NAME;
        return new Message(name, hasLoc, lat, lon, state, radiusM, hasBearing, hasBearing ? bd : 0);
    }

    /** 设备地址 → 稳定光谱色相 0-359（相近设备也尽量分散到不同颜色）。 */
    public static int hueForAddress(String address) {
        if (address == null || address.isEmpty()) return 0;
        int h = address.hashCode();
        h ^= (h >>> 16);
        h *= 0x45d9f3b;
        h ^= (h >>> 16);
        return ((h % 360) + 360) % 360;
    }

    /** RSSI 粗估距离（米）：-59 dBm ≈ 1 m，-79 ≈ 10 m，-99 ≈ 100 m；仅作参考。 */
    public static double estimateDistanceM(int rssi) {
        double d = Math.pow(10.0, (RSSI_TX_POWER_AT_1M - rssi) / 20.0);
        if (d < 0.3) d = 0.3;
        if (d > 9999) d = 9999;
        return d;
    }

    public static double haversineM(double lat1, double lon1, double lat2, double lon2) {
        double r = 6371000.0;
        double p1 = Math.toRadians(lat1), p2 = Math.toRadians(lat2);
        double dp = Math.toRadians(lat2 - lat1);
        double dl = Math.toRadians(lon2 - lon1);
        double a = Math.sin(dp / 2) * Math.sin(dp / 2)
                + Math.cos(p1) * Math.cos(p2) * Math.sin(dl / 2) * Math.sin(dl / 2);
        return 2 * r * Math.asin(Math.min(1.0, Math.sqrt(a)));
    }

    public static double bearingDeg(double lat1, double lon1, double lat2, double lon2) {
        double p1 = Math.toRadians(lat1), p2 = Math.toRadians(lat2);
        double dl = Math.toRadians(lon2 - lon1);
        double y = Math.sin(dl) * Math.cos(p2);
        double x = Math.cos(p1) * Math.sin(p2) - Math.sin(p1) * Math.cos(p2) * Math.cos(dl);
        double deg = Math.toDegrees(Math.atan2(y, x));
        return (deg + 360.0) % 360.0;
    }

    public static String bearingName(double deg) {
        double d = ((deg % 360.0) + 360.0) % 360.0;
        int idx = (int) Math.round(d / 45.0) % 8;
        return BEARING_NAMES[idx];
    }

    /** 周围设备的距离文案：优先两点地理距离；否则 RSSI 估算并标注。 */
    public static String distanceLabel(Peer p) {
        if (p == null || p.distanceM < 0) return "距离未知";
        String d;
        if (p.distanceM < 100) d = Math.round(p.distanceM) + " 米";
        else if (p.distanceM < 1000) d = (Math.round(p.distanceM / 10.0) * 10) + " 米";
        else d = String.format(Locale.US, "%.1f 公里", p.distanceM / 1000.0);
        String s = "约 " + d + (p.distanceIsGeo ? "" : "（信号估算）");
        if (p.bearingFromMe >= 0) s += " · " + bearingName(p.bearingFromMe) + "方向";
        return s;
    }

    public static String[] requiredPermissions() {
        if (Build.VERSION.SDK_INT >= 31) {
            return new String[]{
                    Manifest.permission.BLUETOOTH_ADVERTISE,
                    Manifest.permission.BLUETOOTH_SCAN,
                    Manifest.permission.BLUETOOTH_CONNECT
            };
        }
        return new String[]{Manifest.permission.ACCESS_FINE_LOCATION};
    }

    public static boolean hasPermissions(Context c) {
        if (c == null) return false;
        try {
            for (String p : requiredPermissions()) {
                if (c.checkSelfPermission(p) != PackageManager.PERMISSION_GRANTED) return false;
            }
            return true;
        } catch (Throwable t) {
            return false;
        }
    }

    private static int txPowerForRadius(int radiusM) {
        if (radiusM <= 10) return AdvertiseSettings.ADVERTISE_TX_POWER_LOW;
        if (radiusM <= 50) return AdvertiseSettings.ADVERTISE_TX_POWER_MEDIUM;
        return AdvertiseSettings.ADVERTISE_TX_POWER_HIGH;
    }

    // ===================== Android 蓝牙广播与扫描 =====================

    private final Context ctx;
    private BluetoothLeAdvertiser advertiser;
    private AdvertiseCallback advertiseCallback;
    private volatile boolean advertising = false;
    private byte[] lastPayload;
    private int lastRadiusM = -1;
    private String lastError = "";

    private BluetoothLeScanner scanner;
    private ScanCallback scanCallback;
    private volatile boolean scanning = false;
    private String ownAddress = "";
    private final Map<String, Peer> peerMap = new LinkedHashMap<>();

    public NearbyRadio(Context c) {
        this.ctx = c.getApplicationContext();
    }

    private BluetoothAdapter adapter() {
        try {
            BluetoothManager bm = (BluetoothManager) ctx.getSystemService(Context.BLUETOOTH_SERVICE);
            return bm == null ? null : bm.getAdapter();
        } catch (Throwable t) {
            return null;
        }
    }

    private String checkReady() {
        if (!hasPermissions(ctx)) {
            return Build.VERSION.SDK_INT >= 31 ? "缺少「附近的设备」权限" : "缺少定位权限";
        }
        BluetoothAdapter a = adapter();
        if (a == null) return "本机不支持蓝牙";
        try {
            if (!a.isEnabled()) return "蓝牙未开启，请先打开系统蓝牙";
        } catch (SecurityException e) {
            return "缺少蓝牙权限";
        }
        return null;
    }

    /** 开始广播；返回 null 表示已提交给系统，否则返回错误文案。 */
    public String startBroadcast(byte[] payload, int radiusM) {
        if (payload == null || payload.length == 0) return "广播内容为空";
        stopBroadcast();
        String err = checkReady();
        if (err != null) {
            lastError = err;
            return err;
        }
        try {
            BluetoothAdapter a = adapter();
            if (a == null || !a.isMultipleAdvertisementSupported()) {
                lastError = "本机不支持 BLE 广播";
                return lastError;
            }
            BluetoothLeAdvertiser adv = a.getBluetoothLeAdvertiser();
            if (adv == null) {
                lastError = "BLE 广播不可用（请确认蓝牙已开启）";
                return lastError;
            }
            AdvertiseSettings settings = new AdvertiseSettings.Builder()
                    .setAdvertiseMode(AdvertiseSettings.ADVERTISE_MODE_LOW_LATENCY)
                    .setTxPowerLevel(txPowerForRadius(radiusM))
                    .setConnectable(false)
                    .setTimeout(0)
                    .build();
            AdvertiseData data = new AdvertiseData.Builder()
                    .setIncludeDeviceName(false)
                    .setIncludeTxPowerLevel(false)
                    .addManufacturerData(COMPANY_ID, payload)
                    .build();
            advertiser = adv;
            advertiseCallback = new AdvertiseCallback() {
                @Override public void onStartSuccess(AdvertiseSettings s) {
                    advertising = true;
                    lastError = "";
                }

                @Override public void onStartFailure(int errorCode) {
                    advertising = false;
                    lastPayload = null;
                    lastRadiusM = -1;
                    lastError = "广播启动失败（错误码 " + errorCode + "，可能蓝牙被占用或已关闭）";
                }
            };
            lastPayload = payload.clone();
            lastRadiusM = radiusM;
            lastError = "";
            adv.startAdvertising(settings, data, advertiseCallback);
            return null;
        } catch (Throwable t) {
            lastError = "广播启动失败：" + (t.getMessage() == null ? t.toString() : t.getMessage());
            return lastError;
        }
    }

    /** 内容或半径变化时才重启广播，避免每秒反复开关。 */
    public String updateBroadcast(byte[] payload, int radiusM) {
        if (payload == null) return "广播内容为空";
        if (lastPayload != null && Arrays.equals(payload, lastPayload) && radiusM == lastRadiusM) {
            return null;
        }
        return startBroadcast(payload, radiusM);
    }

    public void stopBroadcast() {
        advertising = false;
        lastPayload = null;
        lastRadiusM = -1;
        BluetoothLeAdvertiser adv = advertiser;
        AdvertiseCallback cb = advertiseCallback;
        advertiser = null;
        advertiseCallback = null;
        if (adv != null && cb != null) {
            try { adv.stopAdvertising(cb); } catch (Throwable ignored) { }
        }
    }

    public boolean isAdvertising() { return advertising; }

    public String lastError() { return lastError == null ? "" : lastError; }

    /** 开始扫描周围正在广播的 GPSHP 设备；返回 null 表示已开始。 */
    public String startScan() {
        if (scanning) return null;
        String err = checkReady();
        if (err != null) return err;
        try {
            BluetoothAdapter a = adapter();
            BluetoothLeScanner sc = a == null ? null : a.getBluetoothLeScanner();
            if (sc == null) return "扫描不可用（请确认蓝牙已开启）";
            try {
                ownAddress = a.getAddress();
                if (ownAddress == null) ownAddress = "";
            } catch (Throwable ignored) {
                ownAddress = "";
            }
            synchronized (peerMap) { peerMap.clear(); }
            scanner = sc;
            scanCallback = new ScanCallback() {
                @Override public void onScanResult(int callbackType, ScanResult result) {
                    handleScanResult(result);
                }

                @Override public void onScanFailed(int errorCode) {
                    scanning = false;
                    lastError = "扫描失败（错误码 " + errorCode + "）";
                }
            };
            ScanSettings ss = new ScanSettings.Builder()
                    .setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY)
                    .build();
            sc.startScan(null, ss, scanCallback);
            scanning = true;
            return null;
        } catch (Throwable t) {
            return "扫描启动失败：" + (t.getMessage() == null ? t.toString() : t.getMessage());
        }
    }

    public void stopScan() {
        if (!scanning) {
            scanner = null;
            scanCallback = null;
            return;
        }
        scanning = false;
        BluetoothLeScanner sc = scanner;
        ScanCallback cb = scanCallback;
        scanner = null;
        scanCallback = null;
        if (sc != null && cb != null) {
            try { sc.stopScan(cb); } catch (Throwable ignored) { }
        }
        synchronized (peerMap) { peerMap.clear(); }
    }

    public boolean isScanning() { return scanning; }

    private void handleScanResult(ScanResult result) {
        try {
            if (result == null || result.getDevice() == null) return;
            ScanRecord rec = result.getScanRecord();
            if (rec == null) return;
            byte[] raw = rec.getManufacturerSpecificData(COMPANY_ID);
            if (raw == null || raw.length < HEADER_LEN || raw[0] != MAGIC) return;
            Message m = parsePayload(raw);
            if (m == null) return;
            String addr;
            try { addr = result.getDevice().getAddress(); } catch (Throwable t) { addr = null; }
            if (addr == null || addr.isEmpty()) return;
            if (!ownAddress.isEmpty() && ownAddress.equalsIgnoreCase(addr)) return;
            // 部分机型能扫到自己发出的广播：内容与当前广播完全一致时忽略
            if (advertising && lastPayload != null && Arrays.equals(raw, lastPayload)) return;
            long now = System.currentTimeMillis();
            synchronized (peerMap) {
                Peer p = peerMap.get(addr);
                if (p == null) {
                    p = new Peer();
                    p.address = addr;
                    p.hue = hueForAddress(addr);
                    peerMap.put(addr, p);
                }
                p.name = m.name;
                p.hasLoc = m.hasLoc;
                p.lat = m.lat;
                p.lon = m.lon;
                p.state = m.state;
                p.radiusM = m.radiusM;
                p.hasBearing = m.hasBearing;
                p.bearingDeg = m.bearingDeg;
                p.rssi = result.getRssi();
                p.lastSeenMs = now;
            }
        } catch (Throwable ignored) { }
    }

    /**
     * 当前在范围内、未过期的周围设备快照（按距离从近到远排序）。
     * 范围过滤：对方声明的广播半径内（地理距离或 RSSI 估算任一满足即显示，给定位误差留余量）。
     */
    public List<Peer> peers(double myLat, double myLon, boolean myHasLoc) {
        List<Peer> out = new ArrayList<>();
        long now = System.currentTimeMillis();
        synchronized (peerMap) {
            Iterator<Map.Entry<String, Peer>> it = peerMap.entrySet().iterator();
            while (it.hasNext()) {
                Peer p = it.next().getValue();
                if (now - p.lastSeenMs > PEER_TTL_MS) {
                    it.remove();
                    continue;
                }
                double geoD = (myHasLoc && p.hasLoc) ? haversineM(myLat, myLon, p.lat, p.lon) : -1;
                double rssiD = estimateDistanceM(p.rssi);
                int radius = p.radiusM;
                boolean geoIn = geoD >= 0 && (radius <= 0 || geoD <= radius * 1.25);
                boolean rssiIn = radius <= 0 || rssiD <= radius * 1.5;
                if (!geoIn && !rssiIn) continue;
                Peer c = p.copy();
                if (geoD >= 0) {
                    c.distanceM = geoD;
                    c.distanceIsGeo = true;
                    c.bearingFromMe = bearingDeg(myLat, myLon, p.lat, p.lon);
                } else {
                    c.distanceM = rssiD;
                    c.distanceIsGeo = false;
                    c.bearingFromMe = -1;
                }
                out.add(c);
            }
        }
        Collections.sort(out, new Comparator<Peer>() {
            @Override public int compare(Peer a, Peer b) {
                return Double.compare(a.distanceM, b.distanceM);
            }
        });
        return out;
    }
}
