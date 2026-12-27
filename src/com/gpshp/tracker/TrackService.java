package com.gpshp.tracker;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.location.GnssStatus;
import android.location.Location;
import android.location.LocationListener;
import android.location.LocationManager;
import android.os.BatteryManager;
import android.os.Build;
import android.os.Bundle;
import android.os.IBinder;
import android.os.PowerManager;

import java.io.File;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * 前台定位服务：免费调用 GPS / 北斗 / 网络定位，实时记录红线轨迹并写入 GPSHP/data/*.data。
 * 通过 GnssStatus 统计 GPS 与北斗卫星数量，真实反映多星座联合定位。
 */
public class TrackService extends Service {
    public static final String ACTION_START = "com.gpshp.tracker.START";
    public static final String ACTION_STOP = "com.gpshp.tracker.STOP";
    public static final String ACTION_SAVE = "com.gpshp.tracker.SAVE";
    public static final String ACTION_LOCATION = "com.gpshp.tracker.LOCATION";
    public static final String ACTION_SAVED = "com.gpshp.tracker.SAVED";
    public static final String ACTION_STATUS = "com.gpshp.tracker.STATUS";
    public static final String ACTION_SENSOR = "com.gpshp.tracker.SENSOR";
    public static final String ACTION_SENSOR_INFO = "com.gpshp.tracker.SENSOR_INFO";
    public static final String ACTION_SENSOR_RESTART = "com.gpshp.tracker.SENSOR_RESTART";
    public static final String ACTION_COMPASS = "com.gpshp.tracker.COMPASS";
    public static final String ACTION_PAUSE = "com.gpshp.tracker.PAUSE";
    public static final String ACTION_RESUME = "com.gpshp.tracker.RESUME";
    public static final String ACTION_SEGMENT = "com.gpshp.tracker.SEGMENT";
    public static final String ACTION_LAP = "com.gpshp.tracker.LAP";
    public static final String ACTION_LAP_DONE = "com.gpshp.tracker.LAP_DONE";
    public static final String ACTION_HR_RECONNECT = "com.gpshp.tracker.HR_RECONNECT";
    /** v1.7.1 跳绳等传感器驱动的运动指标刷新（无 GNSS 点时也更新界面）。 */
    public static final String ACTION_WORKOUT_TICK = "com.gpshp.tracker.WORKOUT_TICK";
    /** v1.7.2 绑定心率设备连接状态 + RSSI 距离示意（地图黄色箭头）。 */
    public static final String ACTION_HR_INFO = "com.gpshp.tracker.HR_INFO";
    public static final String EXTRA_POINTS = "points";
    public static final String EXTRA_FILE = "file";
    public static final String EXTRA_PATH = "path";
    public static final String EXTRA_CONTENT = "content";
    public static final String EXTRA_ERROR = "error";
    public static final String EXTRA_SILENT = "silent";
    /** v1.9.13 扩展插件 markWaypoint：Intent action + tag/note extra。 */
    public static final String ACTION_MARK = "com.gpshp.tracker.MARK";
    public static final String ACTION_FIELD = "com.gpshp.tracker.FIELD";
    public static final String EXTRA_TAG = "tag";
    public static final String EXTRA_NOTE = "note";
    public static final String EXTRA_KEY = "key";
    public static final String EXTRA_VALUE = "value";
    private static final String PREF = "gpshp_state";
    private static final String CHANNEL_ID = "gpshp_location_channel";

    private LocationManager lm;
    private PowerManager.WakeLock wakeLock;
    private final SensorHub sensors = new SensorHub();
    private final SensorHub.SampleListener sensorListener = new SensorHub.SampleListener() {
        @Override public void onSensorSummary(String line) {
            try {
                if (running && !paused && Workout.isJump(data.workoutType)) {
                    jumpTick(System.currentTimeMillis());
                    broadcastJumpTick();
                }
                if (data.points.isEmpty() && !(running && Workout.isJump(data.workoutType))) return;
                data.sensorRecords.add(line);
                if (data.sensorRecords.size() > 20000) {
                    data.sensorRecords.subList(0, 5000).clear();
                }
                broadcastSensorInfo();
            } catch (Throwable t) { RawLogger.error(TrackService.this, "SENSOR_SUMMARY", t); }
        }
        @Override public void onCompassBearing(float azimuthDeg) {
            try {
                Intent b = new Intent(ACTION_COMPASS);
                b.putExtra("bearing", azimuthDeg);
                b.setPackage(getPackageName());
                sendBroadcast(b);
            } catch (Throwable ignored) { }
        }
    };
    private final GpshpData data = new GpshpData();
    private final List<TrackPoint> loadedPoints = new ArrayList<>();

    private int gpsSats = 0, beidouSats = 0, glonassSats = 0, galileoSats = 0;
    private String navSystems = "GPS|BEIDOU";
    private String currentFileName = "";
    private boolean running = false;
    private long lastSaveMs = 0;
    private long lastGnssLogMs = 0;
    private long lastGnssFixMs = 0;
    private int unsavedPoints = 0;
    private android.location.OnNmeaMessageListener nmeaListener;
    private boolean paused = false;
    private boolean screenReceiverRegistered = false;
    private int savedRateHz = -1;
    private int pausedSteps = 0;
    private String pausedStepSrc = "NONE";
    private int pausedJumps = 0;
    private long lastRecoveryMs = 0;
    // v1.8.2 上次定位位置（只存本机偏好，用于冷启动默认地图中心），最多 15 秒写一次
    private long lastFixPrefMs = 0;
    private int lastRecoveryPoints = 0;
    // v1.6.4 零速保持（ZUPT）：传感器持续判定静止时冻结轨迹，拒绝室内多路径造成的缓慢漂移
    private long stillSinceMs = 0;
    private int lastStepsSeen = -1;
    private boolean lastAltTrusted = true;

    // ===== v1.7.0 运动模式运行时状态 =====
    private long totalDistM = 0;
    private long movingMs = 0;
    private long lastActiveMs = 0;
    private boolean autoPaused = false;
    private double kcalTotal = 0;
    private long hrSum = 0;
    private int hrCount = 0, maxHrSeen = 0;
    private long cadSum = 0;
    private int cadCount = 0;
    private int currentHr = 0;
    private long lastHrMs = 0;
    private int currentCadence = 0;
    private int cadStepsBase = -1;
    private long cadTimeBase = 0;
    private int lapCounter = 0;
    private long lapStartMovingMs = 0;
    private double lapStartDistM = 0;
    private int lapPointStartIdx = 0;
    private double nextAutoLapM = 0;
    private boolean goalReached = false;
    // ===== v1.7.1 跳绳运行时状态 =====
    private int jumpsTotal = 0;
    private int lastJumpsSeen = -1;
    private long lastJumpTickMs = 0;
    private long lastJumpActiveMs = 0;
    private long jumpWinStartMs = 0;
    private int jumpWinJumps = 0;
    private int lapStartJumps = 0;
    private int ageYears = 30;
    private WorkoutVoice voice;
    private BleHrClient hrClient;

    private final BroadcastReceiver screenReceiver = new BroadcastReceiver() {
        @Override public void onReceive(Context context, Intent intent) {
            try {
                boolean screenOn = Intent.ACTION_SCREEN_ON.equals(intent.getAction());
                RawLogger.write(TrackService.this, "LOW_POWER_HOOK", "screenOn=" + screenOn);
                applyScreenState(screenOn);
            } catch (Throwable t) { RawLogger.error(TrackService.this, "SCREEN_RECEIVER", t); }
        }
    };

    // v1.9.0 低电量提示：记录中电量 <=15% 且未充电时提醒一次，回到 20% 以上或开始充电后重置
    private boolean batteryRegistered = false;
    private boolean lowBatteryWarned = false;
    private final BroadcastReceiver batteryReceiver = new BroadcastReceiver() {
        @Override public void onReceive(Context context, Intent intent) {
            try {
                if (intent == null) return;
                int level = intent.getIntExtra(BatteryManager.EXTRA_LEVEL, -1);
                int scale = intent.getIntExtra(BatteryManager.EXTRA_SCALE, 100);
                if (level < 0 || scale <= 0) return;
                int pct = Math.round(level * 100f / scale);
                int status = intent.getIntExtra(BatteryManager.EXTRA_STATUS, -1);
                boolean charging = status == BatteryManager.BATTERY_STATUS_CHARGING
                        || status == BatteryManager.BATTERY_STATUS_FULL;
                if (pct <= 15 && !charging && !lowBatteryWarned) {
                    lowBatteryWarned = true;
                    RawLogger.write(TrackService.this, "BATTERY_LOW", "pct=" + pct + "|running=" + running);
                    setNotificationText("电量低 " + pct + "% · 仍在记录，建议尽快保存或充电");
                    broadcastStatus("电量低（" + pct + "%），建议尽快保存记录或连接电源");
                } else if (pct > 20 || charging) {
                    lowBatteryWarned = false;
                }
            } catch (Throwable t) {
                RawLogger.error(TrackService.this, "BATTERY_RECEIVER", t);
            }
        }
    };

    private void registerBatteryReceiver() {
        if (batteryRegistered) return;
        try {
            Intent sticky = registerReceiver(batteryReceiver, new IntentFilter(Intent.ACTION_BATTERY_CHANGED));
            batteryRegistered = true;
            if (sticky != null) batteryReceiver.onReceive(this, sticky);
        } catch (Throwable t) {
            RawLogger.error(this, "BATTERY_REGISTER_FAILED", t);
        }
    }

    private void unregisterBatteryReceiver() {
        if (!batteryRegistered) return;
        batteryRegistered = false;
        try { unregisterReceiver(batteryReceiver); } catch (Throwable ignored) { }
    }

    @Override public IBinder onBind(Intent intent) { return null; }

    @Override public void onCreate() {
        super.onCreate();
        RawLogger.init(this);
        sSensors = sensors;
    }

    @Override public int onStartCommand(Intent intent, int flags, int startId) {
        if (intent == null) return START_STICKY;
        String action = intent.getAction();
        if (ACTION_START.equals(action)) {
            startTracking(intent);
        } else if (ACTION_STOP.equals(action)) {
            stopTracking(true);
        } else if (ACTION_SAVE.equals(action)) {
            saveNow(intent.getBooleanExtra(EXTRA_SILENT, false));
        } else if (ACTION_SENSOR.equals(action)) {
            handleSensorAction(intent.getStringExtra("mode"));
        } else if (ACTION_PAUSE.equals(action)) {
            pauseTracking();
        } else if (ACTION_RESUME.equals(action)) {
            resumeTracking();
        } else if (ACTION_LAP.equals(action)) {
            if (running && !paused) addLap("manual", true);
        } else if (ACTION_HR_RECONNECT.equals(action)) {
            if (running && !paused) startHrClient();
        } else if (ACTION_MARK.equals(action)) {
            // v1.9.13 扩展插件 markWaypoint
            if (running) markWaypoint(intent.getStringExtra(EXTRA_TAG), intent.getStringExtra(EXTRA_NOTE));
        } else if (ACTION_FIELD.equals(action)) {
            // v1.9.13 扩展插件 setField
            if (running) setField(intent.getStringExtra(EXTRA_KEY), intent.getStringExtra(EXTRA_VALUE));
        } else if (ACTION_SENSOR_RESTART.equals(action)) {
            if (running) {
                sensors.setRateHz(getSharedPreferences(PREF, MODE_PRIVATE)
                        .getInt("sensor_rate_hz", SensorHub.RATE_1HZ));
                sensors.start(this, sensorListener);
                broadcastSensorInfo();
                RawLogger.write(this, "SENSOR_HUB", "RESTART_AFTER_PERMISSION");
            }
        }
        return START_STICKY;
    }

    private void startTracking(Intent intent) {
        SharedPreferences sp = getSharedPreferences(PREF, MODE_PRIVATE);
        data.accountName = sp.getString("account_name", "GPSHP 用户");
        data.accountId = sp.getString("account_id", "");
        data.sessionId = sp.getString("session_id", "");
        data.startTime = sp.getString("start_time", GpshpData.nowString());
        data.status = "ACTIVE";

        String loaded = intent.getStringExtra(EXTRA_POINTS);
        data.points.clear();
        data.sensorRecords.clear();
        data.laps.clear();
        data.waypoints.clear();
        data.fields.clear();
        // v1.9.13 加载声明式规则引擎（如果已开启）
        loadRules();
        RuleEngine.resetAll(ruleList);
        loadedPoints.clear();
        boolean loadedOld = false;
        if (loaded != null && loaded.length() > 0) {
            GpshpData old = GpshpData.parse(loaded);
            data.points.addAll(old.points);
            loadedPoints.addAll(old.points);
            if (!old.accountName.isEmpty()) data.accountName = old.accountName;
            if (!old.accountId.isEmpty()) data.accountId = old.accountId;
            if (!old.sessionId.isEmpty()) data.sessionId = old.sessionId;
            if (!old.startTime.isEmpty()) data.startTime = old.startTime;
            if (!old.navSystems.isEmpty()) data.navSystems = old.navSystems;
            // 继续历史记录：沿用该记录的运动类型 / 目标 / 体重 / 计圈与累计运动用时
            data.workoutType = old.workoutType;
            data.goalType = old.goalType;
            data.goalValue = old.goalValue;
            data.weightKg = old.weightKg;
            data.autoPause = old.autoPause;
            data.voiceAnnounce = old.voiceAnnounce;
            data.movingSeconds = old.movingSeconds;
            data.jumps = old.jumps;
            data.laps.addAll(old.laps);
            loadedOld = true;
            currentFileName = intent.getStringExtra(EXTRA_FILE);
        }
        if (data.sessionId.isEmpty()) {
            data.sessionId = "S" + System.currentTimeMillis();
            sp.edit().putString("session_id", data.sessionId).apply();
        }
        if (data.startTime.isEmpty()) data.startTime = GpshpData.nowString();
        if (!loadedOld) {
            // 新的一次记录：从「运动模式」设置读取类型 / 目标 / 体重 / 自动暂停 / 语音
            data.workoutType = Workout.normalizeType(sp.getString("workout_type", Workout.FREE));
            data.goalType = Workout.normalizeGoal(sp.getString("goal_type", Workout.GOAL_NONE));
            data.goalValue = sp.getFloat("goal_value", 0f);
            data.weightKg = Workout.weightOrDefault(sp.getFloat("weight_kg", 60f));
            data.autoPause = sp.getBoolean("auto_pause_on", false);
            data.voiceAnnounce = sp.getBoolean("voice_on", true);
            data.movingSeconds = 0;
            data.jumps = 0;
            data.laps.clear();
        }
        ageYears = sp.getInt("age_years", 30);

        if (running) {
            broadcastStatus("已在记录中");
            return;
        }
        startForegroundSafe();
        sensors.setRateHz(sp.getInt("sensor_rate_hz", SensorHub.RATE_1HZ));
        sensors.start(this, sensorListener);
        stillSinceMs = 0;
        lastStepsSeen = -1;
        lastJumpTickMs = 0;
        lastJumpActiveMs = 0;
        jumpWinStartMs = 0;
        jumpWinJumps = 0;
        lastAltTrusted = true;
        RawLogger.write(this, "EVENT", "START|account=" + data.accountName
                + "|loadedPoints=" + data.points.size() + "|file=" + currentFileName
                + "|workout=" + data.workoutType + "|goal=" + data.goalType + ":" + data.goalValue
                + "|weightKg=" + data.weightKg + "|autoPause=" + data.autoPause
                + "|voice=" + data.voiceAnnounce
                + "|finePerm=" + (checkSelfPermission(android.Manifest.permission.ACCESS_FINE_LOCATION)
                    == PackageManager.PERMISSION_GRANTED)
                + "|storage=" + TrackStore.locationDescription(this)
                + "|logFile=" + TrackStore.logLocationDescription(this) + RawLogger.fileName());
        lm = (LocationManager) getSystemService(Context.LOCATION_SERVICE);
        paused = false;
        lowBatteryWarned = false;
        registerScreenReceiver();
        registerBatteryReceiver();
        boolean screenOn = true;
        try {
            PowerManager pm0 = (PowerManager) getSystemService(Context.POWER_SERVICE);
            screenOn = pm0 == null || pm0.isInteractive();
        } catch (Throwable ignored) { }
        boolean lowNow = sp.getBoolean("low_power_on", true) && !screenOn;
        boolean anyProvider = beginListeners(DeviceCompat.gpsIntervalMs(!lowNow));

        running = true;
        initRuntime();
        if (data.voiceAnnounce) voice = new WorkoutVoice(this);
        startHrClient();
        broadcastStatus(anyProvider ? "GPS / 北斗定位已启动" : "请开启设备定位服务");
        // 立即读取一次最后已知位置，让红线和坐标轴尽早上图
        try {
            if (lm != null) {
                Location last = lm.getLastKnownLocation(LocationManager.GPS_PROVIDER);
                if (last == null) last = lm.getLastKnownLocation(LocationManager.NETWORK_PROVIDER);
                if (last != null) {
                    long age = System.currentTimeMillis() - last.getTime();
                    if (age <= 15000L) {
                        onLocation(last);
                    } else {
                        // 过期的系统缓存位置（可能是上次在其他地点的定位）不能当作轨迹起点
                        RawLogger.write(this, "RAW_LOCATION_DROPPED",
                                "reason=STALE_LAST_KNOWN|ageMs=" + age + "|provider=" + last.getProvider());
                    }
                }
            }
        } catch (SecurityException ignored) { }
    }

    /** 注册定位更新、GNSS/NMEA 监听与 WakeLock；返回是否有可用定位 provider。 */
    private boolean beginListeners(int gpsIntervalMs) {
        boolean anyProvider = false;
        if (lm == null) lm = (LocationManager) getSystemService(Context.LOCATION_SERVICE);
        try {
            if (lm != null && lm.isProviderEnabled(LocationManager.GPS_PROVIDER)) {
                lm.requestLocationUpdates(LocationManager.GPS_PROVIDER, gpsIntervalMs, 0, locListener);
                anyProvider = true;
                RawLogger.write(this, "EVENT", "GPS_PROVIDER_REGISTERED|true|intervalMs=" + gpsIntervalMs);
            } else {
                RawLogger.write(this, "EVENT", "GPS_PROVIDER_REGISTERED|false|reason=系统定位开关关闭或不可用");
            }
        } catch (SecurityException e) {
            RawLogger.error(this, "GPS_PROVIDER_REGISTER_FAILED", e);
        }
        try {
            if (lm != null && lm.isProviderEnabled(LocationManager.NETWORK_PROVIDER)) {
                lm.requestLocationUpdates(LocationManager.NETWORK_PROVIDER, 4000, 8, locListener);
                anyProvider = true;
                RawLogger.write(this, "EVENT", "NETWORK_PROVIDER_REGISTERED|true");
            } else {
                RawLogger.write(this, "EVENT", "NETWORK_PROVIDER_REGISTERED|false");
            }
        } catch (SecurityException e) {
            RawLogger.error(this, "NETWORK_PROVIDER_REGISTER_FAILED", e);
        }
        try {
            if (lm != null) {
                lm.registerGnssStatusCallback(gnssCallback, new android.os.Handler(android.os.Looper.getMainLooper()));
                nmeaListener = new android.location.OnNmeaMessageListener() {
                    @Override public void onNmeaMessage(String message, long timestamp) {
                        try {
                            if (message != null && message.startsWith("$")) RawLogger.nmea(TrackService.this, message);
                        } catch (Throwable t) { RawLogger.error(TrackService.this, "NMEA_CALLBACK", t); }
                    }
                };
                lm.addNmeaListener(nmeaListener);
                RawLogger.write(this, "EVENT", "GNSS_NMEA_LISTENER_REGISTERED|true");
            }
        } catch (Throwable e) {
            RawLogger.error(this, "GNSS_NMEA_LISTENER_FAILED", e);
        }
        try {
            PowerManager pm = (PowerManager) getSystemService(Context.POWER_SERVICE);
            if (pm != null) {
                wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "GPSHP:TrackWakeLock");
                wakeLock.acquire(6 * 60 * 60 * 1000L);
            }
        } catch (Throwable ignored) { }
        return anyProvider;
    }

    /** 注销定位监听、GNSS/NMEA 与 WakeLock（供停止/暂停/息屏切换复用）。 */
    private void endListeners() {
        if (lm != null) {
            try { lm.removeUpdates(locListener); } catch (Throwable ignored) { }
            try { lm.unregisterGnssStatusCallback(gnssCallback); } catch (Throwable ignored) { }
            try { if (nmeaListener != null) lm.removeNmeaListener(nmeaListener); } catch (Throwable ignored) { }
            nmeaListener = null;
        }
        if (wakeLock != null && wakeLock.isHeld()) wakeLock.release();
        wakeLock = null;
    }

    private void registerScreenReceiver() {
        if (screenReceiverRegistered) return;
        try {
            IntentFilter f = new IntentFilter();
            f.addAction(Intent.ACTION_SCREEN_ON);
            f.addAction(Intent.ACTION_SCREEN_OFF);
            if (Build.VERSION.SDK_INT >= 33) {
                registerReceiver(screenReceiver, f, Context.RECEIVER_NOT_EXPORTED);
            } else {
                registerReceiver(screenReceiver, f);
            }
            screenReceiverRegistered = true;
        } catch (Throwable t) {
            RawLogger.error(this, "SCREEN_RECEIVER_REGISTER_FAILED", t);
        }
    }

    private void unregisterScreenReceiver() {
        if (!screenReceiverRegistered) return;
        try { unregisterReceiver(screenReceiver); } catch (Throwable ignored) { }
        screenReceiverRegistered = false;
    }

    /** 息屏低功耗：开启时把定位降到 1 秒一次、传感器日志降到 1 Hz；亮屏恢复 200ms。 */
    private void applyScreenState(boolean screenOn) {
        if (!running || paused) return;
        boolean lowOn = getSharedPreferences(PREF, MODE_PRIVATE).getBoolean("low_power_on", true);
        boolean low = lowOn && !screenOn;
        int gpsMs = DeviceCompat.gpsIntervalMs(!low);
        if (lm != null) {
            try { lm.removeUpdates(locListener); } catch (Throwable ignored) { }
            try {
                if (lm.isProviderEnabled(LocationManager.GPS_PROVIDER))
                    lm.requestLocationUpdates(LocationManager.GPS_PROVIDER, gpsMs, 0, locListener);
                if (lm.isProviderEnabled(LocationManager.NETWORK_PROVIDER))
                    lm.requestLocationUpdates(LocationManager.NETWORK_PROVIDER, 4000, 8, locListener);
            } catch (Throwable t) { RawLogger.error(this, "LOW_POWER_UPDATE_FAILED", t); }
        }
        int hz = getSharedPreferences(PREF, MODE_PRIVATE).getInt("sensor_rate_hz", SensorHub.RATE_1HZ);
        if (low) {
            if (savedRateHz < 0) savedRateHz = hz;
            sensors.setRateHz(SensorHub.RATE_1HZ);
        } else if (savedRateHz >= 0) {
            sensors.setRateHz(savedRateHz);
            savedRateHz = -1;
        }
        RawLogger.write(this, "LOW_POWER", "screenOn=" + screenOn + "|lowPowerActive=" + low
                + "|gpsIntervalMs=" + gpsMs);
    }

    /** 暂停记录：保留当前轨迹与 .data 会话，停止采点/传感器/定位省电。 */
    private void pauseTracking() {
        if (!running || paused) return;
        paused = true;
        pausedSteps = sensors.getSteps();
        pausedStepSrc = sensors.getStepSource();
        pausedJumps = sensors.getJumps();
        endListeners();
        if (savedRateHz >= 0) { savedRateHz = -1; }
        sensors.stop();
        stopHrClient();
        autoPaused = false;
        lastActiveMs = 0;
        lastJumpTickMs = 0;
        jumpWinStartMs = 0;
        jumpWinJumps = 0;
        syncRuntimeToData();
        writeRecovery();
        RawLogger.write(this, "EVENT", "PAUSE|points=" + data.points.size() + "|movingS=" + (movingMs / 1000L));
        setNotificationText("已暂停记录（不采点，点 App 继续）");
        broadcastStatus("已暂停记录（不采点）");
    }

    private void resumeTracking() {
        if (!running || !paused) return;
        paused = false;
        SharedPreferences sp = getSharedPreferences(PREF, MODE_PRIVATE);
        int hz = sp.getInt("sensor_rate_hz", SensorHub.RATE_1HZ);
        sensors.setRateHz(hz);
        sensors.start(this, sensorListener);
        if (pausedSteps > 0) sensors.restoreSteps(pausedSteps, pausedStepSrc);
        if (pausedJumps > 0) sensors.restoreJumps(pausedJumps);
        boolean screenOn = true;
        try {
            PowerManager pm = (PowerManager) getSystemService(Context.POWER_SERVICE);
            screenOn = pm == null || pm.isInteractive();
        } catch (Throwable ignored) { }
        boolean low = sp.getBoolean("low_power_on", true) && !screenOn;
        boolean any = beginListeners(DeviceCompat.gpsIntervalMs(!low));
        if (low) { savedRateHz = hz; sensors.setRateHz(SensorHub.RATE_1HZ); }
        // 暂停期间不计入运动用时，也不计步频；心率设备重新连接
        lastActiveMs = 0;
        autoPaused = false;
        cadStepsBase = -1;
        cadTimeBase = 0;
        lastJumpTickMs = 0;
        lastJumpActiveMs = 0;
        jumpWinStartMs = 0;
        jumpWinJumps = 0;
        startHrClient();
        RawLogger.write(this, "EVENT", "RESUME|points=" + data.points.size() + "|movingS=" + (movingMs / 1000L));
        setNotificationText(null);
        broadcastStatus(any ? "继续记录中" : "请开启设备定位服务");
    }

    private Notification buildNotification(String text) {
        Intent ni = new Intent(this, MainActivity.class);
        ni.setFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP | Intent.FLAG_ACTIVITY_CLEAR_TOP);
        PendingIntent pi = PendingIntent.getActivity(this, 0, ni,
                PendingIntent.FLAG_UPDATE_CURRENT | (Build.VERSION.SDK_INT >= 23 ? PendingIntent.FLAG_IMMUTABLE : 0));
        Notification.Builder b;
        if (Build.VERSION.SDK_INT >= 26) {
            NotificationChannel ch = new NotificationChannel(CHANNEL_ID,
                    getString(R.string.channel_name), NotificationManager.IMPORTANCE_LOW);
            ch.setDescription("GPS / 北斗后台轨迹记录");
            NotificationManager nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
            if (nm != null) nm.createNotificationChannel(ch);
            b = new Notification.Builder(this, CHANNEL_ID);
        } else {
            b = new Notification.Builder(this);
        }
        b.setContentTitle(getString(R.string.service_title))
                .setContentText(text == null ? getString(R.string.service_text) : text)
                .setSmallIcon(R.mipmap.ic_launcher)
                .setContentIntent(pi)
                .setOngoing(true);
        // v1.9.0 通知栏快捷操作：暂停 / 继续、停止并保存（不用切回 App）
        int piFlags = PendingIntent.FLAG_UPDATE_CURRENT
                | (Build.VERSION.SDK_INT >= 23 ? PendingIntent.FLAG_IMMUTABLE : 0);
        Intent pauseI = new Intent(this, TrackService.class)
                .setAction(paused ? ACTION_RESUME : ACTION_PAUSE);
        PendingIntent pausePi = PendingIntent.getService(this, 2, pauseI, piFlags);
        Intent stopI = new Intent(this, TrackService.class).setAction(ACTION_STOP);
        PendingIntent stopPi = PendingIntent.getService(this, 3, stopI, piFlags);
        b.addAction(R.mipmap.ic_launcher, paused ? getString(R.string.action_resume)
                : getString(R.string.action_pause), pausePi);
        b.addAction(R.mipmap.ic_launcher, getString(R.string.action_stop_save), stopPi);
        return b.build();
    }

    private void startForegroundSafe() {
        Notification n = buildNotification(null);
        // Android 10-13 使用两参数版本；仅 Android 14+ 强制要求 location 前台服务类型
        if (Build.VERSION.SDK_INT >= 34) {
            startForeground(1, n, android.content.pm.ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION);
        } else {
            startForeground(1, n);
        }
    }

    private void setNotificationText(String text) {
        try {
            NotificationManager nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
            if (nm != null) nm.notify(1, buildNotification(text));
        } catch (Throwable ignored) { }
    }

    private final GnssStatus.Callback gnssCallback = new GnssStatus.Callback() {
        @Override public void onSatelliteStatusChanged(GnssStatus status) {
            try { onGnssStatus(status); }
            catch (Throwable t) { RawLogger.error(TrackService.this, "GNSS_CALLBACK", t); }
        }
        private void onGnssStatus(GnssStatus status) {
            if (status == null) return;
            int gps = 0, bei = 0, glo = 0, gal = 0;
            for (int i = 0; i < status.getSatelliteCount(); i++) {
                if (!status.usedInFix(i)) continue;
                int c = status.getConstellationType(i);
                if (c == GnssStatus.CONSTELLATION_GPS) gps++;
                else if (c == GnssStatus.CONSTELLATION_BEIDOU) bei++;
                else if (c == GnssStatus.CONSTELLATION_GLONASS) glo++;
                else if (c == GnssStatus.CONSTELLATION_GALILEO) gal++;
            }
            gpsSats = gps; beidouSats = bei; glonassSats = glo; galileoSats = gal;
            StringBuilder nav = new StringBuilder();
            if (gps > 0) nav.append("GPS|");
            if (bei > 0) nav.append("BEIDOU|");
            if (glo > 0) nav.append("GLONASS|");
            if (gal > 0) nav.append("GALILEO|");
            if (nav.length() == 0) nav.append("GPS|BEIDOU");
            navSystems = nav.substring(0, nav.length() - 1);
            long now = System.currentTimeMillis();
            if (now - lastGnssLogMs > 2000) {
                lastGnssLogMs = now;
                RawLogger.write(TrackService.this, "RAW_GNSS_SUMMARY",
                        "GPS=" + gps + "|BEIDOU=" + bei + "|GLONASS=" + glo + "|GALILEO=" + gal
                        + "|total=" + status.getSatelliteCount());
                RawLogger.gnss(TrackService.this, status);
            }
            broadcastStatus("GPS " + gps + " 星 · 北斗 " + bei + " 星");
        }
    };

    private final LocationListener locListener = new LocationListener() {
        @Override public void onLocationChanged(Location loc) {
            try { onLocation(loc); }
            catch (Throwable t) { RawLogger.error(TrackService.this, "LOCATION_CALLBACK", t); }
        }
        @Override public void onStatusChanged(String provider, int status, Bundle extras) { }
        @Override public void onProviderEnabled(String provider) { broadcastStatus("定位已启用：" + provider); }
        @Override public void onProviderDisabled(String provider) { broadcastStatus("定位已关闭：" + provider); }
    };

    private synchronized void onLocation(Location loc) {
        if (loc == null) return;
        // 原样日志：任何过滤之前先完整保存原始 Location（一字不改）
        RawLogger.location(this, "IN", loc);
        if (!running || paused) return;
        boolean isGnss = "gps".equals(loc.getProvider());
        long now = loc.getTime() > 0 ? loc.getTime() : System.currentTimeMillis();
        long wallNow = System.currentTimeMillis();
        // 只要收到 GNSS 回调就刷新时间戳（即使该点随后被静止/质量过滤丢弃），
        // 避免静止时 GNSS 被过滤 20 秒后网络定位重新混入造成跳点
        if (isGnss) lastGnssFixMs = wallNow;
        double rawLat = loc.getLatitude(), rawLon = loc.getLongitude();
        TrackPoint probe = new TrackPoint(now, rawLat, rawLon, 0, 0, 0, null, null, 0, 0);

        // 1) GNSS 优先：20 秒内有卫星定位时，屏蔽低精度网络定位，避免 GPS/北斗与基站/WiFi 交替造成红线反弹
        if (!isGnss && wallNow - lastGnssFixMs < 20000) {
            RawLogger.write(this, "RAW_LOCATION_DROPPED",
                    "reason=NETWORK_SUPPRESSED_BY_GNSS|provider=" + loc.getProvider()
                            + "|accuracy=" + loc.getAccuracy());
            return;
        }
        float maxAcc = isGnss ? 500f : 300f;
        if (loc.getAccuracy() > maxAcc) {
            RawLogger.write(this, "RAW_LOCATION_DROPPED",
                    "accuracy=" + loc.getAccuracy() + "|limit=" + maxAcc + "|reason=ACCURACY|provider=" + loc.getProvider());
            return;
        }
        double lat = rawLat, lon = rawLon;
        if (!data.points.isEmpty()) {
            int n = data.points.size();
            TrackPoint prev = data.points.get(n - 1);
            double dist = TrackPoint.distanceMeters(prev, probe);
            long dt = Math.max(1L, now - prev.time);
            if (dt < 300 && dist < 1.5) {
                RawLogger.write(this, "RAW_LOCATION_DROPPED",
                        "reason=DUPLICATE|provider=" + loc.getProvider() + "|dist=" + dist);
                // 静止重复点：刷新运动用时基准，避免停着一会儿后把静止时间算进运动用时
                if (lastActiveMs > 0) lastActiveMs = wallNow;
                return;
            }
            // 1.5) 零速保持（ZUPT）+ 自动暂停：传感器持续判定「静止」时冻结轨迹。
            //      室内 / 电磁干扰 / 弱信号环境下 GNSS 只有 3–5 颗星，位置会缓慢游走几十上百米，
            //      但每一步距离都不大，跳点与反弹规则拦不住；此时只要没有运动证据
            //      （线性加速度仍静止、GNSS 速度低、计步未增加），无论 GNSS 漂到哪都不追加点，
            //      等真正走动（加速度/计步/速度显示在动）立即恢复记录。
            boolean hasAcc = sensors.hasAccelerometer();
            boolean accelStill = hasAcc && sensors.isStillByAccel();
            boolean speedLow = !loc.hasSpeed() || loc.getSpeed() < 0.9f;
            boolean gnssSlow = loc.hasSpeed() && loc.getSpeed() < 0.7f;
            int stepsNow = sensors.getSteps();
            boolean stepChanged = sensors.hasStepSensor() && lastStepsSeen >= 0 && stepsNow != lastStepsSeen;
            lastStepsSeen = stepsNow;
            boolean stillNow;
            if (hasAcc) {
                // 有加速度计：硬件静止判定为主，GNSS 速度与计步只做辅助否决（坐车/快走不会误冻结）
                stillNow = accelStill && speedLow && !stepChanged;
            } else {
                // 无加速度计回退：GNSS 速度近零且计步未变化
                stillNow = gnssSlow && !stepChanged;
            }
            if (stillNow) {
                if (stillSinceMs == 0L) stillSinceMs = now;
            } else {
                stillSinceMs = 0L;
            }
            // 自动暂停：静止满 2 秒停表；一旦检测到运动就恢复（仅运动模式开启时生效；跳绳由 jumpTick 按次数驱动）
            boolean jumpMode = Workout.isJump(data.workoutType);
            if (!jumpMode && !stillNow && autoPaused) {
                autoPaused = false;
                lastActiveMs = wallNow;
                RawLogger.write(this, "EVENT", "AUTO_RESUME|movingS=" + (movingMs / 1000L)
                        + "|points=" + data.points.size());
                broadcastStatus("继续运动");
            }
            if (!jumpMode && stillNow && data.autoPause && !autoPaused && now - stillSinceMs >= 2000L) {
                autoPaused = true;
                lastActiveMs = wallNow;
                RawLogger.write(this, "EVENT", "AUTO_PAUSE|movingS=" + (movingMs / 1000L)
                        + "|points=" + data.points.size());
                broadcastStatus("自动暂停中（检测到静止，走起来自动继续）");
            }
            if (stillNow && now - stillSinceMs >= 800L) {
                lastActiveMs = wallNow; // 静止保持期间不计入运动用时
                double holdRadius = Math.max(8.0, Math.min(35.0, loc.getAccuracy() * 1.6));
                RawLogger.write(this, "RAW_LOCATION_DROPPED",
                        "reason=" + (dist < holdRadius ? "STILL_HOLD" : "STILL_DRIFT")
                                + "|provider=" + loc.getProvider() + "|dist=" + dist
                                + "|holdRadius=" + holdRadius + "|acc=" + loc.getAccuracy()
                                + "|sats=" + (gpsSats + beidouSats) + "|stillMs=" + (now - stillSinceMs)
                                + "|accelStill=" + accelStill + "|speed=" + (loc.hasSpeed() ? loc.getSpeed() : -1f));
                return;
            }
            // 2) 跳点抑制：超过合理移动速度（35 m/s + 精度容差）的点视为漂移/跳点
            double tolerance = Math.max(loc.getAccuracy(), 10f) * 2.0;
            double maxDist = dt / 1000.0 * 35.0 + tolerance;
            if (dist > maxDist) {
                RawLogger.write(this, "RAW_LOCATION_DROPPED",
                        "reason=JUMP|provider=" + loc.getProvider() + "|dist=" + dist
                                + "|limit=" + maxDist + "|dt=" + dt);
                return;
            }
            // 3) 反弹抑制：GPS 与北斗交替上报时常见「跳出去又弹回前前点附近」，剔除这种单步折返
            if (n >= 2 && dist > 12) {
                TrackPoint prevPrev = data.points.get(n - 2);
                double dBack = TrackPoint.distanceMeters(prevPrev, probe);
                double dStep = TrackPoint.distanceMeters(prevPrev, prev);
                if (dBack < Math.min(dist, dStep) * 0.55) {
                    RawLogger.write(this, "RAW_LOCATION_DROPPED",
                            "reason=BOUNCE|provider=" + loc.getProvider() + "|dist=" + dist
                                    + "|dBack=" + dBack + "|dStep=" + dStep);
                    return;
                }
            }
            // 4) 轻度指数平滑：抑制多星座坐标小幅抖动，慢走时平滑强，快速移动时跟随更及时
            double alpha = dist > 30 ? 0.85 : 0.65;
            lat = prev.lat + (lat - prev.lat) * alpha;
            lon = prev.lon + (lon - prev.lon) * alpha;
        }
        // 海拔可信度门限：室内弱信号（星少 / 水平精度差 / 垂直精度差）时 GNSS 海拔会出现 -170 m 之类突跳，
        // 不可信的定位只更新水平轨迹、不喂给海拔平滑，保持上次可信海拔；无气压计时不会污染海拔与累计爬升。
        boolean altTrusted;
        if (Build.VERSION.SDK_INT >= 26 && loc.hasVerticalAccuracy()) {
            altTrusted = loc.getAccuracy() <= 30f && loc.getVerticalAccuracyMeters() <= 30f;
        } else {
            altTrusted = loc.getAccuracy() <= 20f && (gpsSats + beidouSats) >= 6;
        }
        if (loc.hasAltitude() && altTrusted) sensors.updateGnssLocation(loc);
        if (altTrusted != lastAltTrusted) {
            lastAltTrusted = altTrusted;
            RawLogger.write(this, "EVENT", "ALT_TRUST|trusted=" + altTrusted
                    + "|acc=" + loc.getAccuracy() + "|gps=" + gpsSats + "|beidou=" + beidouSats
                    + "|vAcc=" + (Build.VERSION.SDK_INT >= 26 && loc.hasVerticalAccuracy()
                        ? loc.getVerticalAccuracyMeters() : -1f));
        }
        RawLogger.write(this, "RAW_LOCATION_ACCEPTED",
                "provider=" + loc.getProvider() + "|gpsSats=" + gpsSats + "|beidouSats=" + beidouSats
                        + "|smoothed=" + (lat != rawLat || lon != rawLon));
        String provider = isGnss ? "GNSS" : "NETWORK";
        String constellation = "GNSS".equals(provider) ? navSystems : "NETWORK";
        if ("GNSS".equals(provider) && gpsSats == 0 && beidouSats == 0) constellation = "GPS|BEIDOU";
        double alt = sensors.currentAltitude();
        // 心率：BLE 设备 10 秒内有更新才写入，避免断线后沿用旧值；步频优先计步传感器，无计步器按速度估算
        int hrNow = (currentHr > 0 && wallNow - lastHrMs <= 10000L) ? currentHr : 0;
        boolean jumpNow = Workout.isJump(data.workoutType);
        int cadNow = jumpNow ? currentCadence
                : computeCadence(sensors.getSteps(), sensors.hasStepSensor(),
                        loc.hasSpeed() ? loc.getSpeed() : 0f, wallNow);
        TrackPoint p = new TrackPoint(now, lat, lon,
                alt,
                loc.hasAccuracy() ? loc.getAccuracy() : 0,
                loc.hasSpeed() ? loc.getSpeed() : 0,
                provider, constellation, gpsSats, beidouSats,
                sensors.getPressureHpa(), sensors.getSource());
        p.hr = hrNow;
        p.cadence = cadNow;
        if (!jumpNow) {
            // 运动用时：只累计真正在移动的时间（手动暂停 / 自动暂停 / ZUPT 静止保持都不计），单段最多计 5 秒
            if (lastActiveMs > 0 && !autoPaused) {
                long dms = wallNow - lastActiveMs;
                if (dms > 0) movingMs += Math.min(dms, 5000L);
            }
            lastActiveMs = wallNow;
            // 累计距离与卡路里（增量计算，避免每个点 O(n) 重算整条轨迹）
            if (!data.points.isEmpty()) {
                TrackPoint prevAccepted = data.points.get(data.points.size() - 1);
                double seg = TrackPoint.distanceMeters(prevAccepted, p);
                if (seg > 0 && seg < 200) {
                    totalDistM += seg;
                    kcalTotal += Workout.segmentCalories(data.workoutType, p.time - prevAccepted.time, seg, data.weightKg);
                }
            }
            if (p.cadence >= 30 && p.cadence <= 260) {
                cadSum += p.cadence;
                cadCount++;
            }
        }
        // 心率累计：v1.7.1 起在心率回调里按心率样本累计（无 GNSS 点的跳绳也能统计）
        data.points.add(p);
        unsavedPoints++;
        if (jumpNow) jumpTick(wallNow);
        checkAutoLap();
        checkGoal();
        // 异常退出恢复点：只写 App 私有目录（不影响公共存储 .data 的少写策略），每 30 秒或每 50 点一次
        long nowMs = System.currentTimeMillis();
        if (nowMs - lastRecoveryMs >= 30000L || data.points.size() - lastRecoveryPoints >= 50) {
            writeRecovery();
        }
        // v1.8.2 记住最后定位位置（节流 15 秒），供下次冷启动地图默认居中
        if (nowMs - lastFixPrefMs >= 15000L) {
            lastFixPrefMs = nowMs;
            TileMapView.saveLastFix(this, p.lat, p.lon);
        }

        Intent b = new Intent(ACTION_LOCATION);
        b.putExtra("lat", p.lat);
        b.putExtra("lon", p.lon);
        // v1.9.4 调试工具浮窗需要精度与速度（只在本机广播，不落盘、不外传）
        b.putExtra("acc", p.accuracy);
        b.putExtra("speed", p.speed);
        float heading = sensors.hasCompass() ? sensors.getAzimuthDeg()
                : (loc.hasBearing() ? loc.getBearing() : 0f);
        b.putExtra("bearing", heading);
        b.putExtra("gps", gpsSats);
        b.putExtra("beidou", beidouSats);
        b.putExtra("provider", provider);
        b.putExtra("alt", alt);
        b.putExtra("elevGain", data.altitudeGainMeters());
        b.putExtra("steps", sensors.hasStepSensor() ? sensors.getSteps()
                : (int) Math.round(totalDistM / 0.7));
        b.putExtra("stepSource", sensors.hasStepSensor() ? sensors.getStepSource() : "ESTIMATED");
        b.putExtra("altSource", sensors.getSource());
        b.putExtra("pressure", sensors.getPressureHpa());
        b.putExtra("points", data.points.size());
        b.putExtra("count", data.points.size());
        // v1.7.0 运动模式实时指标（界面直接展示，避免每 200ms 重算整条轨迹）
        b.putExtra("workoutType", data.workoutType);
        b.putExtra("distM", totalDistM);
        b.putExtra("movingS", movingMs / 1000L);
        b.putExtra("kcal", kcalTotal);
        b.putExtra("hr", p.hr);
        b.putExtra("avgHr", hrCount > 0 ? (int) Math.round(hrSum / (double) hrCount) : 0);
        b.putExtra("maxHr", maxHrSeen);
        b.putExtra("cadence", p.cadence);
        b.putExtra("avgCadence", cadCount > 0 ? (int) Math.round(cadSum / (double) cadCount) : 0);
        b.putExtra("lapCount", lapCounter);
        b.putExtra("autoPaused", autoPaused);
        b.putExtra("goalReached", goalReached);
        b.putExtra("jumps", jumpsTotal);
        // v1.9.5 调试工具：同步本机底层采集快照（仅进程内读取）
        sHasFix = true;
        sLat = p.lat; sLon = p.lon; sAlt = p.alt;
        sElevGain = data.altitudeGainMeters();
        sAcc = p.accuracy; sSpeed = p.speed; sBearing = heading;
        sPressure = (float) p.pressureHpa;
        sProvider = provider;
        sConstellation = constellation;
        sGpsSats = gpsSats; sBeidouSats = beidouSats;
        sGlonassSats = glonassSats; sGalileoSats = galileoSats;
        sAltSource = sensors.getSource();
        sSteps = sensors.hasStepSensor() ? sensors.getSteps() : (int) Math.round(totalDistM / 0.7);
        sStepSource = sensors.hasStepSensor() ? sensors.getStepSource() : "ESTIMATED";
        sFileName = currentFileName;
        sMaxHr = maxHrSeen;
        sCadence = p.cadence;
        sAvgCadence = cadCount > 0 ? (int) Math.round(cadSum / (double) cadCount) : 0;
        sLapCount = lapCounter;
        sJumps = jumpsTotal;
        sAutoPaused = autoPaused;
        sFixWallMs = nowMs;
        b.setPackage(getPackageName());
        publishPluginSnapshot();
        try { sendBroadcast(b); } catch (Throwable t) { RawLogger.error(this, "BROADCAST_LOCATION_FAILED", t); }
        // 不再在画红线/采点过程中自动写盘：仅在停止记录、切到后台或用户主动点保存时保存
    }

    // ================= v1.7.0 运动模式：运行时累计、计圈、目标、心率设备 =================

    /** 开始时初始化运动运行时状态（兼容继续已有记录：沿用其累计距离 / 运动用时 / 计圈）。 */
    private void initRuntime() {
        totalDistM = Math.round(data.totalDistanceMeters());
        movingMs = Math.max(0L, data.movingSeconds * 1000L);
        lastActiveMs = 0;
        autoPaused = false;
        currentHr = 0;
        lastHrMs = 0;
        currentCadence = 0;
        cadStepsBase = -1;
        cadTimeBase = 0;
        kcalTotal = data.calories();
        hrSum = 0; hrCount = 0; maxHrSeen = 0;
        cadSum = 0; cadCount = 0;
        for (TrackPoint p : data.points) {
            if (p.hr >= 30 && p.hr <= 240) {
                hrSum += p.hr; hrCount++;
                if (p.hr > maxHrSeen) maxHrSeen = p.hr;
            }
            if (p.cadence >= 30 && p.cadence <= 260) { cadSum += p.cadence; cadCount++; }
        }
        lapCounter = data.laps.size();
        lapStartMovingMs = movingMs;
        lapStartDistM = totalDistM;
        lapPointStartIdx = data.points.size();
        int lapLen = Workout.lapDistanceMeters(data.workoutType);
        nextAutoLapM = lapLen > 0 ? (Math.floor(totalDistM / (double) lapLen) + 1) * lapLen : 0;
        if (Workout.isJump(data.workoutType)) {
            jumpsTotal = Math.max(data.jumps, sensors.getJumps());
            if (jumpsTotal > sensors.getJumps()) sensors.restoreJumps(jumpsTotal);
        } else {
            jumpsTotal = 0;
        }
        lastJumpsSeen = jumpsTotal;
        lapStartJumps = jumpsTotal;
        lastJumpTickMs = 0;
        lastJumpActiveMs = 0;
        jumpWinStartMs = 0;
        jumpWinJumps = 0;
        goalReached = isGoalReached();
    }

    private void syncRuntimeToData() {
        data.movingSeconds = Math.max(0L, movingMs / 1000L);
        data.jumps = jumpsTotal;
    }

    /** 按已绑定的 BLE 心率设备地址连接；未绑定则什么也不做。 */
    private void startHrClient() {
        stopHrClient();
        SharedPreferences sp = getSharedPreferences(PREF, MODE_PRIVATE);
        final String addr = sp.getString("hr_device_address", "");
        final String name = sp.getString("hr_device_name", "");
        if (!BleHrClient.isValidAddress(addr)) return;
        hrClient = new BleHrClient(this);
        // v1.8.0 老款小米/华米密钥（仅本地保存；为空则走标准心率广播）
        hrClient.setHuamiAuthKey(sp.getString("hr_auth_key", ""));
        hrClient.setListener(new BleHrClient.Listener() {
            @Override public void onScanResult(String address, String n, int rssi, boolean advertisesHr) { }
            @Override public void onState(String state, boolean connected) {
                sHrState = (connected ? "已连接" : "未连接")
                        + (state == null || state.isEmpty() ? "" : " · " + state);
                sHrDevice = connected ? name : "";
                if (!connected) sHrRssi = 0;
                RawLogger.write(TrackService.this, "EVENT", "BLE_HR_STATE|state=" + state + "|connected=" + connected);
                // 连接状态变化立即通知地图：已连接显示黄色箭头（等待首个 RSSI），断开则隐藏
                sendHrInfo(connected, name, addr, 0);
                if (connected || (state != null && (state.contains("未开启") || state.contains("没有")
                        || state.contains("权限") || state.contains("已断开") || state.contains("认证失败")))) {
                    broadcastStatus("心率设备：" + state);
                }
            }
            @Override public void onHeartRate(int bpm) {
                currentHr = bpm;
                lastHrMs = System.currentTimeMillis();
                if (bpm >= 30 && bpm <= 240) {
                    hrSum += bpm;
                    hrCount++;
                    if (bpm > maxHrSeen) maxHrSeen = bpm;
                }
            }
            @Override public void onRssi(int rssi) {
                sHrRssi = rssi;
                // 距离示意：RSSI 变化时刷新地图黄色箭头位置/文案（仅大致距离，不代表方位）
                sendHrInfo(true, name, addr, rssi);
            }
        });
        hrClient.connect(addr, name);
        RawLogger.write(this, "EVENT", "BLE_HR_CONNECT_TRY|name=" + name + "|address=" + addr);
    }

    /** 把绑定心率设备的连接状态、RSSI、估算距离广播给界面（地图黄色箭头用）。 */
    private void sendHrInfo(boolean connected, String name, String address, int rssi) {
        try {
            Intent b = new Intent(ACTION_HR_INFO);
            b.putExtra("connected", connected);
            b.putExtra("name", name == null ? "" : name);
            b.putExtra("address", address == null ? "" : address);
            b.putExtra("rssi", connected ? rssi : 0);
            b.putExtra("distM", connected ? BleHrClient.estimateDistanceMeters(rssi) : -1);
            b.putExtra("range", connected ? BleHrClient.distanceRangeLabel(rssi) : "");
            b.setPackage(getPackageName());
            sendBroadcast(b);
        } catch (Throwable t) {
            RawLogger.error(this, "BROADCAST_HR_INFO_FAILED", t);
        }
    }

    private void stopHrClient() {
        boolean had = hrClient != null;
        if (hrClient != null) {
            try { hrClient.disconnect(); } catch (Throwable ignored) { }
            hrClient = null;
        }
        currentHr = 0;
        lastHrMs = 0;
        sHrState = "未连接";
        sHrDevice = "";
        sHrRssi = 0;
        // 暂停 / 停止 / 解绑后清除地图上的黄色手环箭头
        if (had || running) sendHrInfo(false, "", "", 0);
    }

    /** 步频：优先计步传感器（3 秒窗口增量换算 spm），无计步器按速度与步幅估算；骑行不计步频。 */
    private int computeCadence(int stepsNow, boolean hasStep, float speedMps, long wallNow) {
        if (Workout.isCycling(data.workoutType)) return 0;
        if (hasStep) {
            if (cadStepsBase < 0) {
                cadStepsBase = stepsNow;
                cadTimeBase = wallNow;
                return currentCadence;
            }
            long dt = wallNow - cadTimeBase;
            if (dt >= 3000L) {
                int d = stepsNow - cadStepsBase;
                if (d >= 0 && dt <= 30000L) {
                    currentCadence = clampInt((int) Math.round(d * 60000.0 / dt), 0, 260);
                }
                cadStepsBase = stepsNow;
                cadTimeBase = wallNow;
            }
            return currentCadence;
        }
        if (speedMps > 0.4f) {
            double stride = Workout.strideMeters(data.workoutType, speedMps);
            if (stride > 0.2) return clampInt((int) Math.round(speedMps * 60.0 / stride), 0, 260);
        }
        return 0;
    }

    private static int clampInt(int v, int lo, int hi) {
        return Math.max(lo, Math.min(hi, v));
    }

    /**
     * 跳绳运行态推进：按加速度峰值计数增量累计次数、运动用时（自动暂停时停表）、卡路里与当前频次。
     * 由传感器摘要（约 2 秒一次，室内无 GNSS 也能工作）与定位回调共同驱动，内部按 250ms 节流避免重复累计。
     */
    private void jumpTick(long wallNow) {
        if (!running || paused || !Workout.isJump(data.workoutType)) return;
        if (lastJumpTickMs <= 0) {
            lastJumpTickMs = wallNow;
            lastJumpActiveMs = wallNow;
            lastJumpsSeen = sensors.getJumps();
            jumpWinStartMs = wallNow;
            jumpWinJumps = 0;
            jumpsTotal = Math.max(jumpsTotal, lastJumpsSeen);
            return;
        }
        long dt = wallNow - lastJumpTickMs;
        if (dt < 250L) return;
        int jNow = sensors.getJumps();
        int dj = jNow - lastJumpsSeen;
        if (dj < 0) dj = 0;
        if (dj > 80) dj = 80;
        if (dj > 0) {
            lastJumpActiveMs = wallNow;
            if (autoPaused) {
                autoPaused = false;
                RawLogger.write(this, "EVENT", "AUTO_RESUME|movingS=" + (movingMs / 1000L) + "|jumps=" + jNow);
                broadcastStatus("继续跳绳");
            }
        } else if (data.autoPause && !autoPaused && wallNow - lastJumpActiveMs >= 2000L) {
            autoPaused = true;
            RawLogger.write(this, "EVENT", "AUTO_PAUSE|movingS=" + (movingMs / 1000L) + "|jumps=" + jNow);
            broadcastStatus("自动暂停中（没检测到跳绳，开始跳自动继续）");
        }
        if (!autoPaused) movingMs += Math.min(dt, 5000L);
        if (dj > 0) {
            kcalTotal += Workout.segmentJumpCalories(dj, dt, data.weightKg);
            jumpWinJumps += dj;
        }
        long wdt = wallNow - jumpWinStartMs;
        if (wdt >= 2000L) {
            if (jumpWinJumps > 0) {
                currentCadence = clampInt((int) Math.round(jumpWinJumps * 60000.0 / wdt), 0, 260);
            } else if (wallNow - lastJumpActiveMs > 2500L) {
                currentCadence = 0;
            }
            jumpWinStartMs = wallNow;
            jumpWinJumps = 0;
        }
        jumpsTotal = jNow;
        lastJumpsSeen = jNow;
        lastJumpTickMs = wallNow;
        checkGoal();
    }

    /** 跳绳等传感器驱动指标广播：没有 GNSS 点时界面也能刷新次数 / 用时 / 卡路里 / 心率。 */
    private void broadcastJumpTick() {
        try {
            Intent b = new Intent(ACTION_WORKOUT_TICK);
            b.putExtra("workoutType", data.workoutType);
            b.putExtra("distM", 0);
            b.putExtra("jumps", jumpsTotal);
            b.putExtra("movingS", movingMs / 1000L);
            b.putExtra("kcal", kcalTotal);
            long wallNow = System.currentTimeMillis();
            b.putExtra("hr", currentHr > 0 && wallNow - lastHrMs <= 10000L ? currentHr : 0);
            b.putExtra("avgHr", hrCount > 0 ? (int) Math.round(hrSum / (double) hrCount) : 0);
            b.putExtra("maxHr", maxHrSeen);
            b.putExtra("cadence", currentCadence);
            b.putExtra("avgCadence", Workout.averageJumpRate(jumpsTotal, movingMs / 1000L));
            b.putExtra("lapCount", lapCounter);
            b.putExtra("autoPaused", autoPaused);
            b.putExtra("goalReached", goalReached);
            b.setPackage(getPackageName());
            sendBroadcast(b);
        } catch (Throwable t) {
            RawLogger.error(this, "BROADCAST_WORKOUT_TICK_FAILED", t);
        }
    }

    private int avgHrInRange(int from, int to) {
        long sum = 0; int n = 0;
        int end = Math.min(to, data.points.size());
        for (int i = Math.max(0, from); i < end; i++) {
            int hr = data.points.get(i).hr;
            if (hr >= 30 && hr <= 240) { sum += hr; n++; }
        }
        return n == 0 ? 0 : (int) Math.round(sum / (double) n);
    }

    private int avgCadenceInRange(int from, int to) {
        long sum = 0; int n = 0;
        int end = Math.min(to, data.points.size());
        for (int i = Math.max(0, from); i < end; i++) {
            int c = data.points.get(i).cadence;
            if (c >= 30 && c <= 260) { sum += c; n++; }
        }
        return n == 0 ? 0 : (int) Math.round(sum / (double) n);
    }

    /** 结束当前圈并开始新圈：自动（每 1 km / 400 m 等）或手动「计圈」；跳绳按次数结算。 */
    private synchronized void addLap(String kind, boolean announce) {
        if (!running) return;
        boolean jump = Workout.isJump(data.workoutType);
        if (data.points.isEmpty() && !jump) return;
        double lapDist = Math.max(0, totalDistM - lapStartDistM);
        int lapJumps = jump ? Math.max(0, jumpsTotal - lapStartJumps) : 0;
        long lapDurMs = Math.max(0, movingMs - lapStartMovingMs);
        if (jump) {
            if (lapJumps <= 0) {
                broadcastStatus("当前圈还没有跳绳次数，未计圈");
                return;
            }
        } else if ("manual".equals(kind) && lapDist < 1.0) {
            broadcastStatus("当前圈距离过短，未计圈");
            return;
        }
        GpshpData.Lap lap = new GpshpData.Lap();
        lap.index = ++lapCounter;
        lap.startMs = System.currentTimeMillis() - lapDurMs;
        lap.durationMs = lapDurMs;
        lap.distanceM = lapDist;
        lap.avgHr = avgHrInRange(lapPointStartIdx, data.points.size());
        lap.cadence = avgCadenceInRange(lapPointStartIdx, data.points.size());
        lap.jumps = lapJumps;
        lap.kind = kind == null ? "auto" : kind;
        data.laps.add(lap);
        lapStartMovingMs = movingMs;
        lapStartDistM = totalDistM;
        lapStartJumps = jumpsTotal;
        lapPointStartIdx = data.points.size();
        double pace = Workout.avgPaceSecPerKm(lapDurMs / 1000L, lapDist);
        RawLogger.write(this, "EVENT", "LAP|index=" + lap.index + "|kind=" + lap.kind
                + "|distM=" + lapDist + "|durationS=" + (lapDurMs / 1000L)
                + "|pace=" + Workout.paceText(pace) + "|avgHr=" + lap.avgHr + "|cadence=" + lap.cadence
                + "|jumps=" + lap.jumps);
        Intent b = new Intent(ACTION_LAP_DONE);
        b.putExtra("index", lap.index);
        b.putExtra("kind", lap.kind);
        b.putExtra("distM", lapDist);
        b.putExtra("durationS", lapDurMs / 1000L);
        b.putExtra("pace", Workout.paceText(pace));
        b.putExtra("avgHr", lap.avgHr);
        b.putExtra("jumps", lap.jumps);
        b.setPackage(getPackageName());
        try { sendBroadcast(b); } catch (Throwable ignored) { }
        if (jump) {
            broadcastStatus("第 " + lap.index + " 圈 · " + lapJumps + " 次 · 用时 "
                    + Workout.formatHms(lapDurMs / 1000L));
        } else {
            broadcastStatus("第 " + lap.index + " 圈 · " + Workout.distanceText(lapDist)
                    + (lapDurMs > 0 ? " · 配速 " + Workout.paceText(pace) : ""));
        }
        if (announce) {
            WorkoutVoice.vibrate(this, 120);
            if (voice != null && data.voiceAnnounce) {
                String msg;
                if (jump) {
                    msg = "已完成 " + lapJumps + " 次，第 " + lap.index + " 圈，用时 "
                            + Workout.formatSpeechDuration(lapDurMs / 1000L);
                } else if (Workout.isCycling(data.workoutType)) {
                    double kmh = lapDurMs > 0 ? lapDist / (lapDurMs / 1000.0) * 3.6 : 0;
                    msg = "已完成 " + Workout.distanceText(lapDist) + "，本圈均速 "
                            + String.format(Locale.US, "%.1f", kmh) + " 公里每小时，总用时 "
                            + Workout.formatSpeechDuration(movingMs / 1000L);
                } else {
                    msg = "已完成 " + Workout.distanceText(lapDist) + "，第 " + lap.index + " 圈，本圈配速 "
                            + Workout.paceSpeech(pace) + "，总用时 " + Workout.formatSpeechDuration(movingMs / 1000L);
                }
                if (hrCount > 0) msg += "，平均心率 " + Math.round(hrSum / (double) hrCount) + "。";
                voice.speak(msg);
            }
        }
    }

    /** 达到自动计圈距离时逐圈结算（跑步 1 km、冲刺 400 m、骑行 5 km）。 */
    private void checkAutoLap() {
        int lapLen = Workout.lapDistanceMeters(data.workoutType);
        if (lapLen <= 0) return;
        if (nextAutoLapM <= 0) nextAutoLapM = lapLen;
        int guard = 0;
        while (totalDistM >= nextAutoLapM && guard++ < 5) {
            nextAutoLapM += lapLen;
            addLap("auto", true);
        }
    }

    private boolean isGoalReached() {
        if (data.goalValue <= 0) return false;
        if (Workout.GOAL_DISTANCE.equals(data.goalType)) return totalDistM >= data.goalValue * 1000.0;
        if (Workout.GOAL_TIME.equals(data.goalType)) return movingMs >= data.goalValue * 60000.0;
        if (Workout.GOAL_CALORIES.equals(data.goalType)) return kcalTotal >= data.goalValue;
        if (Workout.GOAL_JUMPS.equals(data.goalType)) return jumpsTotal >= data.goalValue;
        return false;
    }

    /** 目标（距离 / 时间 / 卡路里）完成时播报一次，不停止记录。 */
    private void checkGoal() {
        if (goalReached || !isGoalReached()) return;
        goalReached = true;
        String msg;
        if (Workout.GOAL_DISTANCE.equals(data.goalType)) {
            msg = "目标 " + Workout.distanceText(data.goalValue * 1000) + " 已完成";
        } else if (Workout.GOAL_TIME.equals(data.goalType)) {
            msg = "目标 " + Workout.formatSpeechDuration((long) (data.goalValue * 60)) + " 已完成";
        } else if (Workout.GOAL_JUMPS.equals(data.goalType)) {
            msg = "跳绳 " + String.format(Locale.US, "%.0f", data.goalValue) + " 次已完成";
        } else {
            msg = "卡路里目标 " + String.format(Locale.US, "%.0f", data.goalValue) + " 千卡已完成";
        }
        RawLogger.write(this, "EVENT", "GOAL_REACHED|type=" + data.goalType + "|value=" + data.goalValue
                + "|distM=" + totalDistM + "|movingS=" + (movingMs / 1000L) + "|kcal=" + kcalTotal
                + "|jumps=" + jumpsTotal);
        broadcastStatus("🎯 " + msg + " · 用时 " + Workout.formatHms(movingMs / 1000L));
        WorkoutVoice.vibrate(this, 300);
        if (voice != null && data.voiceAnnounce) {
            voice.speak("目标已完成，" + msg + "，总用时 " + Workout.formatSpeechDuration(movingMs / 1000L)
                    + (hrCount > 0 ? "，平均心率 " + Math.round(hrSum / (double) hrCount) + "。" : "。"));
        }
    }

    /** 保存 .data 到 GPSHP/data；同一会话固定覆盖同一个文件，避免反复新建文件占满存储。 */
    public synchronized void saveNow() { saveNow(false); }

    public synchronized void saveNow(boolean silent) {
        syncRuntimeToData();
        if (!data.hasSession()) {
            if (!silent) broadcastSaved("", "", "暂无轨迹点，等待定位成功", false);
            return;
        }
        data.lastSaveTime = GpshpData.nowString();
        data.navSystems = navSystems;
        data.altSource = sensors.getSource();
        data.p0Hpa = sensors.getP0Hpa();
        data.steps = sensors.hasStepSensor() ? sensors.getSteps()
                : (int) Math.round(totalDistM / 0.7);
        data.stepSource = sensors.hasStepSensor() ? sensors.getStepSource() : "ESTIMATED";
        data.movingSeconds = Math.max(0L, movingMs / 1000L);
        data.jumps = jumpsTotal;
        data.status = running ? "ACTIVE" : "STOPPED";
        String fileName = currentFileName.isEmpty()
                ? GpshpData.defaultFileName(System.currentTimeMillis()) : currentFileName;
        String content = data.serialize();
        RawLogger.write(this, "EVENT", "SAVE_TRY|reason=" + (silent ? "BACKGROUND" : "USER")
                + "|points=" + data.points.size() + "|file=" + fileName);
        try {
            String path = TrackStore.save(this, fileName, content, null);
            currentFileName = fileName;
            lastSaveMs = System.currentTimeMillis();
            unsavedPoints = 0;
            if (!data.points.isEmpty()) {
                TrackPoint last = data.points.get(data.points.size() - 1);
                TileMapView.saveLastFix(this, last.lat, last.lon);
            }
            getSharedPreferences(PREF, MODE_PRIVATE).edit().putString("last_file", fileName).apply();
            RawLogger.write(this, "EVENT", "SAVE_OK|path=" + path + "|file=" + fileName);
            broadcastSaved(fileName, path, null, silent);
            maybeAutoSegment();
        } catch (Exception e) {
            RawLogger.error(this, "SAVE_FAILED", e);
            broadcastSaved("", "", e.getMessage(), false);
        }
    }

    private File recoveryFile() {
        return new File(getFilesDir(), "recovery.data");
    }

    /** 把当前未保存轨迹快照写到 App 私有目录，供异常退出后恢复（正常停止保存后删除）。 */
    private synchronized void writeRecovery() {
        syncRuntimeToData();
        if (!data.hasSession()) return;
        try {
            data.lastSaveTime = GpshpData.nowString();
            data.altSource = sensors.getSource();
            data.steps = sensors.hasStepSensor() ? sensors.getSteps()
                    : (int) Math.round(totalDistM / 0.7);
            data.stepSource = sensors.hasStepSensor() ? sensors.getStepSource() : "ESTIMATED";
            data.movingSeconds = Math.max(0L, movingMs / 1000L);
            data.jumps = jumpsTotal;
            data.status = "RECOVERY";
            String content = data.serialize();
            File tmp = new File(getFilesDir(), "recovery.tmp");
            FileOutputStream fos = new FileOutputStream(tmp, false);
            try { fos.write(content.getBytes(StandardCharsets.UTF_8)); fos.flush(); }
            finally { fos.close(); }
            File target = recoveryFile();
            if (target.exists()) target.delete();
            if (!tmp.renameTo(target)) {
                // 极少数文件系统 rename 失败时直接写目标文件
                FileOutputStream fos2 = new FileOutputStream(target, false);
                try { fos2.write(content.getBytes(StandardCharsets.UTF_8)); fos2.flush(); }
                finally { fos2.close(); }
                tmp.delete();
            }
            lastRecoveryMs = System.currentTimeMillis();
            lastRecoveryPoints = data.points.size();
        } catch (Throwable t) {
            RawLogger.error(this, "RECOVERY_WRITE_FAILED", t);
        }
    }

    /** 开启「按天自动分段」且跨天时：旧段已在 saveNow 写入旧文件，这里开启新段并通知界面清屏。 */
    private void maybeAutoSegment() {
        try {
            SharedPreferences sp = getSharedPreferences(PREF, MODE_PRIVATE);
            if (!sp.getBoolean("auto_segment_day", false)) return;
            if (data.startTime == null || data.startTime.length() < 10 || data.points.isEmpty()) return;
            String startDay = data.startTime.substring(0, 10).replace("-", "");
            String today = GpshpData.todayString();
            if (startDay.equals(today)) return;
            String oldFile = currentFileName;
            String oldSession = data.sessionId;
            data.points.clear();
            data.sensorRecords.clear();
            data.laps.clear();
            data.movingSeconds = 0;
            loadedPoints.clear();
            data.sessionId = "S" + System.currentTimeMillis();
            data.startTime = GpshpData.nowString();
            data.lastSaveTime = data.startTime;
            currentFileName = "";
            lastRecoveryMs = 0;
            lastRecoveryPoints = 0;
            // 新的一天：运动用时 / 计圈 / 目标 / 累计指标全部从零开始
            totalDistM = 0; movingMs = 0; lastActiveMs = 0; autoPaused = false; kcalTotal = 0;
            hrSum = 0; hrCount = 0; maxHrSeen = 0; cadSum = 0; cadCount = 0;
            jumpsTotal = 0; data.jumps = 0; sensors.restoreJumps(0);
            lastJumpsSeen = 0; lastJumpTickMs = 0; lastJumpActiveMs = 0; jumpWinStartMs = 0; jumpWinJumps = 0;
            lapCounter = 0; lapStartMovingMs = 0; lapStartDistM = 0; lapStartJumps = 0; lapPointStartIdx = 0;
            int lapLen = Workout.lapDistanceMeters(data.workoutType);
            nextAutoLapM = lapLen;
            goalReached = false;
            sp.edit().putString("session_id", data.sessionId)
                    .putString("start_time", data.startTime)
                    .remove("last_file").apply();
            try { recoveryFile().delete(); } catch (Throwable ignored) { }
            Intent seg = new Intent(ACTION_SEGMENT);
            seg.putExtra(EXTRA_FILE, oldFile == null ? "" : oldFile);
            seg.putExtra("oldSession", oldSession == null ? "" : oldSession);
            seg.setPackage(getPackageName());
            sendBroadcast(seg);
            RawLogger.write(this, "EVENT", "AUTO_SEGMENT|savedFile=" + oldFile
                    + "|newSession=" + data.sessionId + "|startDay=" + startDay);
        } catch (Throwable t) {
            RawLogger.error(this, "AUTO_SEGMENT_FAILED", t);
        }
    }

    private void stopTracking(boolean save) {
        endListeners();
        lm = null;
        unregisterScreenReceiver();
        unregisterBatteryReceiver();
        savedRateHz = -1;
        sensors.stop();
        stopHrClient();
        if (voice != null) {
            try { voice.shutdown(); } catch (Throwable ignored) { }
            voice = null;
        }
        running = false;
        paused = false;
        autoPaused = false;
        lastActiveMs = 0;
        publishPluginSnapshot();
        syncRuntimeToData();
        RawLogger.write(this, "EVENT", "STOP|save=" + save + "|points=" + data.points.size()
                + "|workout=" + data.workoutType + "|movingS=" + (movingMs / 1000L)
                + "|laps=" + data.laps.size());
        if (save) saveNow();
        else stopForeground(true);
        // 正常停止后删除恢复快照（已写入 .data 或用户主动丢弃）
        try { recoveryFile().delete(); } catch (Throwable ignored) { }
        stopSelf();
    }

    // ===================== v1.9.13 扩展插件 markWaypoint / setField =====================

    /**
     * 往当前轨迹写一个带标签与备注的标记点（不计入距离，只记录位置 + 时间 + 标记）。
     * 用最后一个轨迹点的位置作为标记位置；无轨迹点（如室内跳绳）时位置填 0。
     */
    private void markWaypoint(String tag, String note) {
        if (!running) return;
        GpshpData.Waypoint w = new GpshpData.Waypoint();
        w.time = System.currentTimeMillis();
        w.tag = tag == null ? "" : tag.trim();
        w.note = note == null ? "" : note.trim();
        if (!data.points.isEmpty()) {
            TrackPoint last = data.points.get(data.points.size() - 1);
            w.lat = last.lat;
            w.lon = last.lon;
            w.alt = last.alt;
        }
        data.waypoints.add(w);
        RawLogger.write(this, "EVENT", "MARK_WAYPOINT|tag=" + w.tag + "|note=" + w.note
                + "|lat=" + w.lat + "|lon=" + w.lon + "|total=" + data.waypoints.size());
    }

    /** 写一个自定义字段到当前记录元数据（key-value，导出时附加）。 */
    private void setField(String key, String value) {
        if (!running) return;
        if (!JsonPlugin.isValidId(key)) return;
        String v = value == null ? "" : value.trim();
        if (v.length() > 128) v = v.substring(0, 128);
        data.fields.put(key, v);
        RawLogger.write(this, "EVENT", "SET_FIELD|key=" + key + "|value=" + v + "|total=" + data.fields.size());
    }

    private void broadcastSaved(String file, String path, String error, boolean silent) {
        Intent b = new Intent(ACTION_SAVED);
        b.putExtra(EXTRA_FILE, file);
        b.putExtra(EXTRA_PATH, path);
        b.putExtra(EXTRA_SILENT, silent);
        // 不通过 Binder 传递全量轨迹内容：轨迹点多了会超过 1MB 事务上限，
        // 触发 TransactionTooLargeException 导致进程崩溃；Activity 改为按文件名读取。
        b.putExtra(EXTRA_ERROR, error == null ? "" : error);
        b.setPackage(getPackageName());
        try { sendBroadcast(b); } catch (Throwable t) { RawLogger.error(this, "BROADCAST_SAVED_FAILED", t); }
    }

    private void handleSensorAction(String mode) {
        if (mode == null) mode = "status";
        if ("zero".equals(mode)) {
            double c = sensors.calibrateZero();
            broadcastStatus("高度已校零（原读数 " + String.format(java.util.Locale.US, "%.1f", c) + " m）");
        } else if ("reset".equals(mode)) {
            sensors.resetZero();
            broadcastStatus("已恢复海拔基准");
        } else if ("rate0".equals(mode) || "rate1".equals(mode) || "rate5".equals(mode)) {
            int hz = "rate5".equals(mode) ? SensorHub.RATE_5HZ
                    : ("rate1".equals(mode) ? SensorHub.RATE_1HZ : SensorHub.RATE_OFF);
            sensors.setRateHz(hz);
            getSharedPreferences(PREF, MODE_PRIVATE).edit().putInt("sensor_rate_hz", hz).apply();
            broadcastStatus("传感器日志频率：" + (hz == 0 ? "关闭" : hz + " Hz"));
        }
        broadcastSensorInfo();
    }

    private void broadcastSensorInfo() {
        Intent b = new Intent(ACTION_SENSOR_INFO);
        b.putExtra("text", sensors.statusText());
        b.putExtra("report", sensors.getSensorReport());
        b.setPackage(getPackageName());
        try { sendBroadcast(b); } catch (Throwable ignored) { }
    }

    // v1.9.3 插件网关状态快照（只读摘要，不含坐标 / 轨迹文件；与插件网关同进程）
    static volatile boolean sRunning = false;
    static volatile boolean sPaused = false;
    static volatile String sWorkoutType = "";
    static volatile long sDistM = 0;
    static volatile long sMovingS = 0;
    static volatile int sPoints = 0;
    static volatile int sHr = 0;
    static volatile int sAvgHr = 0;
    static volatile double sKcal = 0;

    // v1.9.5 调试工具（Activity 可移动窗口）读取的底层采集快照：只在本进程内共享，不写盘、不外传
    static volatile SensorHub sSensors = null;
    static volatile boolean sHasFix = false;
    static volatile double sLat = 0, sLon = 0, sAlt = 0, sElevGain = 0;
    static volatile float sAcc = 0, sSpeed = 0, sBearing = 0, sPressure = 0;
    static volatile int sGpsSats = 0, sBeidouSats = 0, sGlonassSats = 0, sGalileoSats = 0;
    static volatile String sProvider = "", sConstellation = "", sAltSource = "", sStepSource = "";
    static volatile String sFileName = "";
    static volatile int sSteps = 0, sMaxHr = 0, sCadence = 0, sAvgCadence = 0, sLapCount = 0, sJumps = 0;
    static volatile boolean sAutoPaused = false;
    static volatile long sFixWallMs = 0;
    static volatile String sHrState = "", sHrDevice = "";
    static volatile int sHrRssi = 0;

    // v1.9.13 声明式规则引擎：JSON 声明条件→动作，记录中评估触发
    private final java.util.List<RuleEngine.Rule> ruleList = new java.util.ArrayList<>();
    private long lastRuleEvalMs = 0;
    private static final long RULE_EVAL_INTERVAL_MS = 3000L;

    /** 刷新插件状态快照（在状态变化与每次位置广播后调用）。 */
    private void publishPluginSnapshot() {
        try {
            sRunning = running;
            sPaused = paused;
            sWorkoutType = data.workoutType == null ? "" : data.workoutType;
            sDistM = totalDistM;
            sMovingS = movingMs / 1000L;
            sPoints = data.points.size();
            sHr = currentHr;
            sAvgHr = hrCount > 0 ? (int) Math.round(hrSum / (double) hrCount) : 0;
            sKcal = kcalTotal;
            sFileName = currentFileName;
            sAutoPaused = autoPaused;
            sLapCount = lapCounter;
            sJumps = jumpsTotal;
        } catch (Throwable ignored) { }
        // v1.9.16 桌面小组件刷新（节流：每 4 秒最多一次）
        long nowMs = System.currentTimeMillis();
        if (nowMs - lastWidgetRefreshMs > 4000L) {
            lastWidgetRefreshMs = nowMs;
            try {
                Intent bw = new Intent(RecordWidgetProvider.ACTION_WIDGET_REFRESH);
                bw.setPackage(getPackageName());
                sendBroadcast(bw);
            } catch (Throwable ignored) { }
        }
        // v1.9.13 规则引擎评估（节流：每 3 秒最多一次）
        evaluateRules();
    }

    private long lastWidgetRefreshMs = 0;

    // ===================== v1.9.13 声明式规则引擎 =====================

    /** 从 GPSHP/BETA/plugins/rules/*.json 加载规则文件。 */
    private void loadRules() {
        ruleList.clear();
        if (!Experimental.isEnabled(this, Experimental.ID_RULES)) return;
        try {
            java.util.List<String> files = BetaDir.listRuleFiles(this);
            for (String name : files) {
                String json = BetaDir.readRuleFile(this, name);
                if (json == null) continue;
                java.util.List<RuleEngine.Rule> parsed = RuleParser.parse(json);
                ruleList.addAll(parsed);
            }
            if (!ruleList.isEmpty()) {
                RawLogger.write(this, "EVENT", "RULES_LOADED|count=" + ruleList.size());
            }
        } catch (Throwable t) {
            RawLogger.error(this, "RULES_LOAD", t);
        }
    }

    /** 评估规则并执行触发的动作。 */
    private void evaluateRules() {
        if (ruleList.isEmpty() || !running || paused) return;
        long now = System.currentTimeMillis();
        if (now - lastRuleEvalMs < RULE_EVAL_INTERVAL_MS) return;
        lastRuleEvalMs = now;
        try {
            RuleEngine.Status s = new RuleEngine.Status(
                    running, paused, data.points.size(),
                    totalDistM,
                    data.points.isEmpty() ? 0 : data.points.get(data.points.size() - 1).speed,
                    currentHr, movingMs / 1000L);
            java.util.List<String> actions = RuleEngine.evaluate(ruleList, s);
            for (String a : actions) {
                executeRuleAction(a);
            }
        } catch (Throwable t) {
            RawLogger.error(this, "RULES_EVAL", t);
        }
    }

    /** 执行规则触发的动作。 */
    private void executeRuleAction(String action) {
        if (action == null || !running) return;
        switch (action) {
            case "lap":
                if (!paused) { addLap("rule", false); RawLogger.write(this, "EVENT", "RULE_FIRE|action=lap"); }
                break;
            case "pause":
                if (!paused) { pauseTracking(); RawLogger.write(this, "EVENT", "RULE_FIRE|action=pause"); }
                break;
            case "resume":
                if (paused) { resumeTracking(); RawLogger.write(this, "EVENT", "RULE_FIRE|action=resume"); }
                break;
            case "mark":
                markWaypoint("rule", "auto mark from rule engine");
                RawLogger.write(this, "EVENT", "RULE_FIRE|action=mark");
                break;
            case "stop":
                stopTracking(true);
                RawLogger.write(this, "EVENT", "RULE_FIRE|action=stop");
                break;
            case "field":
                data.fields.put("rule_fired", GpshpData.nowString());
                RawLogger.write(this, "EVENT", "RULE_FIRE|action=field");
                break;
            default: break;
        }
    }

    private void broadcastStatus(String msg) {
        publishPluginSnapshot();
        Intent b = new Intent(ACTION_STATUS);
        b.putExtra("message", msg);
        b.putExtra("paused", paused);
        b.setPackage(getPackageName());
        try { sendBroadcast(b); } catch (Throwable ignored) { }
    }

    @Override public void onDestroy() {
        unregisterScreenReceiver();
        unregisterBatteryReceiver();
        stopHrClient();
        if (voice != null) {
            try { voice.shutdown(); } catch (Throwable ignored) { }
            voice = null;
        }
        if (running) stopTracking(true);
        sRunning = false;
        sPaused = false;
        sHr = 0;
        if (sSensors == sensors) sSensors = null;
        RawLogger.flushNow();
        super.onDestroy();
    }
}
