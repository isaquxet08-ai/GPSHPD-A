package com.gpshp.tracker;

import android.Manifest;
import android.content.Context;
import android.content.pm.PackageManager;
import android.hardware.Sensor;
import android.hardware.SensorEvent;
import android.hardware.SensorEventListener;
import android.hardware.SensorManager;
import android.location.Location;
import android.os.Build;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * GPSHP 全传感器接入中心
 *
 * - 自动枚举并注册设备上的全部传感器（气压/高度、加速度、陀螺仪、磁场/罗盘、
 *   光线、接近、温度、湿度、计步、心率、重力、线性加速度、旋转矢量等）。
 * - 所有原始读数一字不改写入原样日志 RAW_SENSOR（含 sensor type/name、timestampNs、
 *   accuracy、values 原始 float 数组），并按 2 秒汇总写入 .data 的 SENSOR 行。
 * - 高度：气压计优先（标准大气压公式，支持 GPS 反推 p0 与手动校零）；
 *   无气压计（如 vivo 部分机型 / 部分机型 / 部分机型）自动降级为 GNSS 海拔。
 * - 日志频率可切换（1Hz / 5Hz / 关闭），默认 1Hz，避免高频传感器塞爆存储。
 */
public class SensorHub implements SensorEventListener {
    public static final int RATE_OFF = 0;
    public static final int RATE_1HZ = 1;
    public static final int RATE_5HZ = 5;

    public static final String SOURCE_BAROMETER = "BAROMETER";
    public static final String SOURCE_GNSS = "GNSS";
    public static final String SOURCE_NONE = "NONE";

    private static final double STD_P0_HPA = 1013.25;
    private static final long SUMMARY_INTERVAL_MS = 2000L;

    public interface SampleListener {
        void onSensorSummary(String line);
        void onCompassBearing(float azimuthDeg);
    }

    private Context ctx;
    private SensorManager sm;
    private final List<Sensor> sensors = new ArrayList<>();
    private final List<Sensor> registered = new ArrayList<>();
    private final Map<Integer, Long> lastLogMs = new HashMap<>();
    private final Map<Integer, String> latestValues = new LinkedHashMap<>();
    private final Map<Integer, String> latestNames = new LinkedHashMap<>();
    private SampleListener listener;
    private int rateHz = RATE_1HZ;

    private String sensorReport = "";
    private String source = SOURCE_NONE;
    private double lastPressureHpa = 0;
    private double p0Hpa = STD_P0_HPA;
    private boolean p0CalibratedByGnss = false;
    private double baroAlt = 0;
    private double gnssAlt = 0;
    private float gnssVerticalAcc = 0;
    private boolean hasGnssAlt = false;
    private double smoothAlt = 0;
    private boolean hasSmoothAlt = false;
    private int altRejectCount = 0;
    private double altRejectRef = 0;
    private double zeroOffset = 0;

    private int steps = 0;
    private float lastStepCounter = -1f;
    private float azimuthDeg = -1f;
    private float lightLux = -1f;
    private float proximityCm = -1f;
    private float temperatureC = Float.NaN;
    private float humidityPct = Float.NaN;
    private long lastSummaryMs = 0;
    private long lastBearingMs = 0;
    private float lastBroadcastAzimuth = -999f;
    private boolean hasCompass = false;
    private float rawAzimuthDeg = -1f;
    private float smoothAzimuth = -1f;
    private final float[] bearingWindow = new float[9];
    private int bearingWindowCount = 0;
    private int bearingWindowIdx = 0;
    // v1.8.3 大角度偏差需持续一段时间才快速跟随，避免瞬时噪声把箭头甩出去
    private long fastFollowSince = 0;
    private final float[] gravityVec = new float[3];
    private final float[] magVec = new float[3];
    private boolean gravityInit = false;
    private boolean magInit = false;
    private boolean hasGravitySensor = false;
    private long lastCompassLogMs = 0;
    private int interferenceCount = 0;
    private boolean hasStepSensor = false;
    private boolean hasStepCounterData = false;
    private String stepSource = "NONE";
    private String compassSource = "NONE";
    private int compassPriority = 0;
    private String stillSource = "GNSS";
    private boolean hasLinearAccel = false;
    private float linearAccelEma = -1f;
    private int linearAccelSamples = 0;
    private boolean missingActivityPermission = false;
    private boolean missingBodyPermission = false;
    private boolean hasAccelerometer = false;
    private float lastAccelMag = -1f;
    private float accelDeltaEma = -1f;
    private int accelSamples = 0;
    // v1.7.1 跳绳计数：加速度合量峰值检测（慢跟随重力基线 + 滞回 + 不应期）
    private int jumps = 0;
    private float jumpBaseline = -1f;
    private boolean jumpArmed = true;
    private long lastJumpMs = 0;

    public synchronized void start(Context context, SampleListener sampleListener) {
        stop();
        resetStats();
        ctx = context == null ? null : context.getApplicationContext();
        listener = sampleListener;
        if (ctx == null) return;
        try {
            sm = (SensorManager) ctx.getSystemService(Context.SENSOR_SERVICE);
            if (sm == null) {
                RawLogger.write(ctx, "SENSOR_HUB", "SENSOR_MANAGER_UNAVAILABLE");
                return;
            }
            List<Sensor> all = sm.getSensorList(Sensor.TYPE_ALL);
            StringBuilder report = new StringBuilder();
            report.append("COUNT=").append(all == null ? 0 : all.size());
            if (all != null) {
                for (Sensor s : all) {
                    if (s == null) continue;
                    sensors.add(s);
                    report.append(" ; [type=").append(s.getType())
                            .append(",stringType=").append(s.getStringType())
                            .append(",name=").append(s.getName())
                            .append(",vendor=").append(s.getVendor())
                            .append(",minDelay=").append(s.getMinDelay())
                            .append(",maxRange=").append(s.getMaximumRange())
                            .append(",resolution=").append(s.getResolution())
                            .append(']');
                }
            }
            sensorReport = report.toString();
            RawLogger.write(ctx, "RAW_SENSOR_LIST", sensorReport);

            missingActivityPermission = false;
            missingBodyPermission = false;
            int count = 0;
            for (Sensor s : sensors) {
                String needPerm = missingPermission(s.getType());
                if (needPerm != null) {
                    if (Manifest.permission.ACTIVITY_RECOGNITION.equals(needPerm))
                        missingActivityPermission = true;
                    else
                        missingBodyPermission = true;
                    RawLogger.write(ctx, "SENSOR_SKIPPED", "need " + needPerm
                            + "|type=" + s.getType() + "|name=" + s.getName());
                    continue;
                }
                try {
                    // 触发式传感器（minDelay<=0，如计步/显著运动）必须用 0 延迟注册
                    int delay = s.getMinDelay() <= 0
                            ? 0
                            : (s.getType() == Sensor.TYPE_PRESSURE
                                || s.getType() == Sensor.TYPE_ACCELEROMETER
                                || s.getType() == Sensor.TYPE_GYROSCOPE
                                || s.getType() == Sensor.TYPE_MAGNETIC_FIELD
                                || s.getType() == Sensor.TYPE_ROTATION_VECTOR
                                || s.getType() == Sensor.TYPE_GEOMAGNETIC_ROTATION_VECTOR
                                || s.getType() == Sensor.TYPE_LINEAR_ACCELERATION)
                                ? SensorManager.SENSOR_DELAY_FASTEST
                                : SensorManager.SENSOR_DELAY_UI;
                    if (sm.registerListener(this, s, delay)) {
                        registered.add(s);
                        count++;
                    } else {
                        RawLogger.write(ctx, "SENSOR_REGISTER_FAILED",
                                "registerListener returned false|type=" + s.getType()
                                        + "|name=" + s.getName() + "|delay=" + delay);
                    }
                } catch (Throwable t) {
                    RawLogger.write(ctx, "SENSOR_REGISTER_FAILED", "type=" + s.getType()
                            + "|name=" + s.getName() + "|err=" + t);
                }
            }
            source = hasBarometerHardware() ? SOURCE_BAROMETER : SOURCE_GNSS;
            RawLogger.write(ctx, "ALTIMETER", "REGISTERED_SENSORS=" + count
                    + "|barometer=" + hasBarometerHardware()
                    + "|source=" + source + "|rateHz=" + rateHz
                    + "|device=" + Build.MANUFACTURER + " " + Build.MODEL
                    + "|android=" + Build.VERSION.RELEASE + "(API " + Build.VERSION.SDK_INT + ")");
        } catch (Throwable t) {
            RawLogger.error(ctx, "SENSOR_HUB_START_FAILED", t);
        }
    }

    /** Android 10+ 计步需要 ACTIVITY_RECOGNITION；Android 14+ 心率需要 BODY_SENSORS。 */
    private String missingPermission(int type) {
        if (Build.VERSION.SDK_INT >= 29
                && (type == Sensor.TYPE_STEP_COUNTER || type == Sensor.TYPE_STEP_DETECTOR)
                && ctx != null
                && ctx.checkSelfPermission(Manifest.permission.ACTIVITY_RECOGNITION)
                    != PackageManager.PERMISSION_GRANTED) {
            return Manifest.permission.ACTIVITY_RECOGNITION;
        }
        if (Build.VERSION.SDK_INT >= 34 && type == Sensor.TYPE_HEART_RATE
                && ctx != null
                && ctx.checkSelfPermission(Manifest.permission.BODY_SENSORS)
                    != PackageManager.PERMISSION_GRANTED) {
            return Manifest.permission.BODY_SENSORS;
        }
        return null;
    }

    private static boolean isPressureSensor(Sensor s) {
        if (s.getType() == Sensor.TYPE_PRESSURE) return true;
        String st = s.getStringType() == null ? "" : s.getStringType().toLowerCase(Locale.US);
        String name = s.getName() == null ? "" : s.getName().toLowerCase(Locale.US);
        return st.contains("pressure") || st.contains("barometer") || st.contains("altitude")
                || name.contains("pressure") || name.contains("barometer") || name.contains("altitude");
    }

    public synchronized boolean hasBarometerHardware() {
        for (Sensor s : sensors) if (isPressureSensor(s)) return true;
        return false;
    }

    public synchronized void stop() {
        if (sm != null) {
            for (Sensor s : registered) {
                try { sm.unregisterListener(this, s); } catch (Throwable ignored) { }
            }
        }
        registered.clear();
        sensors.clear();
        sm = null;
        listener = null;
        // 统计值（步数/罗盘/姿态）不在此清除：暂停记录调用 stop() 后再恢复需要保留
    }

    /** 清零统计与滤波状态（仅新开始一次记录时由 start() 调用）。 */
    private synchronized void resetStats() {
        lastStepCounter = -1f;
        steps = 0;
        hasStepSensor = false;
        hasStepCounterData = false;
        stepSource = "NONE";
        compassPriority = 0;
        compassSource = "NONE";
        smoothAzimuth = -1f;
        bearingWindowCount = 0;
        bearingWindowIdx = 0;
        fastFollowSince = 0;
        lastBroadcastAzimuth = -999f;
        hasGravitySensor = false;
        gravityInit = false;
        magInit = false;
        hasLinearAccel = false;
        linearAccelEma = -1f;
        linearAccelSamples = 0;
        hasAccelerometer = false;
        lastAccelMag = -1f;
        accelDeltaEma = -1f;
        accelSamples = 0;
        jumps = 0;
        jumpBaseline = -1f;
        jumpArmed = true;
        lastJumpMs = 0;
        lastLogMs.clear();
        latestValues.clear();
        latestNames.clear();
    }

    /** 暂停恢复后把暂停前的步数写回，继续在该基数上累加（STEP_COUNTER 以新事件为基准继续增量）。 */
    /** 暂停恢复 / 继续历史记录时写回已计跳绳次数。 */
    public synchronized void restoreJumps(int savedJumps) {
        if (savedJumps < 0) return;
        jumps = savedJumps;
        jumpArmed = true;
    }

    public synchronized int getJumps() { return jumps; }

    public synchronized void restoreSteps(int savedSteps, String source) {
        if (savedSteps <= 0) return;
        steps = savedSteps;
        hasStepSensor = true;
        stepSource = source == null || "NONE".equals(source) ? "STEP_COUNTER" : source;
        if ("STEP_COUNTER".equals(stepSource)) hasStepCounterData = true;
    }

    public synchronized void setRateHz(int hz) {
        rateHz = hz == RATE_5HZ ? RATE_5HZ : (hz == RATE_1HZ ? RATE_1HZ : RATE_OFF);
        RawLogger.write(ctx, "SENSOR_HUB", "RATE_CHANGED|rateHz=" + rateHz);
    }

    public synchronized int getRateHz() { return rateHz; }
    public synchronized int getRegisteredCount() { return registered.size(); }
    public synchronized int getTotalSensorCount() { return sensors.size(); }
    public synchronized String getSensorReport() { return sensorReport; }
    public synchronized String getSource() { return source; }
    public synchronized double getPressureHpa() { return lastPressureHpa; }
    public synchronized double getP0Hpa() { return p0Hpa; }
    public synchronized int getSteps() { return steps; }
    public synchronized float getAzimuthDeg() { return azimuthDeg; }
    public synchronized boolean hasCompass() { return hasCompass; }
    public synchronized boolean hasStepSensor() { return hasStepSensor; }
    public synchronized String getStepSource() { return stepSource; }
    public synchronized String getCompassSource() { return compassSource; }
    public synchronized String getStillSource() { return stillSource; }
    public synchronized boolean missingActivityPermission() { return missingActivityPermission; }
    public synchronized boolean hasAccelerometer() { return hasAccelerometer; }
    public synchronized float getAccelDeltaEma() { return accelDeltaEma; }

    /** 静止判定优先线性加速度（已去重力），无该传感器时回退加速度模长波动，再无则回退 GNSS 速度。 */
    public synchronized boolean isStillByAccel() {
        if (hasLinearAccel && linearAccelSamples >= 8 && linearAccelEma >= 0) {
            return linearAccelEma < 0.25f;
        }
        return hasAccelerometer && accelSamples >= 8 && accelDeltaEma >= 0 && accelDeltaEma < 0.12f;
    }
    public synchronized Map<Integer, String> latestSnapshot() {
        return new LinkedHashMap<>(latestValues);
    }

    /** 各类传感器最新原始读数对应的传感器名称（v1.9.5 调试窗口显示用）。 */
    public synchronized Map<Integer, String> latestNameSnapshot() {
        return new LinkedHashMap<>(latestNames);
    }

    /**
     * 跳绳次数估算：加速度合量高出慢跟随重力基线 4.0 m/s² 记一次，回落到 1.2 m/s² 以下重新预备，
     * 不应期 180 ms（上限约 330 次/分），避免一次跳跃/落地抖动被计成多次。
     */
    private void updateJumpPeak(float mag, long wall) {
        if (jumpBaseline <= 0f || jumpBaseline < 5f || jumpBaseline > 20f) {
            jumpBaseline = mag;
            return;
        }
        jumpBaseline = jumpBaseline * 0.996f + mag * 0.004f;
        float dyn = mag - jumpBaseline;
        if (dyn > 4.0f) {
            if (jumpArmed && wall - lastJumpMs >= 180L) {
                jumps++;
                lastJumpMs = wall;
                jumpArmed = false;
            }
        } else if (dyn < 1.2f) {
            jumpArmed = true;
        }
    }

    public synchronized boolean hasJumpSensor() { return hasAccelerometer; }

    @Override public void onAccuracyChanged(Sensor sensor, int accuracy) { }

    @Override public void onSensorChanged(SensorEvent event) {
        try {
            if (event == null || event.sensor == null || event.values == null || event.values.length == 0) return;
            Sensor sensor = event.sensor;
            int type = sensor.getType();
            long wall = System.currentTimeMillis();
            StringBuilder raw = new StringBuilder();
            for (int i = 0; i < event.values.length; i++) {
                if (i > 0) raw.append(',');
                raw.append(Float.toString(event.values[i])); // 原始 float 一字不改
            }
            String values = raw.toString();
            latestValues.put(type, values);
            latestNames.put(type, sensor.getName());
            interpret(type, event.values, wall);

            if (rateHz > RATE_OFF) {
                long minInterval = 1000L / rateHz;
                Long last = lastLogMs.get(type);
                boolean force = (type == Sensor.TYPE_STEP_DETECTOR)
                        || (type == Sensor.TYPE_STEP_COUNTER && steps > 0 && (last == null));
                if (force || last == null || wall - last >= minInterval) {
                    lastLogMs.put(type, wall);
                    RawLogger.write(ctx, "RAW_SENSOR",
                            "type=" + type + "|stringType=" + sensor.getStringType()
                                    + "|name=" + sensor.getName()
                                    + "|timestampNs=" + event.timestamp
                                    + "|accuracy=" + event.accuracy
                                    + "|values=" + values);
                }
            }
            if (wall - lastSummaryMs >= SUMMARY_INTERVAL_MS) {
                lastSummaryMs = wall;
                emitSummary(wall);
            }
        } catch (Throwable t) {
            RawLogger.error(ctx, "SENSOR_CALLBACK", t);
        }
    }

    private synchronized void interpret(int type, float[] v, long wall) {
        switch (type) {
            case Sensor.TYPE_PRESSURE:
                if (v[0] > 100 && v[0] < 1200) {
                    double hpa = v[0];
                    boolean changed = Math.abs(hpa - lastPressureHpa) > 0.0001;
                    lastPressureHpa = hpa;
                    if (!p0CalibratedByGnss && hasGnssAlt && gnssVerticalAcc <= 12f) {
                        double ratio = 1.0 - gnssAlt / 44330.0;
                        if (ratio > 0.5 && ratio < 1.5) {
                            p0Hpa = hpa / Math.pow(ratio, 5.255);
                            p0CalibratedByGnss = true;
                            RawLogger.write(ctx, "ALTIMETER", "P0_AUTO_CALIBRATED|p0=" + p0Hpa
                                    + "|gnssAlt=" + gnssAlt + "|vAcc=" + gnssVerticalAcc);
                        }
                    }
                    if (changed) baroAlt = pressureToAltitude(hpa, p0Hpa);
                }
                break;
            case Sensor.TYPE_ACCELEROMETER: {
                hasAccelerometer = true;
                if (v.length >= 3) {
                    float mag = (float) Math.sqrt(v[0] * v[0] + v[1] * v[1] + v[2] * v[2]);
                    if (lastAccelMag >= 0) {
                        float d = Math.abs(mag - lastAccelMag);
                        accelDeltaEma = accelDeltaEma < 0 ? d : accelDeltaEma * 0.8f + d * 0.2f;
                        accelSamples++;
                    }
                    lastAccelMag = mag;
                    updateJumpPeak(mag, wall);
                    // 无 TYPE_GRAVITY 时，对加速度做低通近似重力，抑制走路倾斜抖动
                    if (!hasGravitySensor) {
                        if (!gravityInit) {
                            gravityVec[0] = v[0]; gravityVec[1] = v[1]; gravityVec[2] = v[2];
                            gravityInit = true;
                        } else {
                            for (int i = 0; i < 3; i++) gravityVec[i] = gravityVec[i] * 0.88f + v[i] * 0.12f;
                        }
                    }
                }
                break;
            }
            case Sensor.TYPE_GRAVITY:
                hasGravitySensor = true;
                if (v.length >= 3) {
                    gravityVec[0] = v[0]; gravityVec[1] = v[1]; gravityVec[2] = v[2];
                    gravityInit = true;
                }
                break;
            case Sensor.TYPE_LINEAR_ACCELERATION:
                hasLinearAccel = true;
                stillSource = "LINEAR_ACCELERATION";
                if (v.length >= 3) {
                    float mag = (float) Math.sqrt(v[0] * v[0] + v[1] * v[1] + v[2] * v[2]);
                    linearAccelEma = linearAccelEma < 0 ? mag : linearAccelEma * 0.85f + mag * 0.15f;
                    linearAccelSamples++;
                }
                break;
            case Sensor.TYPE_ROTATION_VECTOR:
            case Sensor.TYPE_GEOMAGNETIC_ROTATION_VECTOR: {
                int prio = type == Sensor.TYPE_ROTATION_VECTOR ? 4 : 3;
                String src = type == Sensor.TYPE_ROTATION_VECTOR
                        ? "ROTATION_VECTOR" : "GEOMAGNETIC_ROTATION_VECTOR";
                if (prio < compassPriority) break;
                // 旋转矢量 use-bias 字段为第 4 位，仅前 3 位是四元数 x/y/z
                if (v.length >= 3 && (v[0] != 0 || v[1] != 0 || v[2] != 0 || v.length > 3)) {
                    float[] R = new float[9];
                    SensorManager.getRotationMatrixFromVector(R, v);
                    // 有原始地磁读数时沿用磁干扰屏蔽，避免融合矢量被强磁带偏
                    float magStrength = magInit ? (float) Math.sqrt(magVec[0] * magVec[0]
                            + magVec[1] * magVec[1] + magVec[2] * magVec[2]) : 45f;
                    if (magInit && (magStrength < 20f || magStrength > 90f)) {
                        interferenceCount++;
                    } else {
                        compassPriority = prio;
                        compassSource = src;
                        // v1.8.3 用水平投影求方位，解决竖握手机时 getOrientation 的万向节死锁放大
                        computeStableBearing(azimuthFromRotationMatrix(R), wall, magStrength);
                    }
                }
                break;
            }
            case Sensor.TYPE_MAGNETIC_FIELD:
                if (v.length >= 3) {
                    if (!magInit) {
                        magVec[0] = v[0]; magVec[1] = v[1]; magVec[2] = v[2];
                        magInit = true;
                    } else {
                        for (int i = 0; i < 3; i++) magVec[i] = magVec[i] * 0.70f + v[i] * 0.30f;
                    }
                }
                break;
            case Sensor.TYPE_STEP_COUNTER:
                // 优先使用系统累计计步器；STEP_DETECTOR 只在其缺席时兜底，避免双计
                if (v[0] >= 0) {
                    hasStepSensor = true;
                    hasStepCounterData = true;
                    stepSource = "STEP_COUNTER";
                    if (lastStepCounter < 0) {
                        lastStepCounter = v[0];
                    } else if (v[0] > lastStepCounter) {
                        int inc = (int) Math.round(v[0] - lastStepCounter);
                        if (inc > 0 && inc < 50) steps += inc;
                        lastStepCounter = v[0];
                    }
                }
                break;
            case Sensor.TYPE_STEP_DETECTOR:
                if (!hasStepCounterData && v[0] >= 0.5f) {
                    hasStepSensor = true;
                    stepSource = "STEP_DETECTOR";
                    steps++;
                }
                break;
            case Sensor.TYPE_ORIENTATION:
                if (v.length > 0 && compassPriority < 2) {
                    compassPriority = 2;
                    compassSource = "ORIENTATION";
                    computeStableBearing(norm360(v[0]), wall, magInit ? (float) Math.sqrt(
                            magVec[0] * magVec[0] + magVec[1] * magVec[1] + magVec[2] * magVec[2]) : 0f);
                }
                break;
            case Sensor.TYPE_LIGHT:
                lightLux = v[0];
                break;
            case Sensor.TYPE_PROXIMITY:
                proximityCm = v[0];
                break;
            case Sensor.TYPE_AMBIENT_TEMPERATURE:
            case Sensor.TYPE_TEMPERATURE:
                temperatureC = v[0];
                break;
            case Sensor.TYPE_RELATIVE_HUMIDITY:
                humidityPct = v[0];
                break;
            default:
                break;
        }
        // 罗盘回退链：旋转矢量 > 地磁旋转矢量 > ORIENTATION > 重力+地磁自算
        if ((type == Sensor.TYPE_MAGNETIC_FIELD || type == Sensor.TYPE_ACCELEROMETER
                || type == Sensor.TYPE_GRAVITY)
                && gravityInit && magInit && hasAccelerometer && compassPriority < 1) {
            float magStrength = (float) Math.sqrt(magVec[0] * magVec[0]
                    + magVec[1] * magVec[1] + magVec[2] * magVec[2]);
            if (magStrength < 20f || magStrength > 90f) {
                interferenceCount++;
                if (wall - lastCompassLogMs >= 1000L) {
                    lastCompassLogMs = wall;
                    RawLogger.write(ctx, "RAW_COMPASS_INTERFERENCE",
                            "magStrengthuT=" + magStrength + "|count=" + interferenceCount);
                }
            } else {
                float[] R = new float[9];
                float[] I = new float[9];
                if (SensorManager.getRotationMatrix(R, I, gravityVec, magVec)) {
                    compassPriority = 1;
                    compassSource = "GRAVITY+MAG";
                    // v1.8.3 同样改用水平投影方位，避免大倾角下方位角被放大
                    computeStableBearing(azimuthFromRotationMatrix(R), wall, magStrength);
                }
            }
        }
    }

    /**
     * 圆周中值（去瞬时尖峰）+ 自适应低通 + 死区广播。
     * v1.8.3：窗口从 7 扩到 9，小幅抖动抑制更强；大角度偏差需持续 350ms 才快跟随，
     * 避免磁干扰 / 噪声把蓝色箭头瞬间甩出 45°–90°。
     */
    private void computeStableBearing(float raw, long wall, float magStrength) {
        rawAzimuthDeg = raw;
        if (smoothAzimuth < 0) smoothAzimuth = raw;
        bearingWindow[bearingWindowIdx] = raw;
        bearingWindowIdx = (bearingWindowIdx + 1) % bearingWindow.length;
        if (bearingWindowCount < bearingWindow.length) bearingWindowCount++;
        float[] diffs = new float[bearingWindowCount];
        for (int i = 0; i < bearingWindowCount; i++) {
            diffs[i] = angleDiff(bearingWindow[i], smoothAzimuth);
        }
        java.util.Arrays.sort(diffs);
        float median = norm360(smoothAzimuth + diffs[bearingWindowCount / 2]);
        float d = angleDiff(median, smoothAzimuth);
        float abs = Math.abs(d);
        if (abs > 30f) {
            if (fastFollowSince == 0L) fastFollowSince = wall;
        } else {
            fastFollowSince = 0L;
        }
        boolean sustainedTurn = fastFollowSince != 0L && wall - fastFollowSince >= 350L;
        float alpha = adaptiveAlpha(abs, sustainedTurn);
        smoothAzimuth = norm360(smoothAzimuth + d * alpha);
        azimuthDeg = smoothAzimuth;
        hasCompass = true;
        if (wall - lastCompassLogMs >= 1000L) {
            lastCompassLogMs = wall;
            RawLogger.write(ctx, "RAW_COMPASS",
                    "rawDeg=" + raw + "|medianDeg=" + median + "|stableDeg=" + smoothAzimuth
                            + "|alpha=" + alpha
                            + "|magStrengthuT=" + magStrength + "|gravity="
                            + gravityVec[0] + "," + gravityVec[1] + "," + gravityVec[2]
                            + "|mag=" + magVec[0] + "," + magVec[1] + "," + magVec[2]);
        }
        notifyBearing(wall);
    }

    /**
     * 从设备到世界（X 东 / Y 北 / Z 天）的旋转矩阵求手机朝向方位角（磁北为 0，顺时针为正）。
     * 取机身顶端 +Y 与背面 -Z 在水平面投影的加权和：
     * - 平放时 Y 水平投影最大，结果与原来的 atan2(R[1], R[4]) 完全一致；
     * - 竖握时 Y 几乎垂直、投影趋近 0，改用 -Z（手机背面朝向）的水平投影；
     * - 两者按水平投影长度的平方加权，中间姿态平滑过渡，避免 getOrientation 在俯仰接近 ±90° 时
     *   因 atan2(≈0, ≈0) 把 1° 的轻微倾斜放大成几十度的跳动。
     */
    public static float azimuthFromRotationMatrix(float[] R) {
        if (R == null || R.length < 9) return 0f;
        float ye = R[1], yn = R[4];
        float ze = -R[2], zn = -R[5];
        float hy = (float) Math.sqrt(ye * ye + yn * yn);
        float hz = (float) Math.sqrt(ze * ze + zn * zn);
        float e, n;
        if (hy < 0.05f && hz < 0.05f) {
            e = ye;
            n = yn;
        } else {
            float wy = hy * hy;
            float wz = hz * hz;
            e = ye * wy + ze * wz;
            n = yn * wy + zn * wz;
        }
        if (e == 0f && n == 0f) return 0f;
        return norm360((float) Math.toDegrees(Math.atan2(e, n)));
    }

    /**
     * 自适应低通系数：偏差越小越稳（几乎不动），偏差越大跟随越快。
     * 大角度（>30°）只有持续 350ms 以上才用快速系数，瞬时跳变仍按慢速处理。
     */
    public static float adaptiveAlpha(float absDiffDeg, boolean sustainedTurn) {
        if (absDiffDeg < 2.0f) return 0.05f;
        if (absDiffDeg < 6.0f) return 0.10f;
        if (absDiffDeg < 15.0f) return 0.18f;
        if (absDiffDeg > 30.0f) return sustainedTurn ? 0.42f : 0.20f;
        return 0.22f;
    }

    private void notifyBearing(long wall) {
        if (listener == null || smoothAzimuth < 0) return;
        float diff = lastBroadcastAzimuth < -900f
                ? 360f : Math.abs(angleDiff(smoothAzimuth, lastBroadcastAzimuth));
        // v1.8.3 死区从 1.5° 提到 2.0°、最短间隔 80ms → 120ms，箭头更稳且减少重绘
        if (wall - lastBearingMs >= 120L && (diff >= 2.0f || lastBroadcastAzimuth < -900f)) {
            lastBearingMs = wall;
            lastBroadcastAzimuth = smoothAzimuth;
            listener.onCompassBearing(smoothAzimuth);
        }
    }

    private static float norm360(float a) {
        a %= 360f;
        return a < 0 ? a + 360f : a;
    }

    /** 两角度间最短带符号差值，范围 (-180, 180]，避免 0°/360° 跨越时跳变。 */
    private static float angleDiff(float a, float b) {
        float d = (a - b) % 360f;
        if (d > 180f) d -= 360f;
        if (d < -180f) d += 360f;
        return d;
    }

    private static float[] parseFloatArray(String s) {
        if (s == null || s.length() == 0) return null;
        String[] p = s.split(",");
        float[] out = new float[p.length];
        try {
            for (int i = 0; i < p.length; i++) out[i] = Float.parseFloat(p[i]);
            return out;
        } catch (NumberFormatException e) { return null; }
    }

    /** 每次定位回调把 GNSS 原始海拔交给传感器中心，用于无气压计时降级与气压基准校准。 */
    public synchronized void updateGnssLocation(Location loc) {
        if (loc == null || !loc.hasAltitude()) return;
        double a = loc.getAltitude();
        // 地表合理范围（死海 -430 m ～ 7000 m），范围外直接丢弃
        if (!Double.isFinite(a) || a < -500 || a > 7000) return;
        gnssAlt = a;
        gnssVerticalAcc = Build.VERSION.SDK_INT >= 26 && loc.hasVerticalAccuracy()
                ? loc.getVerticalAccuracyMeters() : 0;
        hasGnssAlt = true;
        if (source == SOURCE_NONE) source = SOURCE_GNSS;
    }

    /** 当前海拔：气压计优先，无气压计用 GNSS 海拔轻度平滑。 */
    public synchronized double currentAltitude() {
        double raw;
        if (hasBarometerHardware() && lastPressureHpa > 0) {
            raw = baroAlt;
            source = SOURCE_BAROMETER;
        } else if (hasGnssAlt) {
            raw = gnssAlt;
            source = SOURCE_GNSS;
        } else {
            return 0;
        }
        boolean baro = SOURCE_BAROMETER.equals(source);
        double alpha = baro ? 1.0 : 0.45;
        if (!hasSmoothAlt) {
            smoothAlt = raw;
            hasSmoothAlt = true;
        } else if (baro) {
            // 气压计：基准校准 / 天气变化允许整体平移
            smoothAlt = raw;
            altRejectCount = 0;
        } else if (Math.abs(raw - smoothAlt) > 25) {
            // GNSS 海拔单次突跳超过 25 m（室内多路径 / 电磁干扰会报 -170 m 之类）：
            // 丢弃本次读数，保持上次可信海拔，避免海拔与累计爬升被污染；
            // 连续 15 次都稳定在同一新高度才认定为真实变化（如暂停很久后换了地点）再重新锚定。
            if (altRejectCount > 0 && Math.abs(raw - altRejectRef) < 10) altRejectCount++;
            else { altRejectCount = 1; altRejectRef = raw; }
            if (altRejectCount >= 15) {
                smoothAlt = raw;
                altRejectCount = 0;
            }
        } else {
            smoothAlt = smoothAlt + (raw - smoothAlt) * alpha;
            altRejectCount = 0;
        }
        return smoothAlt + zeroOffset;
    }

    public static double pressureToAltitude(double hPa, double p0Hpa) {
        if (hPa <= 0 || p0Hpa <= 0) return 0;
        return 44330.0 * (1.0 - Math.pow(hPa / p0Hpa, 1.0 / 5.255));
    }

    /** 手动校零：把当前高度设为 0m。 */
    public synchronized double calibrateZero() {
        double cur = currentAltitude();
        zeroOffset = -cur;
        RawLogger.write(ctx, "ALTIMETER", "CALIBRATE_ZERO|currentAlt=" + cur
                + "|source=" + source + "|offset=" + zeroOffset);
        return cur;
    }

    public synchronized void resetZero() {
        RawLogger.write(ctx, "ALTIMETER", "RESET_ZERO|oldOffset=" + zeroOffset);
        zeroOffset = 0;
    }

    private void emitSummary(long wall) {
        if (listener == null) return;
        StringBuilder sb = new StringBuilder();
        sb.append("SENSOR|").append(wall).append('|');
        boolean first = true;
        for (Map.Entry<Integer, String> e : latestValues.entrySet()) {
            if (!first) sb.append(';');
            first = false;
            sb.append(e.getKey()).append('=').append(e.getValue());
            // 分隔符转义，保证 .data 的 | 字段结构不被破坏
            sb.append('@').append(safeName(latestNames.get(e.getKey())));
        }
        if (first) return;
        listener.onSensorSummary(sb.toString());
    }

    private static String safeName(String s) {
        return s == null ? "?" : s.replace("|", "/").replace(";", ",").replace("\n", " ");
    }

    /** 供诊断/传感器面板展示的中文摘要。 */
    public synchronized String statusText() {
        StringBuilder sb = new StringBuilder();
        sb.append("已注册传感器：").append(registered.size()).append(" / ").append(sensors.size()).append('\n');
        sb.append("高度来源：").append(SOURCE_BAROMETER.equals(source) ? "气压计（高精度）"
                : (SOURCE_GNSS.equals(source) ? "GPS / 北斗海拔（本机无气压计）" : "等待定位")).append('\n');
        sb.append("当前海拔：").append(String.format(Locale.US, "%.1f m", currentAltitude()));
        if (lastPressureHpa > 0) sb.append("  ·  气压：").append(String.format(Locale.US, "%.2f hPa", lastPressureHpa));
        sb.append('\n');
        sb.append("步数：").append(steps).append(" 步");
        if (azimuthDeg >= 0) sb.append("  ·  罗盘方位：").append(String.format(Locale.US, "%.0f°（磁北，稳滤波）", azimuthDeg));
        else sb.append("  ·  罗盘：不可用（箭头用移动方向）");
        if (interferenceCount > 0) sb.append("\n磁干扰屏蔽：").append(interferenceCount).append(" 次（箭头保持上次方向）");
        sb.append('\n');
        if (lightLux >= 0) sb.append("光照：").append(String.format(Locale.US, "%.1f lx", lightLux)).append("  ");
        if (proximityCm >= 0) sb.append("接近：").append(String.format(Locale.US, "%.1f cm", proximityCm)).append("  ");
        if (!Float.isNaN(temperatureC)) sb.append("温度：").append(String.format(Locale.US, "%.1f ℃", temperatureC)).append("  ");
        if (!Float.isNaN(humidityPct)) sb.append("湿度：").append(String.format(Locale.US, "%.1f %", humidityPct));
        sb.append('\n');
        sb.append("罗盘来源：").append(compassSource.isEmpty() || "NONE".equals(compassSource)
                ? "回退定位方向" : compassSource).append('\n');
        sb.append("静止判定：").append("LINEAR_ACCELERATION".equals(stillSource)
                ? "线性加速度计" : (hasAccelerometer ? "加速度计" : "回退 GNSS 速度"))
                .append("  ·  步数来源：").append(hasStepSensor ? stepSource : "回退距离/步幅估算").append('\n');
        sb.append("传感器日志频率：");
        sb.append(rateHz == RATE_OFF ? "关闭" : (rateHz + " Hz"));
        if (missingActivityPermission) {
            sb.append("\n⚠ 缺少「活动识别」权限，计步传感器未启用；请点下方「授予计步权限」并重新开始记录。");
        }
        return sb.toString();
    }
}
