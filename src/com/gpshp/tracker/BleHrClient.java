package com.gpshp.tracker;

import android.Manifest;
import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothDevice;
import android.bluetooth.BluetoothGatt;
import android.bluetooth.BluetoothGattCallback;
import android.bluetooth.BluetoothGattCharacteristic;
import android.bluetooth.BluetoothGattDescriptor;
import android.bluetooth.BluetoothGattService;
import android.bluetooth.BluetoothManager;
import android.bluetooth.BluetoothProfile;
import android.bluetooth.le.BluetoothLeScanner;
import android.bluetooth.le.ScanCallback;
import android.bluetooth.le.ScanResult;
import android.content.Context;
import android.content.pm.PackageManager;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;

import java.util.HashSet;
import java.util.Set;
import java.util.UUID;

/**
 * v1.7.0 通用 BLE 心率设备接入（标准 GATT 心率服务 0x180D / 测量特征 0x2A37）。
 * 适用于支持「心率广播」的手环 / 运动手表 / 心率带（Garmin、Polar、Coros、Suunto、华为 / 小米 / 红米等）。
 * 不依赖任何厂商 SDK / 云服务。扫描用于前台绑定；记录时按已绑定地址直接连接，断线自动重连。
 * v1.7.3 扫描结果附带广播包是否声明 0x180D，用于在列表里优先展示真正广播的心率设备（不按此过滤，兼容不声明服务的小米手环）。
 */
public class BleHrClient {
    public interface Listener {
        /** v1.7.3 advertisesHr：广播包中是否包含标准心率服务 0x180D（仅提示，不作为过滤条件）。 */
        void onScanResult(String address, String name, int rssi, boolean advertisesHr);
        /** state 为可读状态文本；connected 表示已拿到心率服务连接。 */
        void onState(String state, boolean connected);
        void onHeartRate(int bpm);
        /** v1.7.2 已连接后的蓝牙信号强度（RSSI，dBm），用于地图上的距离示意（非方位）。 */
        void onRssi(int rssi);
    }

    /** 扫描不到广播名时使用的占位名（不代表已绑定）。 */
    public static final String UNNAMED_DEVICE = "未命名设备";

    public static final UUID HR_SERVICE = UUID.fromString("0000180d-0000-1000-8000-00805f9b34fb");
    public static final UUID HR_MEASUREMENT = UUID.fromString("00002a37-0000-1000-8000-00805f9b34fb");
    public static final UUID CCCD = UUID.fromString("00002902-0000-1000-8000-00805f9b34fb");

    private final Context ctx;
    private final Handler main = new Handler(Looper.getMainLooper());
    private Listener listener;

    private BluetoothAdapter adapter;
    private BluetoothLeScanner scanner;
    private boolean scanning = false;
    private final Set<String> seen = new HashSet<>();

    private BluetoothGatt gatt;
    private String targetAddress = "";
    private String targetName = "";
    private boolean wantConnected = false;
    private boolean connected = false;
    private boolean manualClose = false;
    private int retryCount = 0;
    // v1.7.2 连接后轮询 RSSI 做距离估算（仅作大致距离，无方向信息）
    private int lastRssi = 0;
    private static final long RSSI_POLL_MS = 2500L;
    private final Runnable rssiPollRunnable = new Runnable() {
        @Override public void run() {
            if (!wantConnected || !connected || gatt == null) return;
            try { gatt.readRemoteRssi(); } catch (Throwable ignored) { }
            main.postDelayed(this, RSSI_POLL_MS);
        }
    };

    public BleHrClient(Context ctx) {
        this.ctx = ctx.getApplicationContext();
        try {
            BluetoothManager bm = (BluetoothManager) this.ctx.getSystemService(Context.BLUETOOTH_SERVICE);
            adapter = bm == null ? null : bm.getAdapter();
        } catch (Throwable ignored) { adapter = null; }
    }

    public void setListener(Listener l) { this.listener = l; }

    public boolean isBluetoothEnabled() {
        try { return adapter != null && adapter.isEnabled(); } catch (Throwable t) { return false; }
    }

    public boolean isScanning() { return scanning; }

    /** 校验绑定的蓝牙地址是否为标准 MAC（XX:XX:XX:XX:XX:XX），空值/损坏值一律视为未绑定。 */
    public static boolean isValidAddress(String address) {
        if (address == null) return false;
        String a = address.trim();
        if (a.length() != 17) return false;
        for (int i = 0; i < 17; i++) {
            char c = a.charAt(i);
            if (i % 3 == 2) {
                if (c != ':') return false;
            } else if (!((c >= '0' && c <= '9') || (c >= 'a' && c <= 'f') || (c >= 'A' && c <= 'F'))) {
                return false;
            }
        }
        return !"00:00:00:00:00:00".equals(a);
    }

    public boolean isConnected() { return connected; }

    public static String[] requiredPermissions() {
        if (Build.VERSION.SDK_INT >= 31) {
            return new String[]{Manifest.permission.BLUETOOTH_SCAN, Manifest.permission.BLUETOOTH_CONNECT};
        }
        return new String[]{Manifest.permission.ACCESS_FINE_LOCATION};
    }

    public static boolean hasPermissions(Context c) {
        for (String p : requiredPermissions()) {
            if (c.checkSelfPermission(p) != PackageManager.PERMISSION_GRANTED) return false;
        }
        return true;
    }

    private void notifyState(final String state, final boolean conn) {
        if (listener == null) return;
        main.post(new Runnable() {
            @Override public void run() { if (listener != null) listener.onState(state, conn); }
        });
    }

    // ---------------- 扫描（仅在前台绑定界面使用） ----------------

    public boolean startScan() {
        stopScan();
        if (adapter == null) { notifyState("本机不支持蓝牙", false); return false; }
        try { if (!adapter.isEnabled()) { notifyState("蓝牙未开启，请先打开系统蓝牙", false); return false; } }
        catch (SecurityException e) { notifyState("缺少蓝牙权限", false); return false; }
        if (!hasPermissions(ctx)) { notifyState("缺少蓝牙权限", false); return false; }
        try {
            scanner = adapter.getBluetoothLeScanner();
            if (scanner == null) { notifyState("蓝牙未就绪，请稍后重试", false); return false; }
            seen.clear();
            scanner.startScan(scanCallback);
            scanning = true;
            return true;
        } catch (Throwable t) {
            notifyState("扫描启动失败：" + t.getMessage(), false);
            return false;
        }
    }

    public void stopScan() {
        if (!scanning) return;
        scanning = false;
        try { if (scanner != null) scanner.stopScan(scanCallback); } catch (Throwable ignored) { }
    }

    private final ScanCallback scanCallback = new ScanCallback() {
        @Override public void onScanResult(int callbackType, final ScanResult result) {
            try {
                if (result == null || result.getDevice() == null) return;
                final BluetoothDevice dev = result.getDevice();
                final String addr = dev.getAddress();
                if (addr == null || seen.contains(addr)) return;
                seen.add(addr);
                String name = null;
                try { name = result.getScanRecord() != null ? result.getScanRecord().getDeviceName() : null; }
                catch (Throwable ignored) { }
                if (name == null || name.trim().isEmpty()) {
                    try { name = dev.getName(); } catch (Throwable ignored) { }
                }
                if (name == null || name.trim().isEmpty()) name = UNNAMED_DEVICE;
                final String finalName = name.trim();
                final int rssi = result.getRssi();
                boolean hr = false;
                try {
                    android.bluetooth.le.ScanRecord rec = result.getScanRecord();
                    java.util.List<android.os.ParcelUuid> uuids = rec == null ? null : rec.getServiceUuids();
                    if (uuids != null) {
                        for (android.os.ParcelUuid pu : uuids) {
                            if (pu != null && HR_SERVICE.equals(pu.getUuid())) { hr = true; break; }
                        }
                    }
                } catch (Throwable ignored) { }
                final boolean advHr = hr;
                main.post(new Runnable() {
                    @Override public void run() {
                        if (listener != null) listener.onScanResult(addr, finalName, rssi, advHr);
                    }
                });
            } catch (Throwable ignored) { }
        }

        @Override public void onScanFailed(final int errorCode) {
            scanning = false;
            notifyState("扫描失败（错误码 " + errorCode + "）", false);
        }
    };

    // ---------------- 连接与心率通知 ----------------

    /** 绑定地址并连接；断开后自动重连（每 5 秒），直到 disconnect()。 */
    public void connect(String address, String name) {
        stopScan();
        closeGatt();
        if (address == null || address.trim().isEmpty()) return;
        targetAddress = address.trim();
        targetName = name == null ? "" : name.trim();
        wantConnected = true;
        manualClose = false;
        retryCount = 0;
        connectInternal();
    }

    private void connectInternal() {
        if (!wantConnected) return;
        if (adapter == null) { notifyState("本机不支持蓝牙", false); return; }
        try {
            if (!adapter.isEnabled()) {
                notifyState("蓝牙未开启，等待重新打开…", false);
                scheduleReconnect();
                return;
            }
        } catch (SecurityException e) { notifyState("缺少蓝牙权限", false); return; }
        if (!hasPermissions(ctx)) { notifyState("缺少蓝牙权限", false); return; }
        try {
            closeGattInternal();
            BluetoothDevice dev = adapter.getRemoteDevice(targetAddress);
            notifyState("正在连接 " + (targetName.isEmpty() ? targetAddress : targetName) + "…", false);
            gatt = dev.connectGatt(ctx, false, gattCallback, BluetoothDevice.TRANSPORT_LE);
            if (gatt == null) scheduleReconnect();
        } catch (Throwable t) {
            notifyState("连接失败：" + t.getMessage(), false);
            scheduleReconnect();
        }
    }

    public void disconnect() {
        wantConnected = false;
        manualClose = true;
        connected = false;
        main.removeCallbacks(reconnectRunnable);
        closeGatt();
        if (listener != null) notifyState("已断开", false);
    }

    private void closeGatt() {
        stopRssiPolling();
        lastRssi = 0;
        try { closeGattInternal(); } catch (Throwable ignored) { }
        if (gatt != null) {
            try { gatt.close(); } catch (Throwable ignored) { }
            gatt = null;
        }
    }

    private void startRssiPolling() {
        main.removeCallbacks(rssiPollRunnable);
        main.post(rssiPollRunnable);
    }

    private void stopRssiPolling() {
        main.removeCallbacks(rssiPollRunnable);
    }

    private void closeGattInternal() {
        if (gatt != null) {
            try { gatt.disconnect(); } catch (Throwable ignored) { }
        }
    }

    private final Runnable reconnectRunnable = new Runnable() {
        @Override public void run() {
            if (wantConnected && !connected) connectInternal();
        }
    };

    private void scheduleReconnect() {
        main.removeCallbacks(reconnectRunnable);
        if (wantConnected) main.postDelayed(reconnectRunnable, 5000);
    }

    private final BluetoothGattCallback gattCallback = new BluetoothGattCallback() {
        @Override public void onConnectionStateChange(final BluetoothGatt g, final int status, final int newState) {
            main.post(new Runnable() {
                @Override public void run() {
                    if (g != gatt) return;
                    if (newState == BluetoothProfile.STATE_CONNECTED) {
                        retryCount = 0;
                        notifyState("已连接，正在读取心率服务…", false);
                        try { g.discoverServices(); } catch (Throwable t) { notifyState("服务发现失败", false); }
                    } else if (newState == BluetoothProfile.STATE_DISCONNECTED) {
                        boolean wasConnected = connected;
                        connected = false;
                        stopRssiPolling();
                        lastRssi = 0;
                        if (manualClose || !wantConnected) {
                            notifyState("已断开", false);
                        } else {
                            notifyState(wasConnected ? "心率设备断开，重连中…" : "连接失败，重试中…", false);
                            closeGatt();
                            scheduleReconnect();
                        }
                    }
                }
            });
        }

        @Override public void onServicesDiscovered(final BluetoothGatt g, final int status) {
            main.post(new Runnable() {
                @Override public void run() {
                    if (g != gatt) return;
                    if (status != BluetoothGatt.GATT_SUCCESS) {
                        notifyState("读取服务失败（" + status + "）", false);
                        return;
                    }
                    BluetoothGattService svc = g.getService(HR_SERVICE);
                    if (svc == null) {
                        notifyState("该设备没有标准心率服务（请在手环/手表上开启「心率广播」）", false);
                        return;
                    }
                    BluetoothGattCharacteristic ch = svc.getCharacteristic(HR_MEASUREMENT);
                    if (ch == null) {
                        notifyState("心率特征缺失", false);
                        return;
                    }
                    try {
                        g.setCharacteristicNotification(ch, true);
                        BluetoothGattDescriptor desc = ch.getDescriptor(CCCD);
                        if (desc != null) {
                            desc.setValue(BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE);
                            g.writeDescriptor(desc);
                        }
                        connected = true;
                        retryCount = 0;
                        startRssiPolling();
                        notifyState("已连接 " + (targetName.isEmpty() ? targetAddress : targetName) + "（等待心率）", true);
                    } catch (Throwable t) {
                        notifyState("订阅心率失败：" + t.getMessage(), false);
                    }
                }
            });
        }

        @Override public void onCharacteristicChanged(BluetoothGatt g, BluetoothGattCharacteristic ch) {
            try {
                if (ch == null || !HR_MEASUREMENT.equals(ch.getUuid())) return;
                final int bpm = parseHeartRate(ch.getValue());
                if (bpm > 0) deliverHeartRate(bpm);
            } catch (Throwable ignored) { }
        }

        @Override public void onDescriptorWrite(BluetoothGatt g, BluetoothGattDescriptor d, int status) {
            if (d != null && CCCD.equals(d.getUuid())) {
                notifyState(status == BluetoothGatt.GATT_SUCCESS
                        ? "已订阅心率实时通知" : "订阅心率通知失败（" + status + "）", status == BluetoothGatt.GATT_SUCCESS && connected);
            }
        }

        @Override public void onReadRemoteRssi(final BluetoothGatt g, final int rssi, final int status) {
            main.post(new Runnable() {
                @Override public void run() {
                    if (g != gatt) return;
                    if (status == BluetoothGatt.GATT_SUCCESS && isValidRssi(rssi)) {
                        lastRssi = lastRssi == 0 ? rssi : (int) Math.round(lastRssi * 0.6 + rssi * 0.4);
                        if (listener != null && connected) listener.onRssi(lastRssi);
                    }
                }
            });
        }
    };

    private void deliverHeartRate(final int bpm) {
        if (listener == null) return;
        main.post(new Runnable() {
            @Override public void run() { if (listener != null) listener.onHeartRate(bpm); }
        });
    }

    // ---------------- v1.7.2 RSSI → 距离估算（仅距离示意，BLE 无方向） ----------------

    /** 1 米处参考信号强度（dBm）。 */
    public static final int RSSI_AT_1M = -59;
    /** 路径损耗指数：自由空间约 2.0，室内 / 人体遮挡会更大，这里只按 2.0 做粗略估算。 */
    public static final double RSSI_PATH_LOSS_N = 2.0;

    public static boolean isValidRssi(int rssi) {
        return rssi < 0 && rssi >= -127;
    }

    /**
     * v1.7.3 粗略识别小米 / 红米设备的蓝牙广播名（Mi Band / Xiaomi Smart Band / Redmi Watch 等）。
     * 仅用于扫描列表提示，不影响扫描范围、绑定或连接。
     */
    public static boolean isXiaomiName(String name) {
        if (name == null) return false;
        String t = name.trim();
        if (t.isEmpty() || UNNAMED_DEVICE.equals(t)) return false;
        String n = t.toLowerCase(java.util.Locale.ROOT).replace(" ", "").replace("-", "").replace("_", "");
        return n.contains("miband") || n.contains("mismartband") || n.contains("miwatch")
                || n.contains("xiaomi") || n.contains("redmi");
    }

    /**
     * 按对数距离路径损耗模型估算距离（米）。RSSI 波动 ±6 dB 即距离约差一倍，
     * 结果只适合在界面上显示「约 X 米」的大致范围，不能当作精确测距或方位。
     * 无效值返回 -1；结果钳制在 0.2–50 m。
     */
    public static double estimateDistanceMeters(int rssi) {
        if (!isValidRssi(rssi)) return -1;
        double d = Math.pow(10.0, (RSSI_AT_1M - rssi) / (10.0 * RSSI_PATH_LOSS_N));
        if (d < 0.2) d = 0.2;
        if (d > 50.0) d = 50.0;
        return d;
    }

    /** 距离区间文案（比单点估算更贴近 BLE 的不确定性）；无效 RSSI 返回「距离估算中」。 */
    public static String distanceRangeLabel(int rssi) {
        if (!isValidRssi(rssi)) return "距离估算中";
        if (rssi >= -53) return "贴身（<0.5 米）";
        if (rssi >= -62) return "约 0.5–1.5 米";
        if (rssi >= -68) return "约 1.5–3 米";
        if (rssi >= -74) return "约 3–6 米";
        if (rssi >= -80) return "约 6–12 米";
        if (rssi >= -86) return "约 12–25 米";
        return "25 米以上（信号弱）";
    }

    /** 解析 0x2A37 心率测量值：flags bit0=1 为 uint16，否则 uint8。 */
    public static int parseHeartRate(byte[] v) {
        if (v == null || v.length < 2) return -1;
        int flags = v[0] & 0xFF;
        if ((flags & 0x01) != 0) {
            if (v.length < 3) return -1;
            return (v[1] & 0xFF) | ((v[2] & 0xFF) << 8);
        }
        return v[1] & 0xFF;
    }
}
