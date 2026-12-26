package com.gpshp.tracker;

import android.annotation.SuppressLint;
import android.app.Activity;
import android.bluetooth.BluetoothAdapter;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.location.LocationManager;
import android.os.BatteryManager;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.PowerManager;
import android.util.DisplayMetrics;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.WindowManager;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

/**
 * v1.9.5 实验性功能 · 插件系统「调试工具」——底层全部采集信息的 Activity 可移动窗口。
 *
 * - 由内置 JSON 插件 debug_tool（type = "debug"）声明并由主界面打开；exported=false，外部无法启动；
 * - 只在本应用内以 Dialog 风格的浮动 Activity 显示，不需要系统悬浮窗权限；
 * - 按住标题栏可拖动窗口（位置保存在 gpshp_state 的 debug_win_x / debug_win_y），× 关闭；
 * - 实时显示：GNSS（坐标/海拔/精度/速度/航向/卫星/气压）、记录与运动指标、心率设备、
 *   全部传感器原始最新值 + SensorHub 摘要、系统状态与权限、插件状态、原样日志末尾；
 * - 记录中读取 TrackService 进程内快照与它的 SensorHub；未记录时启动独立预览 SensorHub；
 * - 插件系统（或实验性功能总开关）关闭时立即关闭窗口。
 */
public class DebugToolActivity extends Activity {
    public static final String EXTRA_TITLE = "debug_title";
    public static final String EXTRA_REFRESH_MS = "debug_refresh_ms";
    public static final String EXTRA_PLUGIN_ID = "debug_plugin_id";

    private static final String PREF = "gpshp_state";
    private static final String KEY_WIN_X = "debug_win_x";
    private static final String KEY_WIN_Y = "debug_win_y";
    private static final long LOG_REFRESH_EVERY_TICKS = 3;

    private final Handler handler = new Handler(Looper.getMainLooper());
    private TextView tvTitle, tvContent;
    private SensorHub localSensors;
    private String pluginTitle = "调试工具";
    private String pluginId = JsonPlugin.BUILTIN_ID;
    private int refreshMs = JsonPlugin.DEFAULT_REFRESH_MS;
    private String logTail = "";
    private String lastReport = "";
    private int tickCount = 0;

    private final Runnable tick = new Runnable() {
        @Override public void run() {
            if (isFinishing() || isDestroyed()) return;
            if (!PluginTrust.isSystemEnabled(DebugToolActivity.this)) {
                Toast.makeText(DebugToolActivity.this, "插件系统已关闭，调试工具停止运行",
                        Toast.LENGTH_SHORT).show();
                finish();
                return;
            }
            if (!JsonPlugin.isEnabled(DebugToolActivity.this, pluginId)) {
                Toast.makeText(DebugToolActivity.this, "「" + pluginTitle + "」已停用，窗口已关闭",
                        Toast.LENGTH_SHORT).show();
                finish();
                return;
            }
            refreshOnce();
            handler.postDelayed(this, Math.max(JsonPlugin.MIN_REFRESH_MS, refreshMs));
        }
    };

    @Override protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        if (!PluginTrust.isSystemEnabled(this)) {
            finish();
            return;
        }
        readExtras(getIntent());
        if (!JsonPlugin.isEnabled(this, pluginId)) {
            finish();
            return;
        }
        setupWindow();
        buildUi();
        mainHandlerPostTickNow();
        startPreviewSensorsIfNeeded();
    }

    private void mainHandlerPostTickNow() {
        handler.removeCallbacks(tick);
        handler.post(tick);
    }

    private void readExtras(Intent it) {
        if (it == null) return;
        String t = it.getStringExtra(EXTRA_TITLE);
        if (t != null && !t.trim().isEmpty()) pluginTitle = t.trim();
        String id = it.getStringExtra(EXTRA_PLUGIN_ID);
        if (id != null && !id.trim().isEmpty()) pluginId = id.trim();
        int ms = it.getIntExtra(EXTRA_REFRESH_MS, JsonPlugin.DEFAULT_REFRESH_MS);
        refreshMs = Math.max(JsonPlugin.MIN_REFRESH_MS, Math.min(JsonPlugin.MAX_REFRESH_MS, ms));
    }

    private int dp(float v) {
        return Math.round(TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v,
                getResources().getDisplayMetrics()));
    }

    private void setupWindow() {
        DisplayMetrics dm = getResources().getDisplayMetrics();
        int w = Math.min(dp(332), (int) (dm.widthPixels * 0.94f));
        int h = Math.min(dp(540), (int) (dm.heightPixels * 0.78f));
        SharedPreferences sp = getSharedPreferences(PREF, MODE_PRIVATE);
        int x = sp.getInt(KEY_WIN_X, dp(12));
        int y = sp.getInt(KEY_WIN_Y, dp(72));
        x = Math.max(0, Math.min(Math.max(0, dm.widthPixels - w), x));
        y = Math.max(0, Math.min(Math.max(0, dm.heightPixels - h), y));
        WindowManager.LayoutParams lp = getWindow().getAttributes();
        lp.gravity = Gravity.TOP | Gravity.START;
        lp.width = w;
        lp.height = h;
        lp.x = x;
        lp.y = y;
        getWindow().setAttributes(lp);
    }

    private TextView label(String text, float sp, int color, boolean bold) {
        TextView v = new TextView(this);
        v.setText(text);
        v.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp);
        v.setTextColor(color);
        if (bold) v.setTypeface(null, android.graphics.Typeface.BOLD);
        return v;
    }

    private void buildUi() {
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundResource(R.drawable.debug_window_bg);
        root.setElevation(dp(8));

        LinearLayout header = new LinearLayout(this);
        header.setOrientation(LinearLayout.HORIZONTAL);
        header.setGravity(Gravity.CENTER_VERTICAL);
        header.setPadding(dp(10), dp(8), dp(8), dp(8));

        TextView handle = label("⠿", 15, Color.parseColor("#FFB3B8"), false);
        handle.setPadding(0, 0, dp(6), 0);
        header.addView(handle, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT));

        tvTitle = label(pluginTitle + " · BETA", 13, Color.WHITE, true);
        tvTitle.setSingleLine(true);
        tvTitle.setEllipsize(android.text.TextUtils.TruncateAt.END);
        header.addView(tvTitle, new LinearLayout.LayoutParams(0,
                LinearLayout.LayoutParams.WRAP_CONTENT, 1f));

        TextView close = label("×", 20, Color.parseColor("#FFCDD2"), false);
        close.setPadding(dp(12), 0, dp(6), dp(2));
        close.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { finish(); }
        });
        header.addView(close, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT));

        attachDrag(header);
        root.addView(header, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));

        ScrollView sv = new ScrollView(this);
        sv.setFillViewport(false);
        sv.setVerticalScrollBarEnabled(true);
        tvContent = new TextView(this);
        tvContent.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10);
        tvContent.setTypeface(android.graphics.Typeface.MONOSPACE);
        tvContent.setTextColor(Color.parseColor("#E0F2F1"));
        tvContent.setLineSpacing(dp(1), 1.08f);
        tvContent.setPadding(dp(10), dp(2), dp(10), dp(10));
        tvContent.setTextIsSelectable(true);
        sv.addView(tvContent, new ScrollView.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));
        root.addView(sv, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f));

        setContentView(root);
    }

    /** 按住标题栏拖动整个 Activity 窗口，限制在屏幕范围内并保存位置。 */
    @SuppressLint("ClickableViewAccessibility")
    private void attachDrag(View handle) {
        handle.setOnTouchListener(new View.OnTouchListener() {
            private int startX, startY;
            private float downRawX, downRawY;
            private boolean dragging;

            @Override public boolean onTouch(View v, MotionEvent ev) {
                WindowManager.LayoutParams lp = getWindow().getAttributes();
                switch (ev.getActionMasked()) {
                    case MotionEvent.ACTION_DOWN:
                        startX = lp.x;
                        startY = lp.y;
                        downRawX = ev.getRawX();
                        downRawY = ev.getRawY();
                        dragging = true;
                        return true;
                    case MotionEvent.ACTION_MOVE: {
                        if (!dragging) return false;
                        DisplayMetrics dm = getResources().getDisplayMetrics();
                        int nx = startX + (int) (ev.getRawX() - downRawX);
                        int ny = startY + (int) (ev.getRawY() - downRawY);
                        int maxX = Math.max(0, dm.widthPixels - lp.width);
                        int maxY = Math.max(0, dm.heightPixels - lp.height);
                        lp.x = Math.max(0, Math.min(maxX, nx));
                        lp.y = Math.max(0, Math.min(maxY, ny));
                        getWindow().setAttributes(lp);
                        return true;
                    }
                    case MotionEvent.ACTION_UP:
                    case MotionEvent.ACTION_CANCEL:
                        if (dragging) {
                            dragging = false;
                            getSharedPreferences(PREF, MODE_PRIVATE).edit()
                                    .putInt(KEY_WIN_X, lp.x)
                                    .putInt(KEY_WIN_Y, lp.y)
                                    .apply();
                        }
                        return true;
                    default:
                        return false;
                }
            }
        });
    }

    private void startPreviewSensorsIfNeeded() {
        if (TrackService.sSensors != null) return;
        try {
            localSensors = new SensorHub();
            int hz = getSharedPreferences(PREF, MODE_PRIVATE)
                    .getInt("sensor_rate_hz", SensorHub.RATE_1HZ);
            localSensors.setRateHz(hz);
            localSensors.start(this, null);
        } catch (Throwable t) {
            localSensors = null;
            RawLogger.error(this, "DEBUG_PREVIEW_SENSORS_FAILED", t);
        }
    }

    private void refreshOnce() {
        long now = System.currentTimeMillis();
        if (tickCount == 0 || tickCount % LOG_REFRESH_EVERY_TICKS == 0) {
            refreshLogTail();
        }
        tickCount++;
        DebugReport.Data d = collect(now);
        String text = DebugReport.build(d);
        if (!text.equals(lastReport)) {
            lastReport = text;
            tvContent.setText(text);
        }
    }

    private void refreshLogTail() {
        try {
            String recent = RawLogger.readRecent(this, 4096);
            logTail = DebugReport.tailLines(recent, 10, 150);
        } catch (Throwable ignored) {
            logTail = "";
        }
    }

    private String permText(String perm) {
        try {
            return checkSelfPermission(perm) == PackageManager.PERMISSION_GRANTED ? "已授予" : "未授予";
        } catch (Throwable t) {
            return "未知";
        }
    }

    private String appVersionText() {
        try {
            PackageManager pm = getPackageManager();
            PackageInfo pi = pm.getPackageInfo(getPackageName(), 0);
            long code = Build.VERSION.SDK_INT >= 28 ? pi.getLongVersionCode() : pi.versionCode;
            return pi.versionName + " (" + code + ")";
        } catch (Throwable t) {
            return "—";
        }
    }

    private DebugReport.Data collect(long now) {
        DebugReport.Data d = new DebugReport.Data();
        d.nowMs = now;
        d.windowRefreshMs = refreshMs;
        d.appVersion = appVersionText();
        d.deviceInfo = "Android " + Build.VERSION.RELEASE + " (API " + Build.VERSION.SDK_INT + ") · "
                + Build.MANUFACTURER + " " + Build.MODEL;

        // ---------- GNSS（记录服务进程内快照；未记录时回退上次缓存） ----------
        d.hasFix = TrackService.sHasFix;
        if (TrackService.sHasFix) {
            d.lat = TrackService.sLat;
            d.lon = TrackService.sLon;
            d.alt = TrackService.sAlt;
            d.elevGain = TrackService.sElevGain;
            d.accuracy = TrackService.sAcc;
            d.speed = TrackService.sSpeed;
            d.bearing = TrackService.sBearing;
            d.pressure = TrackService.sPressure;
            d.provider = TrackService.sProvider;
            d.constellation = TrackService.sConstellation;
            d.gpsSats = TrackService.sGpsSats;
            d.beidouSats = TrackService.sBeidouSats;
            d.glonassSats = TrackService.sGlonassSats;
            d.galileoSats = TrackService.sGalileoSats;
            d.altSource = TrackService.sAltSource;
            d.fixAgeMs = TrackService.sFixWallMs > 0 ? Math.max(0, now - TrackService.sFixWallMs) : -1;
            d.fixCached = !TrackService.sRunning;
        } else {
            try {
                SharedPreferences sp = getSharedPreferences(PREF, MODE_PRIVATE);
                double lat = parseDouble(sp.getString("last_fix_lat", ""));
                double lon = parseDouble(sp.getString("last_fix_lon", ""));
                if (TileMapView.isValidGeo(lat, lon)) {
                    d.hasFix = true;
                    d.fixCached = true;
                    d.lat = lat;
                    d.lon = lon;
                    d.fixAgeMs = -1;
                }
            } catch (Throwable ignored) { }
        }

        // ---------- 记录 / 运动 ----------
        d.running = TrackService.sRunning;
        d.paused = TrackService.sPaused;
        d.autoPaused = TrackService.sAutoPaused;
        d.workout = TrackService.sWorkoutType;
        d.fileName = TrackService.sFileName;
        d.points = TrackService.sPoints;
        d.distM = TrackService.sDistM;
        d.movingS = TrackService.sMovingS;
        d.kcal = TrackService.sKcal;
        d.hr = TrackService.sHr;
        d.avgHr = TrackService.sAvgHr;
        d.maxHr = TrackService.sMaxHr;
        d.steps = TrackService.sSteps;
        d.stepSource = TrackService.sStepSource;
        d.cadence = TrackService.sCadence;
        d.avgCadence = TrackService.sAvgCadence;
        d.lapCount = TrackService.sLapCount;
        d.jumps = TrackService.sJumps;
        d.hrState = TrackService.sHrState;
        d.hrDevice = TrackService.sHrDevice;
        d.hrRssi = TrackService.sHrRssi;

        // ---------- 传感器 ----------
        SensorHub hub = TrackService.sSensors != null ? TrackService.sSensors : localSensors;
        d.serviceSensors = TrackService.sSensors != null;
        if (hub != null) {
            try {
                d.sensorStatus = hub.statusText();
                d.sensorValues = hub.latestSnapshot();
                d.sensorNames = hub.latestNameSnapshot();
            } catch (Throwable ignored) { }
        } else {
            d.sensorStatus = "传感器未启动（缺少传感器权限或系统无传感器服务）";
        }

        // ---------- 系统 / 权限 ----------
        try {
            BatteryManager bm = (BatteryManager) getSystemService(Context.BATTERY_SERVICE);
            if (bm != null) {
                d.batteryPct = bm.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY);
                d.charging = bm.isCharging();
            }
        } catch (Throwable ignored) { }
        try {
            LocationManager lm = (LocationManager) getSystemService(Context.LOCATION_SERVICE);
            d.gpsEnabled = lm != null && lm.isProviderEnabled(LocationManager.GPS_PROVIDER);
        } catch (Throwable ignored) { }
        try {
            BluetoothAdapter ba = BluetoothAdapter.getDefaultAdapter();
            d.bluetooth = ba == null ? "无蓝牙" : (ba.isEnabled() ? "开" : "关");
        } catch (Throwable t) {
            d.bluetooth = "无权限/未知";
        }
        try {
            PowerManager pm = (PowerManager) getSystemService(Context.POWER_SERVICE);
            d.screenOn = pm == null || pm.isInteractive();
        } catch (Throwable ignored) { }
        d.permissions = "精确定位 " + permText(android.Manifest.permission.ACCESS_FINE_LOCATION)
                + " · 后台定位 " + permText(android.Manifest.permission.ACCESS_BACKGROUND_LOCATION)
                + " · 通知 " + permText(android.Manifest.permission.POST_NOTIFICATIONS)
                + " · 活动识别 " + permText(android.Manifest.permission.ACTIVITY_RECOGNITION)
                + " · 身体传感器 " + permText(android.Manifest.permission.BODY_SENSORS);
        try {
            d.storage = TrackStore.locationDescription(this);
        } catch (Throwable ignored) { }

        // ---------- 实验性 / 插件 ----------
        d.experimentalOn = Experimental.masterEnabled(this);
        d.pluginSystemOn = PluginTrust.isSystemEnabled(this);
        d.pluginGrants = PluginTrust.count(this);
        d.jsonPlugins = JsonPlugin.installedCount(this);
        d.logTail = logTail;

        // pluginId 预留：调试窗口只显示宿主数据，不解释外部输入
        if (pluginId == null) pluginId = JsonPlugin.BUILTIN_ID;
        return d;
    }

    private static double parseDouble(String s) {
        try {
            if (s == null || s.trim().isEmpty()) return Double.NaN;
            return Double.parseDouble(s.trim());
        } catch (Throwable t) {
            return Double.NaN;
        }
    }

    @Override protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        readExtras(intent);
        if (tvTitle != null) tvTitle.setText(pluginTitle + " · BETA");
    }

    @Override protected void onResume() {
        super.onResume();
        if (!PluginTrust.isSystemEnabled(this) || !JsonPlugin.isEnabled(this, pluginId)) {
            finish();
            return;
        }
        handler.removeCallbacks(tick);
        handler.post(tick);
    }

    @Override protected void onPause() {
        handler.removeCallbacks(tick);
        super.onPause();
    }

    @Override protected void onDestroy() {
        handler.removeCallbacksAndMessages(null);
        if (localSensors != null) {
            try { localSensors.stop(); } catch (Throwable ignored) { }
            localSensors = null;
        }
        super.onDestroy();
    }
}
