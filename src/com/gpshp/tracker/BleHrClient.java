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

import javax.crypto.Cipher;
import javax.crypto.spec.SecretKeySpec;

/**
 * v1.7.0 通用 BLE 心率设备接入（标准 GATT 心率服务 0x180D / 测量特征 0x2A37）。
 * 适用于支持「心率广播」的手环 / 运动手表 / 心率带（Garmin、Polar、Coros、Suunto、华为 / 小米 / 红米等）。
 * 不依赖任何厂商 SDK / 云服务。扫描用于前台绑定；记录时按已绑定地址直接连接，断线自动重连。
 * v1.7.3 扫描结果附带广播包是否声明 0x180D，用于在列表里优先展示真正广播的心率设备（不按此过滤，兼容不声明服务的小米手环）。
 * v1.8.0 可选小米 / 华米老款私有协议：用户本地导入 32 位 auth key 后，对小米手环 3–6 / 部分华米设备
 *        执行 Huami 经典 AES-128-ECB 挑战应答认证（服务 fee1、特征 00000009-...），认证成功后订阅 0x2A37
 *        并写 0x2A39 = 15 01 01 启动连续心率。密钥只保存在本机，不联网、不上传、不写入日志。
 *        手环 7（Zepp OS）及 7 Pro / 8 / 9 / 9 Pro / 10、红米 / 小米手表的新协议不在本类范围，优先用官方「心率广播」。
 * v1.8.1 小米手环 9 Pro 自 2025-10 固件起新增「蓝牙心率广播」，走标准 0x180D 即可，无需密钥。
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
    public static final UUID HR_CONTROL = UUID.fromString("00002a39-0000-1000-8000-00805f9b34fb");
    public static final UUID CCCD = UUID.fromString("00002902-0000-1000-8000-00805f9b34fb");
    /** v1.8.0 小米 / 华米老款认证特征（服务 fee1 下 0009）。 */
    public static final UUID HUAMI_AUTH = UUID.fromString("00000009-0000-3512-2118-0009af100700");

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

    // v1.8.0 小米 / 华米老款 Huami 经典认证（本地密钥，纯离线）
    private byte[] huamiKey = null;
    private int huamiModeIndex = 0;
    /** 依次尝试：手环 4/5/6（crypt=0x80）→ 手环 3（crypt=0）→ 旧款华米（authFlags=0x08）。 */
    private static final int[][] HUAMI_AUTH_MODES = {
            {0x80, 0x00},
            {0x00, 0x00},
            {0x00, 0x08}
    };
    private BluetoothGattCharacteristic authCharacteristic;
    private BluetoothGattCharacteristic hrControlCharacteristic;
    private boolean authNotifyEnabled = false;
    private boolean huamiAuthenticated = false;
    private static final long AUTH_TIMEOUT_MS = 3500L;
    private static final long HR_KEEPALIVE_MS = 12000L;
    private final Runnable authTimeoutRunnable = new Runnable() {
        @Override public void run() {
            if (!huamiAuthenticated) nextHuamiMode("认证超时");
        }
    };
    private final Runnable hrKeepAliveRunnable = new Runnable() {
        @Override public void run() {
            if (!wantConnected || !connected || !huamiAuthenticated || gatt == null) return;
            if (hrControlCharacteristic != null) {
                writeChar(gatt, hrControlCharacteristic, new byte[]{0x16});
                main.postDelayed(this, HR_KEEPALIVE_MS);
            }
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

    /** v1.8.0 设置小米 / 华米老款设备密钥（32 位十六进制，可带 0x / 空格 / 冒号）；空或无效则清除并回退标准心率广播。 */
    public void setHuamiAuthKey(String keyHex) {
        this.huamiKey = parseAuthKeyBytes(keyHex);
    }

    public boolean hasHuamiAuthKey() { return huamiKey != null; }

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
        main.removeCallbacks(authTimeoutRunnable);
        main.removeCallbacks(hrKeepAliveRunnable);
        authNotifyEnabled = false;
        huamiAuthenticated = false;
        huamiModeIndex = 0;
        hrControlCharacteristic = null;
        authCharacteristic = null;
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
                        main.removeCallbacks(authTimeoutRunnable);
                        main.removeCallbacks(hrKeepAliveRunnable);
                        authNotifyEnabled = false;
                        huamiAuthenticated = false;
                        huamiModeIndex = 0;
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
                    BluetoothGattCharacteristic ch = svc == null ? null : svc.getCharacteristic(HR_MEASUREMENT);
                    if (ch == null) {
                        notifyState("该设备没有标准心率服务（支持心率广播的设备请开启广播；老款小米手环需设置密钥）", false);
                        return;
                    }
                    hrControlCharacteristic = svc.getCharacteristic(HR_CONTROL);
                    authCharacteristic = null;
                    authCharacteristic = findCharacteristic(g, HUAMI_AUTH);
                    main.removeCallbacks(authTimeoutRunnable);
                    main.removeCallbacks(hrKeepAliveRunnable);
                    if (huamiKey != null && authCharacteristic != null) {
                        huamiAuthenticated = false;
                        huamiModeIndex = 0;
                        authNotifyEnabled = false;
                        notifyState("发现小米/华米认证服务，正在认证…", false);
                        beginHuamiMode(g);
                    } else {
                        huamiAuthenticated = false;
                        subscribeHeartRate(g);
                    }
                }
            });
        }

        @Override public void onCharacteristicChanged(BluetoothGatt g, BluetoothGattCharacteristic ch) {
            try {
                if (ch == null) return;
                if (HUAMI_AUTH.equals(ch.getUuid())) {
                    handleHuamiAuthNotify(g, ch.getValue());
                    return;
                }
                if (!HR_MEASUREMENT.equals(ch.getUuid())) return;
                final int bpm = parseHeartRate(ch.getValue());
                if (bpm > 0) deliverHeartRate(bpm);
            } catch (Throwable ignored) { }
        }

        @Override public void onDescriptorWrite(BluetoothGatt g, BluetoothGattDescriptor d, int status) {
            if (d == null) return;
            UUID chUuid = null;
            try { chUuid = d.getCharacteristic() == null ? null : d.getCharacteristic().getUuid(); } catch (Throwable ignored) { }
            if (CCCD.equals(d.getUuid()) && HUAMI_AUTH.equals(chUuid)) {
                if (status == BluetoothGatt.GATT_SUCCESS) {
                    authNotifyEnabled = true;
                    sendHuamiAuthRequest(g);
                } else {
                    nextHuamiMode("订阅认证通知失败");
                }
                return;
            }
            if (CCCD.equals(d.getUuid()) && HR_MEASUREMENT.equals(chUuid)) {
                if (status == BluetoothGatt.GATT_SUCCESS) {
                    notifyState(huamiAuthenticated ? "已认证并订阅心率实时通知" : "已订阅心率实时通知", connected);
                    if (huamiAuthenticated) startHuamiHrControl(g);
                } else {
                    notifyState("订阅心率通知失败（" + status + "）", connected);
                }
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

    // ---------------- v1.8.0 小米 / 华米老款 Huami 认证与心率启动 ----------------

    private static BluetoothGattCharacteristic findCharacteristic(final BluetoothGatt g, final UUID uuid) {
        if (g == null || uuid == null) return null;
        try {
            java.util.List<BluetoothGattService> services = g.getServices();
            if (services == null) return null;
            for (BluetoothGattService svc : services) {
                if (svc == null) continue;
                BluetoothGattCharacteristic c = svc.getCharacteristic(uuid);
                if (c != null) return c;
            }
        } catch (Throwable ignored) { }
        return null;
    }

    private void beginHuamiMode(final BluetoothGatt g) {
        if (g == null || g != gatt || huamiKey == null || authCharacteristic == null) return;
        if (huamiModeIndex >= HUAMI_AUTH_MODES.length) {
            main.removeCallbacks(authTimeoutRunnable);
            notifyState("小米/华米认证失败：请检查 32 位密钥是否正确", false);
            if (wantConnected) { closeGatt(); scheduleReconnect(); }
            return;
        }
        huamiAuthenticated = false;
        try {
            if (!authNotifyEnabled) {
                g.setCharacteristicNotification(authCharacteristic, true);
                BluetoothGattDescriptor d = authCharacteristic.getDescriptor(CCCD);
                if (d == null) {
                    huamiModeIndex++;
                    beginHuamiMode(g);
                    return;
                }
                d.setValue(BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE);
                if (!g.writeDescriptor(d)) {
                    huamiModeIndex++;
                    beginHuamiMode(g);
                    return;
                }
                main.removeCallbacks(authTimeoutRunnable);
                main.postDelayed(authTimeoutRunnable, AUTH_TIMEOUT_MS);
                return;
            }
            sendHuamiAuthRequest(g);
        } catch (Throwable t) {
            huamiModeIndex++;
            beginHuamiMode(g);
        }
    }

    private void sendHuamiAuthRequest(final BluetoothGatt g) {
        if (g == null || g != gatt || authCharacteristic == null) return;
        if (huamiModeIndex >= HUAMI_AUTH_MODES.length) return;
        int crypt = HUAMI_AUTH_MODES[huamiModeIndex][0];
        int authFlags = HUAMI_AUTH_MODES[huamiModeIndex][1];
        boolean ok = writeChar(g, authCharacteristic, buildHuamiAuthRequest(crypt, authFlags));
        if (!ok) {
            nextHuamiMode("写入认证请求失败");
            return;
        }
        main.removeCallbacks(authTimeoutRunnable);
        main.postDelayed(authTimeoutRunnable, AUTH_TIMEOUT_MS);
    }

    private void nextHuamiMode(String reason) {
        main.removeCallbacks(authTimeoutRunnable);
        if (huamiAuthenticated || gatt == null || huamiKey == null) return;
        huamiModeIndex++;
        if (huamiModeIndex < HUAMI_AUTH_MODES.length) {
            sendHuamiAuthRequest(gatt);
        } else {
            notifyState("小米/华米认证失败：请检查 32 位密钥（" + (reason == null ? "认证失败" : reason) + "）", false);
            huamiModeIndex = 0;
            if (wantConnected) { closeGatt(); scheduleReconnect(); }
        }
    }

    private void handleHuamiAuthNotify(final BluetoothGatt g, byte[] v) {
        if (g == null || g != gatt || v == null || v.length < 3) return;
        if ((v[0] & 0xFF) != 0x10) return;
        int cmd = v[1] & 0x0F;
        int status = v[2] & 0xFF;
        if (cmd == 0x01) {
            if (status == 0x01) sendHuamiAuthRequest(g);
            else nextHuamiMode("设备拒绝密钥");
            return;
        }
        if (cmd == 0x02) {
            if (status != 0x01) { nextHuamiMode("设备未返回随机数"); return; }
            byte[] random = extractHuamiRandom(v);
            if (random == null) { nextHuamiMode("随机数格式异常"); return; }
            if (huamiModeIndex >= HUAMI_AUTH_MODES.length) return;
            int crypt = HUAMI_AUTH_MODES[huamiModeIndex][0];
            int authFlags = HUAMI_AUTH_MODES[huamiModeIndex][1];
            byte[] answer = buildHuamiAuthAnswer(huamiKey, random, crypt, authFlags);
            if (answer == null) { nextHuamiMode("AES 计算失败"); return; }
            boolean ok = writeChar(g, authCharacteristic, answer);
            if (!ok) { nextHuamiMode("写入加密应答失败"); return; }
            main.removeCallbacks(authTimeoutRunnable);
            main.postDelayed(authTimeoutRunnable, AUTH_TIMEOUT_MS);
            return;
        }
        if (cmd == 0x03) {
            if (status == 0x01) onHuamiAuthSuccess(g);
            else nextHuamiMode("密钥不匹配");
        }
    }

    private void onHuamiAuthSuccess(final BluetoothGatt g) {
        main.removeCallbacks(authTimeoutRunnable);
        huamiAuthenticated = true;
        huamiModeIndex = 0;
        retryCount = 0;
        notifyState("认证成功，正在启动心率…", false);
        subscribeHeartRate(g);
    }

    private void subscribeHeartRate(final BluetoothGatt g) {
        BluetoothGattService svc = g.getService(HR_SERVICE);
        BluetoothGattCharacteristic ch = svc == null ? null : svc.getCharacteristic(HR_MEASUREMENT);
        if (ch == null) {
            notifyState("心率特征缺失", false);
            return;
        }
        try {
            if (hrControlCharacteristic == null) hrControlCharacteristic = svc.getCharacteristic(HR_CONTROL);
            g.setCharacteristicNotification(ch, true);
            BluetoothGattDescriptor desc = ch.getDescriptor(CCCD);
            if (desc != null) {
                desc.setValue(BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE);
                g.writeDescriptor(desc);
            }
            connected = true;
            retryCount = 0;
            startRssiPolling();
            String shown = targetName.isEmpty() ? targetAddress : targetName;
            notifyState(huamiAuthenticated ? "已认证并连接 " + shown + "（等待心率）"
                    : "已连接 " + shown + "（等待心率）", true);
        } catch (Throwable t) {
            notifyState("订阅心率失败：" + t.getMessage(), false);
        }
    }

    private void startHuamiHrControl(final BluetoothGatt g) {
        if (g == null || g != gatt || hrControlCharacteristic == null) return;
        // 小米手环连续心率：0x15 0x01 0x01；之后每 12 秒写 0x16 保活
        writeChar(g, hrControlCharacteristic, new byte[]{0x15, 0x01, 0x01});
        main.removeCallbacks(hrKeepAliveRunnable);
        main.postDelayed(hrKeepAliveRunnable, HR_KEEPALIVE_MS);
    }

    private boolean writeChar(final BluetoothGatt g, final BluetoothGattCharacteristic ch, final byte[] data) {
        if (g == null || ch == null || data == null) return false;
        try {
            int props = ch.getProperties();
            ch.setWriteType((props & BluetoothGattCharacteristic.PROPERTY_WRITE_NO_RESPONSE) != 0
                    ? BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE
                    : BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT);
            ch.setValue(data);
            return g.writeCharacteristic(ch);
        } catch (Throwable t) {
            return false;
        }
    }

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

    private static String compactName(String name) {
        if (name == null) return "";
        return name.trim().toLowerCase(java.util.Locale.ROOT)
                .replace(" ", "").replace("-", "").replace("_", "");
    }

    /**
     * v1.7.3 粗略识别小米 / 红米设备的蓝牙广播名（Mi Band / Xiaomi Smart Band / Redmi Watch 等）。
     * 仅用于扫描列表提示，不影响扫描范围、绑定或连接。
     */
    public static boolean isXiaomiName(String name) {
        if (name == null) return false;
        String t = name.trim();
        if (t.isEmpty() || UNNAMED_DEVICE.equals(t)) return false;
        String n = compactName(name);
        return n.contains("miband") || n.contains("mismartband") || n.contains("miwatch")
                || n.contains("xiaomi") || n.contains("redmi");
    }

    /**
     * v1.8.1 识别小米手环 9 Pro（含 "Smart Band 9 Pro" / "Mi Band 9 Pro" / "小米手环 9 Pro"）。
     * 9 Pro 自 2025-10 固件起支持标准蓝牙心率广播，不需要老款 Huami 密钥。
     */
    public static boolean isXiaomiBand9ProName(String name) {
        String n = compactName(name);
        if (n.isEmpty() || UNNAMED_DEVICE.equals(name == null ? "" : name.trim())) return false;
        return n.contains("band9pro") || n.contains("手环9pro");
    }

    /**
     * v1.8.1 仅小米手环 3–6 / Mi Smart Band 3–6 才提示填写 Huami 经典 auth key；
     * 手环 7 / 8 / 9 / 9 Pro / 10、红米手表等较新型号应使用「蓝牙心率广播」，不提示密钥。
     */
    public static boolean isHuamiLegacyKeyName(String name) {
        String n = compactName(name);
        if (n.isEmpty()) return false;
        if (!n.contains("miband") && !n.contains("mismartband")) return false;
        for (int gen = 3; gen <= 6; gen++) {
            if (n.contains("miband" + gen) || n.contains("mismartband" + gen)) return true;
        }
        return false;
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

    // ---------------- v1.8.0 密钥解析与 Huami 认证帧（纯函数，可单测） ----------------

    /** 规范化 32 位十六进制密钥：允许 0x 前缀、空格、冒号、连字符；无效返回 null。 */
    public static String normalizeAuthKey(String raw) {
        if (raw == null) return null;
        String t = raw.trim().toLowerCase(java.util.Locale.ROOT);
        if (t.startsWith("0x")) t = t.substring(2);
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < t.length(); i++) {
            char c = t.charAt(i);
            if (c == ' ' || c == ':' || c == '-' || c == '_' || c == '\t' || c == '\n' || c == '\r') continue;
            if ((c >= '0' && c <= '9') || (c >= 'a' && c <= 'f')) sb.append(c);
            else return null;
        }
        return sb.length() == 32 ? sb.toString() : null;
    }

    /** 把 32 位十六进制密钥转成 16 字节；无效返回 null。 */
    public static byte[] parseAuthKeyBytes(String raw) {
        String norm = normalizeAuthKey(raw);
        if (norm == null) return null;
        byte[] out = new byte[16];
        for (int i = 0; i < 16; i++) {
            out[i] = (byte) Integer.parseInt(norm.substring(i * 2, i * 2 + 2), 16);
        }
        return out;
    }

    /** AES-128-ECB / NoPadding（与手环认证一致）；失败返回 null。 */
    public static byte[] aesEcbEncrypt(byte[] key, byte[] data) {
        if (key == null || key.length != 16 || data == null || data.length != 16) return null;
        try {
            Cipher c = Cipher.getInstance("AES/ECB/NoPadding");
            c.init(Cipher.ENCRYPT_MODE, new SecretKeySpec(key, "AES"));
            return c.doFinal(data);
        } catch (Throwable t) {
            return null;
        }
    }

    /** 构造「请求随机数」帧：cryptFlags=0x80 时带 0x82 + 参数，否则 2 字节。 */
    public static byte[] buildHuamiAuthRequest(int cryptFlags, int authFlags) {
        int c = cryptFlags & 0xFF;
        int a = authFlags & 0xFF;
        if (c != 0) return new byte[]{(byte) (0x02 | c), (byte) a, 0x02, 0x01, 0x00};
        return new byte[]{0x02, (byte) a};
    }

    /** 构造加密应答帧：[0x03|cryptFlags, authFlags] + AES_ECB(key, random)。 */
    public static byte[] buildHuamiAuthAnswer(byte[] key, byte[] random, int cryptFlags, int authFlags) {
        byte[] enc = aesEcbEncrypt(key, random);
        if (enc == null) return null;
        byte[] out = new byte[18];
        out[0] = (byte) (0x03 | (cryptFlags & 0xFF));
        out[1] = (byte) (authFlags & 0xFF);
        System.arraycopy(enc, 0, out, 2, 16);
        return out;
    }

    public static boolean isHuamiRandomResponse(byte[] v) {
        return v != null && v.length >= 19 && (v[0] & 0xFF) == 0x10
                && (v[1] & 0x0F) == 0x02 && (v[2] & 0xFF) == 0x01;
    }

    public static byte[] extractHuamiRandom(byte[] v) {
        if (!isHuamiRandomResponse(v)) return null;
        byte[] r = new byte[16];
        System.arraycopy(v, 3, r, 0, 16);
        return r;
    }

    public static boolean isHuamiAuthSuccess(byte[] v) {
        return v != null && v.length >= 3 && (v[0] & 0xFF) == 0x10
                && (v[1] & 0x0F) == 0x03 && (v[2] & 0xFF) == 0x01;
    }

    public static boolean isHuamiAuthFailed(byte[] v) {
        return v != null && v.length >= 3 && (v[0] & 0xFF) == 0x10
                && (v[1] & 0x0F) == 0x03 && (v[2] & 0xFF) != 0x01;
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
