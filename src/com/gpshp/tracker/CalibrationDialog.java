package com.gpshp.tracker;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
import android.content.DialogInterface;
import android.content.SharedPreferences;
import android.graphics.Color;
import android.hardware.Sensor;
import android.hardware.SensorEvent;
import android.hardware.SensorEventListener;
import android.hardware.SensorManager;
import android.os.Handler;
import android.os.Looper;
import android.util.TypedValue;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.TextView;

import java.util.Locale;

/**
 * v1.8.2 进入应用时的传感器校准环节。
 *
 * - 能自动完成的：位置（首次定位后自动校准）、海拔（气压计 / GNSS 自动基准）、
 *   加速度与陀螺（系统自动零偏），界面只展示状态，不需要用户操作。
 * - 需要人工的：罗盘（磁力计 / 旋转矢量）。精度低或不可靠时，引导用户手持手机画 8 字
 *   或绕三个轴转动；系统根据转动自动更新校准，本应用只负责读取精度并给出提示。
 * - 完全离线：无第三方库、不联网；只写本机 SharedPreferences 和原样日志（不写 .data）。
 */
public final class CalibrationDialog {
    private static final String PREF = "gpshp_state";
    private static final String KEY_SEEN = "calib_seen";
    private static final String KEY_LAST = "calib_last_prompt_ms";
    private static final String KEY_OK = "calib_compass_ok";
    /** 首次必提示；之后每 7 天检查一次（手动入口不受此限制）。 */
    private static final long CALIB_INTERVAL_MS = 7L * 24L * 60L * 60L * 1000L;

    private CalibrationDialog() { }

    // ---------- 纯逻辑（供单元测试） ----------

    public static String accuracyLabel(int accuracy) {
        switch (accuracy) {
            case SensorManager.SENSOR_STATUS_ACCURACY_HIGH: return "高";
            case SensorManager.SENSOR_STATUS_ACCURACY_MEDIUM: return "中等";
            case SensorManager.SENSOR_STATUS_ACCURACY_LOW: return "低";
            case SensorManager.SENSOR_STATUS_UNRELIABLE: return "不可靠";
            default: return "检测中";
        }
    }

    public static String accuracyHint(int accuracy) {
        switch (accuracy) {
            case SensorManager.SENSOR_STATUS_ACCURACY_HIGH: return "已自动校准，无需操作";
            case SensorManager.SENSOR_STATUS_ACCURACY_MEDIUM: return "已可用，继续画 8 字可提升精度";
            case SensorManager.SENSOR_STATUS_ACCURACY_LOW: return "请手持手机在空中缓慢画 8 字，或绕三个轴转动";
            case SensorManager.SENSOR_STATUS_UNRELIABLE: return "请远离金属 / 磁吸手机壳，再缓慢画 8 字";
            default: return "正在读取罗盘精度…";
        }
    }

    public static int progressOf(int accuracy) {
        switch (accuracy) {
            case SensorManager.SENSOR_STATUS_ACCURACY_HIGH: return 100;
            case SensorManager.SENSOR_STATUS_ACCURACY_MEDIUM: return 70;
            case SensorManager.SENSOR_STATUS_ACCURACY_LOW: return 35;
            case SensorManager.SENSOR_STATUS_UNRELIABLE: return 8;
            default: return 0;
        }
    }

    /** 中等及以上即认为罗盘可用。 */
    public static boolean isUsable(int accuracy) {
        return accuracy >= SensorManager.SENSOR_STATUS_ACCURACY_MEDIUM;
    }

    /** 合并磁力计与旋转矢量两路精度：都有效时取较保守的较低值。 */
    public static int combineAccuracy(int magAccuracy, int rotAccuracy) {
        if (magAccuracy >= 0 && rotAccuracy >= 0) return Math.min(magAccuracy, rotAccuracy);
        return Math.max(magAccuracy, rotAccuracy);
    }

    /** 与 SensorHub 的磁干扰阈值保持一致：正常地磁约 20–90 µT。 */
    public static boolean isMagStrengthAbnormal(float uT) {
        return uT > 0f && (uT < 20f || uT > 90f);
    }

    public static boolean isDue(boolean seen, long lastPromptMs, long nowMs) {
        if (!seen) return true;
        if (lastPromptMs <= 0L) return true;
        if (nowMs < lastPromptMs) return false;
        return nowMs - lastPromptMs >= CALIB_INTERVAL_MS;
    }

    // ---------- 入口 ----------

    /** 进入应用时调用：首次或距上次提示超过 7 天，且本机有罗盘硬件时弹出。 */
    public static void showIfNeeded(Activity activity) {
        if (activity == null || activity.isFinishing() || activity.isDestroyed()) return;
        SensorManager sm = (SensorManager) activity.getSystemService(Context.SENSOR_SERVICE);
        if (sm == null || !hasCompassSensor(sm)) return;
        SharedPreferences sp = activity.getSharedPreferences(PREF, Context.MODE_PRIVATE);
        boolean seen = sp.getBoolean(KEY_SEEN, false);
        long last = sp.getLong(KEY_LAST, 0L);
        if (!isDue(seen, last, System.currentTimeMillis())) return;
        show(activity, "startup");
    }

    public static void show(Activity activity, String reason) {
        if (activity == null || activity.isFinishing() || activity.isDestroyed()) return;
        new Session(activity, reason).open();
    }

    private static boolean hasCompassSensor(SensorManager sm) {
        return sm.getDefaultSensor(Sensor.TYPE_MAGNETIC_FIELD) != null
                || sm.getDefaultSensor(Sensor.TYPE_ROTATION_VECTOR) != null;
    }

    // ---------- 对话框会话 ----------
    private static final class Session implements SensorEventListener {
        private final Activity activity;
        private final String reason;
        private final SensorManager sm;
        private final Sensor magSensor;
        private final Sensor rotSensor;
        private final Handler ui = new Handler(Looper.getMainLooper());
        private final boolean hasMag;
        private final boolean hasRot;
        private AlertDialog dialog;
        private TextView statusView;
        private ProgressBar progressBar;
        private int magAccuracy = -1;
        private int rotAccuracy = -1;
        private float magStrength = -1f;
        private long shownAt;
        private int lastLoggedAccuracy = -99;
        private final Runnable tick = new Runnable() {
            @Override public void run() {
                refresh();
                if (dialog != null && dialog.isShowing()) ui.postDelayed(this, 400L);
            }
        };

        Session(Activity activity, String reason) {
            this.activity = activity;
            this.reason = reason == null ? "" : reason;
            this.sm = (SensorManager) activity.getSystemService(Context.SENSOR_SERVICE);
            Sensor m = sm == null ? null : sm.getDefaultSensor(Sensor.TYPE_MAGNETIC_FIELD);
            Sensor r = sm == null ? null : sm.getDefaultSensor(Sensor.TYPE_ROTATION_VECTOR);
            this.magSensor = m;
            this.rotSensor = r;
            this.hasMag = m != null;
            this.hasRot = r != null;
        }

        void open() {
            // 先注册监听，尽量让第一帧就显示真实精度
            if (sm != null) {
                try {
                    if (magSensor != null) sm.registerListener(this, magSensor, SensorManager.SENSOR_DELAY_UI);
                    if (rotSensor != null) sm.registerListener(this, rotSensor, SensorManager.SENSOR_DELAY_UI);
                } catch (Throwable ignored) { }
            }
            shownAt = System.currentTimeMillis();
            RawLogger.write(activity, "EVENT", "CALIB_SHOW|reason=" + reason
                    + "|mag=" + hasMag + "|rot=" + hasRot);

            int pad = (int) (16 * activity.getResources().getDisplayMetrics().density);
            LinearLayout box = new LinearLayout(activity);
            box.setOrientation(LinearLayout.VERTICAL);
            box.setPadding(pad, pad / 2, pad, pad / 2);

            statusView = new TextView(activity);
            statusView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
            statusView.setTextColor(Color.parseColor("#212121"));
            statusView.setLineSpacing(0f, 1.15f);
            statusView.setText(buildStatus());
            box.addView(statusView);

            progressBar = new ProgressBar(activity, null, android.R.attr.progressBarStyleHorizontal);
            progressBar.setMax(100);
            progressBar.setVisibility(hasMag || hasRot ? View.VISIBLE : View.GONE);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
            lp.topMargin = pad / 2;
            box.addView(progressBar, lp);

            ScrollView sv = new ScrollView(activity);
            sv.addView(box);
            dialog = new AlertDialog.Builder(activity)
                    .setTitle("传感器校准")
                    .setView(sv)
                    .setPositiveButton("完成", new DialogInterface.OnClickListener() {
                        @Override public void onClick(DialogInterface d, int which) { finish("done"); }
                    })
                    .setNegativeButton("稍后", new DialogInterface.OnClickListener() {
                        @Override public void onClick(DialogInterface d, int which) { finish("later"); }
                    })
                    .create();
            dialog.setOnDismissListener(new DialogInterface.OnDismissListener() {
                @Override public void onDismiss(DialogInterface d) { cleanup(); }
            });
            dialog.show();
            ui.postDelayed(tick, 150L);
            refresh();
        }

        @Override public void onSensorChanged(SensorEvent event) {
            int type = event.sensor.getType();
            if (type == Sensor.TYPE_MAGNETIC_FIELD) {
                magAccuracy = event.accuracy;
                if (event.values != null && event.values.length >= 3) {
                    float x = event.values[0], y = event.values[1], z = event.values[2];
                    magStrength = (float) Math.sqrt(x * x + y * y + z * z);
                }
            } else if (type == Sensor.TYPE_ROTATION_VECTOR) {
                rotAccuracy = event.accuracy;
            }
        }

        @Override public void onAccuracyChanged(Sensor sensor, int accuracy) {
            if (sensor == null) return;
            if (sensor.getType() == Sensor.TYPE_MAGNETIC_FIELD) magAccuracy = accuracy;
            else if (sensor.getType() == Sensor.TYPE_ROTATION_VECTOR) rotAccuracy = accuracy;
        }

        private int accuracy() {
            return combineAccuracy(magAccuracy, rotAccuracy);
        }

        private void refresh() {
            if (statusView == null || progressBar == null) return;
            int acc = accuracy();
            progressBar.setProgress(progressOf(acc));
            statusView.setText(buildStatus());
            if (acc != lastLoggedAccuracy && acc >= 0) {
                lastLoggedAccuracy = acc;
                RawLogger.write(activity, "EVENT", "CALIB_ACC|accuracy=" + acc
                        + "|mag=" + magAccuracy + "|rot=" + rotAccuracy
                        + "|magStrength=" + String.format(Locale.US, "%.1f", magStrength));
            }
        }

        private String buildStatus() {
            StringBuilder sb = new StringBuilder();
            sb.append("【自动校准（无需操作）】\n");
            sb.append("· 位置：开始记录后首次定位自动完成\n");
            sb.append("· 海拔：气压计 / GNSS 自动基准\n");
            sb.append("· 加速度 / 陀螺：系统自动零偏\n\n");
            sb.append("【罗盘（需人工确认）】\n");
            if (!hasMag && !hasRot) {
                sb.append("本机没有磁力计 / 旋转矢量，蓝色箭头将按移动方向显示，无需校准。\n");
                return sb.toString();
            }
            int acc = accuracy();
            sb.append("当前精度：").append(accuracyLabel(acc));
            if (acc >= 0) sb.append("（").append(accuracyHint(acc)).append("）");
            sb.append('\n');
            if (hasMag && magStrength > 0f) {
                sb.append(String.format(Locale.US, "磁场强度：%.1f µT", magStrength));
                if (isMagStrengthAbnormal(magStrength)) {
                    sb.append("（偏强 / 偏弱，可能受金属或磁吸壳干扰）");
                } else {
                    sb.append("（正常）");
                }
                sb.append('\n');
            }
            if (isUsable(acc)) {
                sb.append("罗盘已可用；如果仍觉得箭头方向不准，可继续缓慢画 8 字再点「完成」。\n");
            } else {
                sb.append("请手持手机，在空中缓慢画 8 字，或绕三个轴慢慢转动，直到精度升到「中等」以上。\n");
            }
            sb.append("说明：罗盘校准由系统根据转动自动完成，本应用只负责检测并引导。");
            return sb.toString();
        }

        private void finish(String how) {
            SharedPreferences sp = activity.getSharedPreferences(PREF, Context.MODE_PRIVATE);
            int acc = accuracy();
            long now = System.currentTimeMillis();
            sp.edit()
                    .putBoolean(KEY_SEEN, true)
                    .putLong(KEY_LAST, now)
                    .putBoolean(KEY_OK, isUsable(acc))
                    .apply();
            RawLogger.write(activity, "EVENT", "CALIB_DONE|how=" + how + "|accuracy=" + acc
                    + "|usable=" + isUsable(acc) + "|elapsedMs=" + (now - shownAt));
            if (dialog != null) dialog.dismiss();
        }

        private void cleanup() {
            ui.removeCallbacks(tick);
            if (sm != null) {
                try { sm.unregisterListener(this); } catch (Throwable ignored) { }
            }
            if (dialog != null) {
                RawLogger.write(activity, "EVENT", "CALIB_CLOSE|accuracy=" + accuracy()
                        + "|elapsedMs=" + (System.currentTimeMillis() - shownAt));
                dialog = null;
            }
            statusView = null;
            progressBar = null;
        }
    }
}
