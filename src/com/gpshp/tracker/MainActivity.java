package com.gpshp.tracker;

import android.Manifest;
import android.app.Activity;
import android.app.ActivityManager;
import android.app.AlertDialog;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.DialogInterface;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.Typeface;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Environment;
import android.provider.Settings;
import android.text.SpannableStringBuilder;
import android.text.Spanned;
import android.text.TextUtils;
import android.text.style.ForegroundColorSpan;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowInsets;
import android.widget.ArrayAdapter;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.RadioButton;
import android.widget.RadioGroup;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;

public class MainActivity extends Activity {
    private static final String PREF = "gpshp_state";
    private static final int MATCH_PARENT = ViewGroup.LayoutParams.MATCH_PARENT;
    private static final int WRAP_CONTENT = ViewGroup.LayoutParams.WRAP_CONTENT;
    private static final int REQ_PERMISSIONS = 101;
    private static final int REQ_SAF_TREE = 102;
    private static final int REQ_BG_LOCATION = 103;
    private static final int REQ_BLE_PERMS = 104;
    private static final int REQ_GPX_IMPORT = 105;
    private static final int REQ_RESTORE_ZIP = 106;
    private static final int REQ_NEARBY_PERMS = 107;
    private static final int REQ_JSON_PLUGIN = 108;
    /** 桌面长按图标快捷方式「开始记录」的启动 action。 */
    public static final String ACTION_START_RECORD = "com.gpshp.tracker.action.START_RECORD";
    /** v1.9.15 扩展插件终端 dl 命令加载存档广播（仅本应用内）。 */
    public static final String ACTION_LOAD_ARCHIVE = "com.gpshp.tracker.action.LOAD_ARCHIVE";

    private TileMapView mapView;
    private Button btnRecord, btnSave, btnContinue, btnPause, btnReplay, btnMapMode, btnWorkout, btnLap;
    private TextView tvStats, tvStatus, tvTitleAccount;
    // v1.9.0 面向大众：主题 / 简单模式引用
    private LinearLayout rootLayout, headerLayout, panelLayout;
    private LinearLayout rowAdvancedAccount, rowAdvancedTools;
    private final ArrayList<Button> allButtons = new ArrayList<>();
    private final ArrayList<LinearLayout> allRows = new ArrayList<>();
    // v1.9.1 实验性功能：主界面入口与底部浮层面板
    private FrameLayout rootHost;
    private LinearLayout rowExperimental;
    private Button btnExperimental;
    private ViewGroup nearbyPanel;
    private TextView tvNearbyIntro, tvNearbyMy, tvNearbyStatus, tvNearbyTitle, tvNearbyPeers;
    private Button btnNearbyToggle, btnNearbyRadius;
    // v1.9.3 实验性功能 · 插件系统（默认关闭；关闭时网关组件禁用，API 完全不可用）
    private Button btnPluginToggle, btnPluginManage, btnPluginJson;
    private TextView tvPluginState, tvBetaDir;
    // v1.9.11 额外内容扩展（DEX）：双层批准开关 + 管理入口
    private Button btnExtPlugin, btnExtExec, btnExtManage;
    private TextView tvExtState;
    private Button btnRulesToggle;
    private TextView tvRulesState;
    // v1.9.16 BETA · 360° 卫星雷达与 Intent 自动化出口
    private Button btnSkyToggle, btnSkyOpen, btnAutoToggle;
    private TextView tvSkyState, tvAutoState;
    // v1.9.4 插件系统 · JSON 声明式插件（内置「调试工具」默认安装，插件系统关闭时不启用）
    private View debugOverlay;
    private TextView tvDebugOverlayContent;
    private JsonPlugin.Plugin debugOverlayPlugin;
    private boolean debugOverlayShowing = false;
    private final android.os.Handler debugOverlayHandler = new android.os.Handler();
    private final Runnable debugOverlayTick = new Runnable() {
        @Override public void run() {
            if (!debugOverlayShowing) return;
            try {
                updateDebugOverlayText();
            } catch (Throwable t) {
                RawLogger.error(MainActivity.this, "DEBUG_OVERLAY_TICK", t);
            }
            if (debugOverlayShowing) {
                int ms = debugOverlayPlugin == null
                        ? JsonPlugin.DEFAULT_REFRESH_MS : debugOverlayPlugin.refreshMs;
                debugOverlayHandler.postDelayed(this, ms);
            }
        }
    };
    // 调试快照所需的最近定位 / 卫星 / 周围设备数（仅本机内存，不落盘）
    private boolean debugHasFix = false;
    private double debugLat = 0, debugLon = 0;
    private float debugAccuracy = 0, debugSpeed = 0;
    private int debugGpsSats = 0, debugBeidouSats = 0;
    private int nearbyPeerCount = 0;
    /** v1.9.8 供受控面板 Activity 读取当前周围广播状态（面板与主界面不同进程内同进程）。 */
    static volatile boolean sNearbyBroadcasting = false;
    static volatile int sNearbyPeers = 0;
    private NearbyRadio nearbyRadio;
    private boolean nearbyBroadcasting = false;
    private boolean nearbyPanelShowing = false;
    private int nearbyRadiusM = NearbyRadio.DEFAULT_RADIUS_M;
    /** 权限回调后的动作：0=无 1=打开实验面板 2=开启广播。 */
    private int pendingNearbyAction = 0;
    private byte[] lastNearbySentPayload;
    private long lastNearbySentAtMs = 0L;
    private final android.os.Handler nearbyHandler = new android.os.Handler();
    private final Runnable nearbyTick = new Runnable() {
        @Override public void run() {
            try {
                updateNearbyTick();
            } catch (Throwable t) {
                RawLogger.error(MainActivity.this, "NEARBY_TICK", t);
            }
            if (nearbyPanelShowing) nearbyHandler.postDelayed(this, 1000);
        }
    };
    // v1.9.0 定位异常提示：长时间收不到定位时更新地图提示
    private long lastLocationWall = 0L;
    private long trackStartWall = 0L;
    private final android.os.Handler gpsWatchHandler = new android.os.Handler();
    private final Runnable gpsWatchTick = new Runnable() {
        @Override public void run() {
            try {
                if (tracking && !paused && mapView != null) {
                    long now = System.currentTimeMillis();
                    long base = lastLocationWall > 0 ? lastLocationWall : trackStartWall;
                    if (base > 0 && now - base >= 20000L) {
                        mapView.setLocatingHint("已 " + ((now - base) / 1000)
                                + " 秒未收到定位信号，请到开阔处或查看「定位诊断」");
                    }
                }
            } catch (Throwable ignored) { }
            gpsWatchHandler.postDelayed(this, 5000);
        }
    };
    private boolean paused = false;
    private boolean replaying = false;
    private float replayPos = 0f;
    private final android.os.Handler replayHandler = new android.os.Handler();
    private final android.os.Handler precacheHandler = new android.os.Handler();
    private final android.os.Handler autoTileHandler = new android.os.Handler();
    private double lastTileLat = Double.NaN, lastTileLon = Double.NaN;
    private int lastTileZoom = -1;
    private long lastAutoTileMs = 0L;
    private final Runnable autoTileTick = new Runnable() {
        @Override public void run() {
            try { autoTileCheck(); } catch (Throwable t) { RawLogger.error(MainActivity.this, "AUTO_TILE", t); }
            autoTileHandler.postDelayed(this, 900);
        }
    };
    private final Runnable replayTick = new Runnable() {
        @Override public void run() {
            if (!replaying) return;
            replayPos += 0.02f;
            if (replayPos >= 1f) {
                replayPos = 1f;
                mapView.setReplayFraction(1f);
                stopReplay();
                return;
            }
            mapView.setReplayFraction(replayPos);
            replayHandler.postDelayed(this, 60);
        }
    };
    private final Runnable precacheTick = new Runnable() {
        @Override public void run() {
            if (TileMapView.isPrecaching()) {
                tvStatus.setText("预缓存" + TileMapView.mapModeName() + "：" + TileMapView.precacheProgress());
                precacheHandler.postDelayed(this, 800);
            } else {
                tvStatus.setText("预缓存完成：本地瓦片 " + TileMapView.cachedTileCount()
                        + " 块 · " + String.format(java.util.Locale.US, "%.1f MB", TileMapView.tileCacheBytes() / 1024.0 / 1024.0));
                Toast.makeText(MainActivity.this, "当前区域" + TileMapView.mapModeName() + "已缓存，离线导出活动图会带底图", Toast.LENGTH_LONG).show();
            }
        }
    };

    private GpshpData loadedData = new GpshpData();
    private String currentFileName = "";
    private boolean tracking = false;
    private float lastBearing = 0f;
    private double lastAlt = 0, lastElevGain = 0;
    private int lastSteps = 0;
    private String lastStepSource = "SENSOR";
    private String lastAltSource = "GNSS";
    // v1.7.0 运动模式实时指标（由服务广播提供，避免界面每次重算整条轨迹）
    private double lastDistM = -1;
    private double lastKcal = 0;
    private int lastHr = 0, lastAvgHr = 0, lastMaxHr = 0, lastCadence = 0, lastAvgCadence = 0;
    private int lastLapCount = 0;
    private boolean lastAutoPaused = false;
    private int lastJumps = -1;
    private long lastMovingS = -1;
    // v1.7.0 BLE 心率设备扫描绑定
    private BleHrClient scanClient;
    private AlertDialog scanDialog;
    private boolean pendingBleScan = false;
    private TextView pendingHrBindingText;
    private String lastSensorText = "";
    private String lastSensorReport = "";
    private SensorHub previewSensors;
    private AlertDialog sensorDialog;
    private TextView sensorDialogText;
    private final android.os.Handler sensorUiHandler = new android.os.Handler();
    private final Runnable sensorUiTick = new Runnable() {
        @Override public void run() {
            if (sensorDialog != null && sensorDialog.isShowing() && sensorDialogText != null) {
                String text = tracking ? lastSensorText
                        : (previewSensors != null ? previewSensors.statusText() : "");
                if (!text.isEmpty()) sensorDialogText.setText(text + "\n" + sensorHelp());
            }
            sensorUiHandler.postDelayed(this, 1000);
        }
    };

    /** v1.9.15 扩展终端 dl 命令：收到加载存档请求后读 pending 并加载。 */
    private final BroadcastReceiver loadArchiveReceiver = new BroadcastReceiver() {
        @Override public void onReceive(Context context, Intent intent) {
            consumePendingArchive();
        }
    };

    private void consumePendingArchive() {
        try {
            SharedPreferences sp = getSharedPreferences("gpshp_state", MODE_PRIVATE);
            String name = sp.getString("pending_load_archive", "");
            if (name == null || name.isEmpty()) return;
            sp.edit().remove("pending_load_archive").apply();
            if (GpshpHostImpl.validArchiveName(name) && TrackStore.read(this, name) != null) {
                loadRecord(name);
                RawLogger.write(this, "EVENT", "EXT_DL_LOAD|file=" + name);
            } else {
                Toast.makeText(this, "存档不存在：" + name, Toast.LENGTH_LONG).show();
            }
        } catch (Throwable t) {
            RawLogger.error(this, "EXT_DL_LOAD", t);
        }
    }

    private final BroadcastReceiver receiver = new BroadcastReceiver() {
        @Override public void onReceive(Context context, Intent intent) {
            String action = intent.getAction();
            if (TrackService.ACTION_LOCATION.equals(action)) {
                if (replaying) stopReplay();
                paused = false;
                updatePauseButton();
                double lat = intent.getDoubleExtra("lat", 0);
                double lon = intent.getDoubleExtra("lon", 0);
                lastBearing = intent.getFloatExtra("bearing", lastBearing);
                lastLocationWall = System.currentTimeMillis();
                int gps = intent.getIntExtra("gps", 0);
                int bei = intent.getIntExtra("beidou", 0);
                String provider = intent.getStringExtra("provider");
                // v1.9.4 调试工具快照（仅本机内存）
                debugHasFix = TileMapView.isValidGeo(lat, lon);
                if (debugHasFix) {
                    debugLat = lat;
                    debugLon = lon;
                    debugGpsSats = gps;
                    debugBeidouSats = bei;
                    debugAccuracy = intent.getFloatExtra("acc", 0f);
                    debugSpeed = intent.getFloatExtra("speed", 0f);
                }
                int count = intent.getIntExtra("count", -1);
                lastAlt = intent.getDoubleExtra("alt", lastAlt);
                lastElevGain = intent.getDoubleExtra("elevGain", lastElevGain);
                lastSteps = intent.getIntExtra("steps", lastSteps);
                lastStepSource = intent.getStringExtra("stepSource");
                if (lastStepSource == null) lastStepSource = "ESTIMATED";
                lastAltSource = intent.getStringExtra("altSource");
                if (lastAltSource == null) lastAltSource = "GNSS";
                if (count >= 0 && count != loadedData.points.size() + 1) {
                    loadedData.points.clear();
                    mapView.clearTrack();
                }
                TrackPoint p = new TrackPoint(System.currentTimeMillis(), lat, lon,
                        lastAlt, 0, 0, provider, gps > 0 || bei > 0 ? "GPS|BEIDOU" : provider, gps, bei,
                        intent.getDoubleExtra("pressure", 0), lastAltSource);
                p.hr = intent.getIntExtra("hr", 0);
                p.cadence = intent.getIntExtra("cadence", 0);
                loadedData.points.add(p);
                loadedData.steps = lastSteps;
                loadedData.stepSource = lastStepSource == null ? "ESTIMATED" : lastStepSource;
                // 运动模式实时指标
                loadedData.workoutType = Workout.normalizeType(intent.getStringExtra("workoutType"));
                lastDistM = intent.getDoubleExtra("distM", -1);
                if (lastDistM >= 0) {
                    loadedData.movingSeconds = intent.getLongExtra("movingS", loadedData.movingSeconds);
                    lastKcal = intent.getDoubleExtra("kcal", 0);
                    lastHr = p.hr;
                    lastAvgHr = intent.getIntExtra("avgHr", 0);
                    lastMaxHr = intent.getIntExtra("maxHr", 0);
                    lastCadence = p.cadence;
                    lastAvgCadence = intent.getIntExtra("avgCadence", 0);
                    lastLapCount = intent.getIntExtra("lapCount", loadedData.laps.size());
                    lastAutoPaused = intent.getBooleanExtra("autoPaused", false);
                    lastJumps = intent.getIntExtra("jumps", lastJumps < 0 ? 0 : lastJumps);
                    lastMovingS = intent.getLongExtra("movingS", loadedData.movingSeconds);
                    if (lastJumps >= 0) loadedData.jumps = lastJumps;
                    if (lastMovingS >= 0) loadedData.movingSeconds = lastMovingS;
                }
                // 实时把新坐标加入地图轨迹并立即刷新红线，不再等保存/加载后才显示
                mapView.appendPoint(p, lastBearing, true);
                mapView.setSatellites(gps, bei, provider);
                updateStats();
            } else if (TrackService.ACTION_SAVED.equals(action)) {
                String file = intent.getStringExtra(TrackService.EXTRA_FILE);
                String path = intent.getStringExtra(TrackService.EXTRA_PATH);
                String err = intent.getStringExtra(TrackService.EXTRA_ERROR);
                boolean silent = intent.getBooleanExtra(TrackService.EXTRA_SILENT, false);
                if (!TextUtils.isEmpty(err)) {
                    tvStatus.setText("保存失败：" + err);
                    if (!silent) Toast.makeText(MainActivity.this, "保存失败：" + err, Toast.LENGTH_LONG).show();
                } else if (!TextUtils.isEmpty(file)) {
                    currentFileName = file;
                    // 从已保存文件读取，避免广播携带大字符串触发 TransactionTooLargeException
                    try {
                        String content = TrackStore.read(MainActivity.this, file);
                        if (!TextUtils.isEmpty(content)) {
                            GpshpData parsed = GpshpData.parse(content);
                            if (parsed.hasSession()) {
                                loadedData = parsed;
                                // 仍在记录时跟随当前点；已停止时自动缩放显示整条红线
                                // 室内跳绳会话可能没有轨迹点，此时只更新统计不清空底图
                                if (!parsed.points.isEmpty()) mapView.setTrack(loadedData, !tracking);
                            }
                        }
                    } catch (Throwable ignored) { }
                    loadedData.lastSaveTime = GpshpData.nowString();
                    if (!tracking) { resetLiveStats(); updateStats(); }
                    // 点击下载/保存后，右上角显示账户信息与坐标轴位置
                    mapView.setSaveNotice("已保存 " + file);
                    mapView.setSatellites(mapView.gpsCount(), mapView.beidouCount(), "WGS-84");
                    tvStatus.setText("已保存：" + path);
                    if (!silent) Toast.makeText(MainActivity.this, "已保存到 " + file, Toast.LENGTH_SHORT).show();
                }
            } else if (TrackService.ACTION_COMPASS.equals(action)) {
                lastBearing = intent.getFloatExtra("bearing", lastBearing);
                mapView.setBearing(lastBearing);
            } else if (TrackService.ACTION_SENSOR_INFO.equals(action)) {
                lastSensorText = intent.getStringExtra("text");
                lastSensorReport = intent.getStringExtra("report");
                if (lastSensorText == null) lastSensorText = "";
                if (lastSensorReport == null) lastSensorReport = "";
            } else if (TrackService.ACTION_SEGMENT.equals(action)) {
                String saved = intent.getStringExtra(TrackService.EXTRA_FILE);
                stopReplay();
                String keepType = loadedData.workoutType;
                loadedData = new GpshpData();
                SharedPreferences sp = getSharedPreferences(PREF, MODE_PRIVATE);
                loadedData.accountName = sp.getString("account_name", "GPSHP 用户");
                loadedData.accountId = sp.getString("account_id", "");
                loadedData.workoutType = Workout.normalizeType(keepType);
                currentFileName = "";
                resetLiveStats();
                lastSteps = 0;
                paused = false;
                mapView.clearTrack();
                mapView.setAccount(loadedData.accountName, loadedData.accountId);
                mapView.setSaveNotice("已自动分段");
                updatePauseButton();
                updateStats();
                refreshTitleAccount();
                tvStatus.setText("已按天自动分段：上一段已保存为 " + (saved == null || saved.isEmpty() ? ".data" : saved)
                        + "，新的一天开始新轨迹");
            } else if (TrackService.ACTION_STATUS.equals(action)) {
                String msg = intent.getStringExtra("message");
                if (!TextUtils.isEmpty(msg)) tvStatus.setText(msg);
                if (!TextUtils.isEmpty(msg) && msg.contains("电量低")) {
                    Toast.makeText(MainActivity.this, msg, Toast.LENGTH_LONG).show();
                }
                if (intent.hasExtra("paused")) {
                    paused = intent.getBooleanExtra("paused", paused);
                    updatePauseButton();
                }
            } else if (TrackService.ACTION_LAP_DONE.equals(action)) {
                int idx = intent.getIntExtra("index", 0);
                double lapDistM = intent.getDoubleExtra("distM", 0);
                String pace = intent.getStringExtra("pace");
                int lapJumps = intent.getIntExtra("jumps", 0);
                if (Workout.isJump(loadedData.workoutType) || lapJumps > 0) {
                    long lapSec = intent.getLongExtra("durationS", 0);
                    Toast.makeText(MainActivity.this, "第 " + idx + " 圈 · " + lapJumps + " 次"
                            + (lapSec > 0 ? " · 用时 " + Workout.formatHms(lapSec) : ""),
                            Toast.LENGTH_SHORT).show();
                } else {
                    Toast.makeText(MainActivity.this, "第 " + idx + " 圈 · " + Workout.distanceText(lapDistM)
                            + (pace == null ? "" : " · 配速 " + pace), Toast.LENGTH_SHORT).show();
                }
            } else if (TrackService.ACTION_WORKOUT_TICK.equals(action)) {
                // 跳绳等传感器驱动指标（室内无 GNSS 点时也刷新次数 / 用时 / 卡路里 / 心率）
                paused = false;
                updatePauseButton();
                loadedData.workoutType = Workout.normalizeType(intent.getStringExtra("workoutType"));
                lastDistM = intent.getDoubleExtra("distM", 0);
                lastJumps = intent.getIntExtra("jumps", 0);
                lastMovingS = intent.getLongExtra("movingS", 0);
                lastKcal = intent.getDoubleExtra("kcal", 0);
                lastHr = intent.getIntExtra("hr", 0);
                lastAvgHr = intent.getIntExtra("avgHr", 0);
                lastMaxHr = intent.getIntExtra("maxHr", 0);
                lastCadence = intent.getIntExtra("cadence", 0);
                lastAvgCadence = intent.getIntExtra("avgCadence", 0);
                lastLapCount = intent.getIntExtra("lapCount", loadedData.laps.size());
                lastAutoPaused = intent.getBooleanExtra("autoPaused", false);
                if (lastJumps >= 0) loadedData.jumps = lastJumps;
                if (lastMovingS >= 0) loadedData.movingSeconds = lastMovingS;
                updateStats();
            } else if (TrackService.ACTION_HR_INFO.equals(action)) {
                // 绑定的手环/手表连接成功：地图显示黄色箭头（RSSI 距离示意，非方位）；断开则隐藏
                boolean conn = intent.getBooleanExtra("connected", false);
                if (conn) {
                    mapView.setHrCompanion(intent.getStringExtra("name"),
                            intent.getDoubleExtra("distM", -1),
                            intent.getStringExtra("range"));
                } else {
                    mapView.clearHrCompanion();
                }
            }
        }
    };

    @Override protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        RawLogger.init(this);
        SharedPreferences sp = getSharedPreferences(PREF, MODE_PRIVATE);
        sanitizeHrBinding(sp);
        // 老用户升级：已有记录 / 设置时直接标记引导完成，不重复弹新手引导
        if (!sp.getBoolean("onboarding_done", false)
                && (sp.contains("session_id") || sp.contains("last_file") || sp.contains("account_name"))) {
            sp.edit().putBoolean("onboarding_done", true).apply();
        }
        loadedData.accountName = sp.getString("account_name", "GPSHP 用户");
        loadedData.accountId = sp.getString("account_id", "");

        LinearLayout root = new LinearLayout(this);
        rootLayout = root;
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(Color.parseColor("#F5F5F5"));
        // v1.9.18 红米 Note 14 Pro 等曲面屏：左右增加安全边距，避开曲面边缘误触
        final int curveSide = DeviceCompat.isXiaomi() ? dp(12) : 0;
        root.setPadding(dp(10) + curveSide, dp(8), dp(10) + curveSide, dp(8));
        if (Build.VERSION.SDK_INT >= 35) {
            try { getWindow().setDecorFitsSystemWindows(false); } catch (Throwable ignored) { }
        }
        root.setOnApplyWindowInsetsListener(new View.OnApplyWindowInsetsListener() {
            @Override public WindowInsets onApplyWindowInsets(View v, WindowInsets insets) {
                v.setPadding(insets.getSystemWindowInsetLeft() + curveSide,
                        insets.getSystemWindowInsetTop(),
                        insets.getSystemWindowInsetRight() + curveSide,
                        insets.getSystemWindowInsetBottom());
                return insets;
            }
        });
        // v1.9.1 用 FrameLayout 包一层，让「实验性功能」底部面板浮在地图下方而不挤压布局
        FrameLayout host = new FrameLayout(this);
        rootHost = host;
        host.addView(root, new FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT));
        setContentView(host);

        // 顶部标题栏
        LinearLayout header = new LinearLayout(this);
        headerLayout = header;
        header.setBackgroundColor(Color.parseColor("#B71C1C"));
        header.setGravity(Gravity.CENTER_VERTICAL);
        header.setPadding(dp(14), dp(10), dp(10), dp(10));
        TextView title = new TextView(this);
        title.setText("GPSHP 轨迹记录");
        title.setTextColor(Color.WHITE);
        title.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 18);
        title.setTypeface(null, Typeface.BOLD);
        title.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        tvTitleAccount = new TextView(this);
        tvTitleAccount.setTextColor(Color.WHITE);
        tvTitleAccount.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 13);
        header.addView(title);
        header.addView(tvTitleAccount);
        root.addView(header, new LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT));

        // 地图（含右上角账户与坐标轴浮层、红线轨迹），左上角叠加底图模式切换按钮
        TileMapView.setMapMode(getSharedPreferences(PREF, MODE_PRIVATE)
                .getInt("map_mode", TileMapView.MAP_STREET));
        TileMapView.setNightMode(getSharedPreferences(PREF, MODE_PRIVATE)
                .getBoolean("night_mode", false));
        mapView = new TileMapView(this);
        mapView.setAccount(loadedData.accountName, loadedData.accountId);
        FrameLayout mapWrap = new FrameLayout(this);
        mapWrap.addView(mapView, new FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT));
        btnMapMode = new Button(this);
        btnMapMode.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        btnMapMode.setTextColor(Color.WHITE);
        btnMapMode.setBackgroundColor(Color.parseColor("#CC212121"));
        btnMapMode.setPadding(dp(10), dp(3), dp(10), dp(3));
        btnMapMode.setMinHeight(0);
        btnMapMode.setMinimumHeight(0);
        btnMapMode.setMinWidth(0);
        btnMapMode.setMinimumWidth(0);
        btnMapMode.setSingleLine(true);
        btnMapMode.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { toggleMapMode(); }
        });
        FrameLayout.LayoutParams mapBtnLp = new FrameLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT);
        mapBtnLp.gravity = Gravity.TOP | Gravity.START;
        mapBtnLp.setMargins(dp(10), dp(8), 0, 0);
        mapWrap.addView(btnMapMode, mapBtnLp);
        root.addView(mapWrap, new LinearLayout.LayoutParams(MATCH_PARENT, 0, 1f));
        updateMapModeButton();

        // 统计条
        tvStats = new TextView(this);
        tvStats.setBackgroundColor(Color.WHITE);
        tvStats.setTextColor(Color.parseColor("#212121"));
        tvStats.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 14);
        tvStats.setPadding(dp(14), dp(10), dp(14), dp(10));
        root.addView(tvStats, new LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT));

        // 状态与保存路径
        tvStatus = new TextView(this);
        tvStatus.setBackgroundColor(Color.parseColor("#FFF3E0"));
        tvStatus.setTextColor(Color.parseColor("#8D4E00"));
        tvStatus.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 12);
        tvStatus.setSingleLine(true);
        tvStatus.setEllipsize(TextUtils.TruncateAt.END);
        tvStatus.setPadding(dp(14), dp(6), dp(14), dp(6));
        tvStatus.setText("存储位置：" + TrackStore.locationDescription(this));
        root.addView(tvStatus, new LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT));

        // 操作按钮区
        LinearLayout panel = new LinearLayout(this);
        panelLayout = panel;
        panel.setOrientation(LinearLayout.VERTICAL);
        panel.setPadding(dp(10), dp(8), dp(10), dp(10));
        btnWorkout = button("运动模式", false);
        panel.addView(row(new Button[]{
                btnRecord = button("开始记录", true),
                btnWorkout,
                btnSave = button("保存/下载 .data", false)
        }, new float[]{1.15f, 0.95f, 1.2f}));
        panel.addView(row(new Button[]{
                button("历史记录", false),
                btnContinue = button("继续当天记录", false),
                button("红线活动图 PNG", false)
        }, new float[]{1f, 1.1f, 1.2f}));
        rowAdvancedAccount = row(new Button[]{
                button("账户设置", false),
                button("定位权限", false),
                button("存储授权", false)
        }, new float[]{1f, 1f, 1f});
        panel.addView(rowAdvancedAccount);
        rowAdvancedTools = row(new Button[]{
                button("原样日志", false),
                button("定位诊断", false),
                button("传感器", false)
        }, new float[]{1f, 1f, 1f});
        panel.addView(rowAdvancedTools);
        btnPause = button("暂停记录", false);
        btnLap = button("计圈", false);
        Button btnMore = button("更多功能", false);
        btnReplay = button("回放", false);
        panel.addView(row(new Button[]{
                btnPause, btnLap, btnMore, btnReplay
        }, new float[]{1.1f, 0.8f, 1f, 0.8f}));
        // v1.9.1 实验性功能入口：默认隐藏，在「更多功能 → 实验性功能」开启后才出现在功能栏
        btnExperimental = button("实验性功能", false);
        rowExperimental = row(new Button[]{btnExperimental}, new float[]{1f});
        rowExperimental.setVisibility(View.GONE);
        panel.addView(rowExperimental);
        root.addView(panel, new LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT));

        btnRecord.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                if (tracking) {
                    stopService(new Intent(MainActivity.this, TrackService.class)
                            .setAction(TrackService.ACTION_STOP));
                    setTracking(false);
                } else {
                    ensurePermissions();
                    // 「开始记录」= 自由轨迹记录：未加载历史时强制 FREE，避免沿用上次运动类型
                    if (loadedData.points.isEmpty() && !loadedData.hasJumpSession()) {
                        getSharedPreferences(PREF, MODE_PRIVATE).edit()
                                .putString("workout_type", Workout.FREE)
                                .putString("goal_type", Workout.GOAL_NONE)
                                .putBoolean("auto_pause_on", false).apply();
                        loadedData.workoutType = Workout.FREE;
                        loadedData.goalType = Workout.GOAL_NONE;
                        loadedData.goalValue = 0;
                        resetLiveStats();
                    }
                    startTrackingService();
                }
            }
        });
        btnSave.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                if (tracking) {
                    startService(new Intent(MainActivity.this, TrackService.class)
                            .setAction(TrackService.ACTION_SAVE));
                } else {
                    saveLoadedData();
                }
            }
        });
        btnContinue.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                ensurePermissions();
                startTrackingService();
                Toast.makeText(MainActivity.this, "已加载记录，继续记录的新轨迹将追加到同一 .data 文件", Toast.LENGTH_LONG).show();
            }
        });
        btnPause.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                if (!tracking) {
                    Toast.makeText(MainActivity.this, "请先开始记录", Toast.LENGTH_SHORT).show();
                    return;
                }
                boolean toPause = !paused;
                startService(new Intent(MainActivity.this, TrackService.class)
                        .setAction(toPause ? TrackService.ACTION_PAUSE : TrackService.ACTION_RESUME));
                paused = toPause;
                updatePauseButton();
                Toast.makeText(MainActivity.this, toPause ? "已暂停记录（不采点，省电）" : "继续记录",
                        Toast.LENGTH_SHORT).show();
            }
        });
        btnMore.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { showMoreDialog(); }
        });
        btnReplay.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                if (replaying) stopReplay(); else startReplay();
            }
        });
        btnWorkout.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                if (tracking) {
                    Toast.makeText(MainActivity.this, "正在记录中，请先停止记录再开始新的运动", Toast.LENGTH_LONG).show();
                    return;
                }
                if (replaying) stopReplay();
                showWorkoutSetupDialog();
            }
        });
        btnLap.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                if (!tracking) {
                    Toast.makeText(MainActivity.this, "开始运动 / 记录后才能计圈", Toast.LENGTH_SHORT).show();
                    return;
                }
                startService(new Intent(MainActivity.this, TrackService.class)
                        .setAction(TrackService.ACTION_LAP));
            }
        });
        // 其他按钮在 row() 中统一设置监听器（按文字区分）
        setActions(panel);

        IntentFilter filter = new IntentFilter();
        filter.addAction(TrackService.ACTION_LOCATION);
        filter.addAction(TrackService.ACTION_SAVED);
        filter.addAction(TrackService.ACTION_STATUS);
        filter.addAction(TrackService.ACTION_SENSOR_INFO);
        filter.addAction(TrackService.ACTION_COMPASS);
        filter.addAction(TrackService.ACTION_SEGMENT);
        filter.addAction(TrackService.ACTION_LAP_DONE);
        filter.addAction(TrackService.ACTION_WORKOUT_TICK);
        filter.addAction(TrackService.ACTION_HR_INFO);
        registerReceiver(receiver, filter);
        registerReceiver(loadArchiveReceiver, new IntentFilter(ACTION_LOAD_ARCHIVE));
        syncTrackingFromService();
        updateStats();
        refreshTitleAccount();
        RawLogger.write(this, "EVENT", "ACTIVITY_CREATE|serviceRunning=" + tracking
                + "|logFile=" + TrackStore.logLocationDescription(this) + RawLogger.fileName());
        updatePauseButton();
        if (!tracking) checkRecovery();
        // v1.8.2 进入应用自动做一次传感器校准检查（首次或距上次超过 7 天）；若有待恢复轨迹先不打扰
        final boolean recoveryPending = !tracking
                && new java.io.File(getFilesDir(), "recovery.data").exists();
        // v1.9.0 首次启动先走新手引导（四屏），引导结束后再弹出校准检查
        final boolean needOnboard = !sp.getBoolean("onboarding_done", false) && !recoveryPending;
        if (!recoveryPending && !needOnboard) {
            new android.os.Handler(android.os.Looper.getMainLooper()).postDelayed(new Runnable() {
                @Override public void run() {
                    try { CalibrationDialog.showIfNeeded(MainActivity.this); }
                    catch (Throwable t) { RawLogger.error(MainActivity.this, "CALIB_PROMPT", t); }
                }
            }, 900L);
        }
        applyTheme();
        applySimpleMode();
        applyExperimentalEntry();
        // v1.9.3 同步插件网关组件状态：总开关或插件系统开关关闭时保持禁用（API 不暴露）
        PluginTrust.syncState(this);
        handleStartIntent(getIntent());
        if (needOnboard) {
            new android.os.Handler(android.os.Looper.getMainLooper()).postDelayed(new Runnable() {
                @Override public void run() {
                    try { showOnboardingStep(0); }
                    catch (Throwable t) { RawLogger.error(MainActivity.this, "ONBOARDING", t); }
                }
            }, 500L);
        } else if (sp.getBoolean("onboarding_done", false)) {
            // 之后每次进入都做一次非侵入式后台保活自检（7 天内最多提醒一次）
            new android.os.Handler(android.os.Looper.getMainLooper()).postDelayed(new Runnable() {
                @Override public void run() {
                    try { checkKeepAlive(false); }
                    catch (Throwable t) { RawLogger.error(MainActivity.this, "KEEPALIVE", t); }
                }
            }, 1400L);
        }
    }

    @Override protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        handleStartIntent(intent);
    }

    /** 桌面快捷方式「开始记录」直接进入自由记录。 */
    private void handleStartIntent(Intent intent) {
        if (intent == null || !ACTION_START_RECORD.equals(intent.getAction())) return;
        intent.setAction(null);
        if (tracking) {
            Toast.makeText(this, "正在记录中，无需重复开始", Toast.LENGTH_SHORT).show();
            return;
        }
        ensurePermissions();
        if (loadedData.points.isEmpty() && !loadedData.hasJumpSession()) {
            getSharedPreferences(PREF, MODE_PRIVATE).edit()
                    .putString("workout_type", Workout.FREE)
                    .putString("goal_type", Workout.GOAL_NONE)
                    .putBoolean("auto_pause_on", false).apply();
            loadedData.workoutType = Workout.FREE;
            loadedData.goalType = Workout.GOAL_NONE;
            loadedData.goalValue = 0;
            resetLiveStats();
        }
        startTrackingService();
        Toast.makeText(this, "快捷方式：已开始记录", Toast.LENGTH_SHORT).show();
    }

    private void setActions(ViewGroup group) {
        for (int i = 0; i < group.getChildCount(); i++) {
            View v = group.getChildAt(i);
            if (v instanceof Button) {
                final Button b = (Button) v;
                String t = b.getText().toString();
                if ("历史记录".equals(t)) {
                    b.setOnClickListener(new View.OnClickListener() {
                        @Override public void onClick(View v) { showHistory(); }
                    });
                } else if ("红线活动图 PNG".equals(t)) {
                    b.setOnClickListener(new View.OnClickListener() {
                        @Override public void onClick(View v) { exportActivityImage(); }
                    });
                } else if ("账户设置".equals(t)) {
                    b.setOnClickListener(new View.OnClickListener() {
                        @Override public void onClick(View v) { showAccountDialog(); }
                    });
                } else if ("定位权限".equals(t)) {
                    b.setOnClickListener(new View.OnClickListener() {
                        @Override public void onClick(View v) { showPermissionGuide(); }
                    });
                } else if ("存储授权".equals(t)) {
                    b.setOnClickListener(new View.OnClickListener() {
                        @Override public void onClick(View v) { showStorageGuide(); }
                    });
                } else if ("原样日志".equals(t)) {
                    b.setOnClickListener(new View.OnClickListener() {
                        @Override public void onClick(View v) { showRawLog(); }
                    });
                } else if ("定位诊断".equals(t)) {
                    b.setOnClickListener(new View.OnClickListener() {
                        @Override public void onClick(View v) { showDiagnosis(); }
                    });
                } else if ("传感器".equals(t)) {
                    b.setOnClickListener(new View.OnClickListener() {
                        @Override public void onClick(View v) { showSensorPanel(); }
                    });
                } else if ("实验性功能".equals(t)) {
                    b.setOnClickListener(new View.OnClickListener() {
                        @Override public void onClick(View v) { toggleNearbyPanel(); }
                    });
                }
            } else if (v instanceof ViewGroup) {
                setActions((ViewGroup) v);
            }
        }
    }

    private LinearLayout row(Button[] buttons, float[] weights) {
        LinearLayout r = new LinearLayout(this);
        r.setOrientation(LinearLayout.HORIZONTAL);
        r.setGravity(Gravity.CENTER_VERTICAL);
        for (int i = 0; i < buttons.length; i++) {
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, dp(44), weights[i]);
            lp.setMargins(i == 0 ? 0 : dp(6), 0, 0, dp(6));
            buttons[i].setLayoutParams(lp);
            r.addView(buttons[i]);
        }
        allRows.add(r);
        return r;
    }

    private Button button(String text, boolean primary) {
        Button b = new Button(this);
        b.setText(text);
        b.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 13);
        b.setAllCaps(false);
        b.setBackgroundColor(Color.parseColor(primary ? "#E53935" : "#FFFFFF"));
        b.setTextColor(Color.parseColor(primary ? "#FFFFFF" : "#424242"));
        allButtons.add(b);
        return b;
    }

    private int dp(int v) {
        return (int) (v * getResources().getDisplayMetrics().density + 0.5f);
    }

    /** 切换底图：街道地图（OSM）⇄ 卫星影像（Esri World Imagery，免费无需 API Key）。 */
    private void toggleMapMode() {
        int next = TileMapView.getMapMode() == TileMapView.MAP_SATELLITE
                ? TileMapView.MAP_STREET : TileMapView.MAP_SATELLITE;
        TileMapView.setMapMode(next);
        getSharedPreferences(PREF, MODE_PRIVATE).edit().putInt("map_mode", next).apply();
        updateMapModeButton();
        RawLogger.write(this, "EVENT", "MAP_MODE|" + TileMapView.mapModeName());
        tvStatus.setText("底图已切换：" + TileMapView.mapModeName()
                + (next == TileMapView.MAP_SATELLITE
                ? "（Esri 免费卫星影像 · 概略街道房屋轮廓 · 可预缓存当前区域离线看）"
                : "（OpenStreetMap 免费街道地图）"));
    }

    private void updateMapModeButton() {
        if (btnMapMode == null) return;
        btnMapMode.setText(TileMapView.getMapMode() == TileMapView.MAP_SATELLITE
                ? "卫星图 ⇄ 街道" : "街道图 ⇄ 卫星");
    }

    /**
     * 定位后 / 缩放后 / 拖动后自动补齐当前视野缺失的瓦片：
     * 只下载本地没有的块，不重复下载；距离上次不足 120m 且 15 秒内不重复触发，缩放变化立即补。
     */
    private void autoTileCheck() {
        if (mapView == null || mapView.getWidth() <= 0 || mapView.getHeight() <= 0) return;
        if (TileMapView.isPrecaching()) return;
        SharedPreferences sp = getSharedPreferences(PREF, MODE_PRIVATE);
        if (!sp.getBoolean("auto_tile_on", true)) return;
        long now = System.currentTimeMillis();
        double lat = mapView.getCenterLat(), lon = mapView.getCenterLon();
        int z = mapView.getZoom();
        boolean zoomChanged = lastTileZoom != z;
        if (!zoomChanged) {
            if (now - lastAutoTileMs < 2500L) return;
            if (!Double.isNaN(lastTileLat)) {
                float[] d = new float[1];
                android.location.Location.distanceBetween(lastTileLat, lastTileLon, lat, lon, d);
                if (d[0] < 120f && now - lastAutoTileMs < 15000L) return;
            }
        }
        int n = mapView.startPrecacheVisible(1);
        if (n == -1) return; // 上一批还在下载：等它结束后的下一次检查再续，不丢弃本次位置
        lastAutoTileMs = now;
        lastTileZoom = z;
        lastTileLat = lat;
        lastTileLon = lon;
        if (n > 0) {
            boolean countryLevel = TilePlan.isCountryLevelZoom(z);
            RawLogger.write(this, "EVENT", "AUTO_TILE_PREFETCH|mode=" + TileMapView.mapModeName()
                    + "|z=" + z + "|levels=" + (countryLevel ? "current" : "3-19")
                    + "|count=" + n);
            tvStatus.setText("已自动下载周边" + TileMapView.mapModeName() + "瓦片 " + n
                    + " 块（当前 Z" + z + (countryLevel
                        ? "，国家 / 大陆级仅当前级别"
                        : "，含周边全部缩放级别") + "）");
        } else if (n == -2) {
            tvStatus.setText("瓦片缓存目录不可写：请先点「存储授权」");
        }
    }

    private void setTracking(boolean on) {
        tracking = on;
        btnRecord.setText(on ? "停止记录" : "开始记录");
        btnRecord.setBackgroundColor(Color.parseColor(on ? "#424242"
                : (isNightPref() ? "#C62828" : "#E53935")));
        btnContinue.setVisibility(on || currentFileName.isEmpty() ? View.GONE : View.VISIBLE);
        if (on) {
            trackStartWall = System.currentTimeMillis();
            lastLocationWall = 0L;
            gpsWatchHandler.removeCallbacks(gpsWatchTick);
            gpsWatchHandler.postDelayed(gpsWatchTick, 5000);
        } else {
            paused = false;
            stopReplay();
            gpsWatchHandler.removeCallbacks(gpsWatchTick);
            if (mapView != null) mapView.setLocatingHint("");
        }
        updatePauseButton();
    }

    private void updatePauseButton() {
        if (btnPause == null) return;
        boolean night = isNightPref();
        btnPause.setText(paused ? "继续记录" : "暂停记录");
        btnPause.setTextColor(Color.parseColor(paused ? (night ? "#EF5350" : "#E53935")
                : (night ? "#E0E0E0" : "#424242")));
    }

    private boolean isServiceRunning() {
        ActivityManager am = (ActivityManager) getSystemService(ACTIVITY_SERVICE);
        if (am == null) return false;
        for (ActivityManager.RunningServiceInfo info : am.getRunningServices(64)) {
            if (TrackService.class.getName().equals(info.service.getClassName())) return true;
        }
        return false;
    }

    /** v1.9.15 真实记录状态判定：优先读 TrackService 的静态快照（同进程，服务每次 publishPluginSnapshot
     *  同步 sRunning/sPaused，权威且不受 ActivityManager 后台列表限制）。
     *  旧版只用 getRunningServices(64)，部分 ROM 在后台切回时会漏报前台服务，导致按钮误显示「开始记录」。 */
    private boolean isTrackingActive() {
        if (TrackService.sRunning) return true;
        return isServiceRunning();
    }

    /** v1.9.15 回到前台/启动时同步暂停状态，避免 UI 与服务真实状态脱节。 */
    private void syncTrackingFromService() {
        paused = TrackService.sPaused;
        tracking = isTrackingActive();
        setTracking(tracking);
    }

    private void startTrackingService() {
        // v1.8.2 开始 / 继续记录时恢复跟随：即使之前手动拖过地图，定位一到也直接跳回当前位置
        if (mapView != null) {
            mapView.setFollow(true);
            mapView.setLocatingHint("正在搜索卫星，定位后自动跳转");
        }
        Intent i = new Intent(this, TrackService.class).setAction(TrackService.ACTION_START);
        if ((loadedData.points.size() > 0 || loadedData.hasJumpSession()) && !currentFileName.isEmpty()) {
            i.putExtra(TrackService.EXTRA_POINTS, loadedData.serialize());
            i.putExtra(TrackService.EXTRA_FILE, currentFileName);
        }
        startService(i);
        setTracking(true);
    }

    private void saveLoadedData() {
        if (!loadedData.hasSession()) {
            Toast.makeText(this, "暂无轨迹点或运动数据，请先开始记录或加载历史记录", Toast.LENGTH_SHORT).show();
            return;
        }
        try {
            loadedData.lastSaveTime = GpshpData.nowString();
            // 与当前记录共用同一个 .data 文件：整条轨迹的全部坐标一次性写入并覆盖，不新建文件
            String file = currentFileName.isEmpty()
                    ? GpshpData.defaultFileName(System.currentTimeMillis()) : currentFileName;
            String path = TrackStore.save(this, file, loadedData.serialize(), null);
            currentFileName = file;
            mapView.setSaveNotice("已保存 " + file);
            tvStatus.setText("已保存：" + path);
            RawLogger.write(this, "EVENT", "MANUAL_SAVE_OK|path=" + path + "|points=" + loadedData.points.size());
            Toast.makeText(this, "已保存到 " + file, Toast.LENGTH_SHORT).show();
        } catch (Exception e) {
            RawLogger.error(this, "MANUAL_SAVE_FAILED", e);
            tvStatus.setText("保存失败：" + e.getMessage());
            Toast.makeText(this, "保存失败：" + e.getMessage(), Toast.LENGTH_LONG).show();
        }
    }

    private void exportActivityImage() {
        if (loadedData.points.isEmpty()) {
            Toast.makeText(this, Workout.isJump(loadedData.workoutType)
                            ? "本次跳绳没有 GPS 轨迹点（室内），无法生成地图活动图"
                            : "暂无轨迹点可导出活动图，请先开始记录或加载历史记录",
                    Toast.LENGTH_LONG).show();
            return;
        }
        // 导出放到后台线程：先把导出视野缺失的底图瓦片（卫星/街道）补齐，再同步渲染 PNG，
        // 避免「点导出瞬间瓦片还在异步下载 → 活动图只剩经纬网格」。
        final GpshpData snapshot;
        try {
            snapshot = GpshpData.parse(loadedData.serialize());
        } catch (Throwable t) {
            Toast.makeText(this, "轨迹快照失败：" + t.getMessage(), Toast.LENGTH_LONG).show();
            return;
        }
        final String shareSummary = PublicSupport.shareSummary(snapshot);
        final android.app.ProgressDialog progress = new android.app.ProgressDialog(this);
        progress.setTitle("正在导出活动图");
        progress.setMessage("正在检查底图瓦片…");
        progress.setCancelable(false);
        progress.show();
        final android.os.Handler ui = new android.os.Handler(android.os.Looper.getMainLooper());
        final boolean[] done = {false};
        final Runnable tick = new Runnable() {
            @Override public void run() {
                if (done[0]) return;
                try { progress.setMessage(TileMapView.exportBaseProgress()); } catch (Throwable ignored) { }
                ui.postDelayed(this, 350);
            }
        };
        ui.postDelayed(tick, 350);
        new Thread(new Runnable() {
            @Override public void run() {
                int missing = 0;
                String err = null, path = null, name = null;
                try {
                    missing = TileMapView.ensureExportBaseMap(snapshot);
                    Bitmap bmp = TileMapView.exportActivityBitmap(MainActivity.this, snapshot,
                            snapshot.accountName, snapshot.accountId);
                    name = "活动图_" + GpshpData.defaultFileName(System.currentTimeMillis()).replace(".data", ".png");
                    ByteArrayOutputStream bo = new ByteArrayOutputStream();
                    try {
                        if (!bmp.compress(Bitmap.CompressFormat.PNG, 100, bo)) throw new Exception("PNG 编码失败");
                    } finally {
                        try { bmp.recycle(); } catch (Throwable ignored) { }
                    }
                    path = PhotoStore.savePng(MainActivity.this, name, bo.toByteArray());
                } catch (Throwable e) {
                    err = e.getMessage() == null ? e.toString() : e.getMessage();
                }
                done[0] = true;
                final int missingF = missing;
                final String errF = err, pathF = path, nameF = name;
                final int points = snapshot.points.size();
                ui.post(new Runnable() {
                    @Override public void run() {
                        ui.removeCallbacks(tick);
                        try { progress.dismiss(); } catch (Throwable ignored) { }
                        if (errF != null || pathF == null) {
                            RawLogger.error(MainActivity.this, "PHOTO_EXPORT_FAILED", new Exception(String.valueOf(errF)));
                            tvStatus.setText("活动图导出失败：" + errF);
                            Toast.makeText(MainActivity.this, "导出失败：" + errF, Toast.LENGTH_LONG).show();
                            return;
                        }
                        String note = "";
                        if (missingF > 0) {
                            note = "\n注意：有 " + missingF + " 块底图瓦片未下载成功（网络不可用？），图中缺少部分底图，联网后重新导出即可补齐。";
                        } else if (missingF == -1) {
                            note = "\n注意：瓦片缓存目录不可写，本次未带在线底图（请先点「存储授权」）。";
                        } else if (missingF == -2) {
                            note = "\n注意：已有底图下载任务在进行，本次底图可能不完整。";
                        }
                        mapView.setSaveNotice("活动图已导出 " + nameF);
                        tvStatus.setText("活动图：" + pathF + (missingF > 0 ? "（底图缺 " + missingF + " 块）" : ""));
                        RawLogger.write(MainActivity.this, "EVENT", "PHOTO_EXPORT_OK|path=" + pathF
                                + "|points=" + points + "|baseMissing=" + missingF);
                        try {
                            new AlertDialog.Builder(MainActivity.this)
                                    .setTitle("红线活动图已导出")
                                    .setMessage("文件夹：" + PhotoStore.FOLDER + "\n完整路径：" + pathF
                                            + "\n文件名：" + nameF + note + "\n\n可直接打开相册查看。")
                                    .setPositiveButton("打开相册", new DialogInterface.OnClickListener() {
                                        @Override public void onClick(DialogInterface d, int which) {
                                            try {
                                                startActivity(new Intent(Intent.ACTION_VIEW,
                                                        android.provider.MediaStore.Images.Media.EXTERNAL_CONTENT_URI));
                                            } catch (Throwable ignored) { }
                                        }
                                    })
                                    .setNeutralButton("分享图片", new DialogInterface.OnClickListener() {
                                        @Override public void onClick(DialogInterface d, int which) {
                                            if (!PhotoStore.shareLast(MainActivity.this, shareSummary)) {
                                                Toast.makeText(MainActivity.this,
                                                        "分享副本未生成，可在相册打开活动图后直接分享", Toast.LENGTH_LONG).show();
                                            }
                                        }
                                    })
                                    .setNegativeButton("知道了", null)
                                    .show();
                        } catch (Throwable ignored) {
                            Toast.makeText(MainActivity.this, "活动图已导出：" + pathF, Toast.LENGTH_LONG).show();
                        }
                    }
                });
            }
        }, "export-activity").start();
    }

    private void updateStats() {
        String type = Workout.normalizeType(loadedData.workoutType);
        boolean workout = Workout.isWorkout(type);
        boolean jump = Workout.isJump(type);
        boolean hasJumpLive = jump && (lastJumps >= 0 || loadedData.hasJumpSession());
        if (loadedData.points.isEmpty() && !hasJumpLive) {
            tvStats.setText("未开始记录 · 距离 0 m · 用时 00:00:00\n"
                    + "点「开始记录」自由记录轨迹，或点「运动模式」选择室外跑步 / 快走 / 越野跑 / 冲刺间歇 / 跳绳");
            return;
        }
        boolean live = lastDistM >= 0;
        double dist = live ? lastDistM : loadedData.totalDistanceMeters();
        long dur = loadedData.durationSeconds();
        long moving = (live && lastMovingS >= 0) ? lastMovingS
                : (loadedData.movingSeconds > 0 ? loadedData.movingSeconds : dur);
        double alt = loadedData.hasAltitudeData()
                ? loadedData.points.get(loadedData.points.size() - 1).alt : lastAlt;
        double gain = loadedData.hasAltitudeData() ? loadedData.altitudeGainMeters() : lastElevGain;
        int steps = loadedData.steps > 0 ? loadedData.steps : lastSteps;
        String src = "BAROMETER".equals(lastAltSource) ? "气压" : "GNSS";
        String ss = loadedData.steps > 0 ? loadedData.stepSource
                : (lastStepSource == null ? "" : lastStepSource);
        String stepSrc = ("SENSOR".equals(ss) || "STEP_COUNTER".equals(ss)
                || "STEP_DETECTOR".equals(ss)) ? "传感器" : "估算";
        double kcal = live ? lastKcal : loadedData.calories();
        int age = getSharedPreferences(PREF, MODE_PRIVATE).getInt("age_years", 30);

        if (jump) {
            // 跳绳：次数 / 用时 / 频次 / 心率 / 卡路里（与 GNSS 距离无关，室内无轨迹点也可显示）
            int j = (live && lastJumps >= 0) ? lastJumps : loadedData.jumps;
            int curRate = live ? lastCadence : 0;
            int avgRate = (moving > 0 && j > 0) ? (int) Math.round(j * 60.0 / moving)
                    : (live ? lastAvgCadence : loadedData.avgJumpRate());
            int lapCount = live ? lastLapCount : loadedData.laps.size();
            int curHr = live ? lastHr : 0;
            int avgHrJ = live ? lastAvgHr : loadedData.avgHr();
            int maxHrJ = live ? lastMaxHr : loadedData.maxHr();
            StringBuilder sb = new StringBuilder();
            sb.append("跳绳 · 次数 ").append(j).append(" 次")
                    .append(" · 用时 ").append(Workout.formatHms(moving));
            if (lapCount > 0) sb.append(" · 第 ").append(lapCount + 1).append(" 圈");
            if (live && lastAutoPaused) sb.append(" · 自动暂停中");
            sb.append('\n');
            sb.append("平均频次 ").append(avgRate > 0 ? avgRate + " 次/分" : "--")
                    .append(" · 当前频次 ").append(curRate > 0 ? curRate + " 次/分" : "--");
            sb.append('\n');
            if (curHr > 0 || avgHrJ > 0) {
                sb.append("心率 ");
                if (curHr > 0) {
                    sb.append(curHr).append(" bpm（")
                            .append(Workout.hrZoneLabel(Workout.hrZone(curHr, age))).append("）");
                } else {
                    sb.append("--");
                }
                if (avgHrJ > 0) sb.append(" · 平均 ").append(avgHrJ)
                        .append(" · 最大 ").append(maxHrJ).append(" bpm");
                sb.append(" · ");
            }
            sb.append("卡路里 ").append(String.format(java.util.Locale.US, "%.0f", kcal)).append(" kcal");
            String goal = goalProgressText(type, 0, moving, kcal, j);
            if (goal != null) sb.append(" · ").append(goal);
            sb.append('\n');
            sb.append(String.format(java.util.Locale.US,
                    "海拔 %.1f m (%s) · 爬升 +%.1f m · 步数 %d(%s) · GPS %d / 北斗 %d · 轨迹点 %d",
                    alt, src, gain, steps, stepSrc, mapView.gpsCount(), mapView.beidouCount(),
                    loadedData.points.size()));
            tvStats.setText(sb.toString());
            return;
        }

        double avgPace = Workout.avgPaceSecPerKm(moving, dist);

        if (!workout) {
            // 自由记录：保留原统计，并补充平均配速与卡路里
            tvStats.setText(String.format(java.util.Locale.US,
                    "距离 %s   ·   用时 %s   ·   轨迹点 %d\n"
                    + "GPS %d / 北斗 %d   ·   平均配速 %s/km   ·   卡路里 %.0f kcal\n"
                    + "海拔 %.1f m (%s)   ·   爬升 +%.1f m   ·   步数 %d(%s)",
                    Workout.distanceText(dist), Workout.formatHms(dur), loadedData.points.size(),
                    mapView.gpsCount(), mapView.beidouCount(), Workout.paceText(avgPace), kcal,
                    alt, src, gain, steps, stepSrc));
            return;
        }

        int lapCount = live ? lastLapCount : loadedData.laps.size();
        double curPace = Workout.currentPaceSecPerKm(loadedData.points);
        double curSpeed = Workout.currentSpeedMps(loadedData.points);
        int curHr = live ? lastHr : 0;
        int avgHr = live ? lastAvgHr : loadedData.avgHr();
        int maxHr = live ? lastMaxHr : loadedData.maxHr();
        int cad = live ? lastCadence : 0;
        int avgCad = live ? lastAvgCadence : loadedData.avgCadence();
        StringBuilder sb = new StringBuilder();
        sb.append(Workout.label(type)).append(" · 距离 ").append(Workout.distanceText(dist))
                .append(" · 用时 ").append(Workout.formatHms(dur))
                .append(" · 运动用时 ").append(Workout.formatHms(moving));
        if (lapCount > 0) sb.append(" · 第 ").append(lapCount + 1).append(" 圈");
        if (live && lastAutoPaused) sb.append(" · 自动暂停中");
        sb.append('\n');
        if (Workout.isCycling(type)) {
            sb.append("当前速度 ").append(Workout.speedKmhText(curSpeed)).append(" km/h")
                    .append(" · 均速 ").append(Workout.speedKmhText(moving > 0 ? dist / moving : 0)).append(" km/h");
        } else {
            sb.append("平均配速 ").append(Workout.paceText(avgPace)).append("/km")
                    .append(" · 当前配速 ").append(Workout.paceText(curPace)).append("/km")
                    .append(" · 步频 ").append(cad > 0 ? cad + " spm" : "--")
                    .append(avgCad > 0 ? "（均 " + avgCad + "）" : "");
        }
        sb.append('\n');
        if (curHr > 0 || avgHr > 0) {
            sb.append("心率 ");
            if (curHr > 0) {
                sb.append(curHr).append(" bpm（").append(Workout.hrZoneLabel(Workout.hrZone(curHr, age))).append("）");
            } else {
                sb.append("--");
            }
            if (avgHr > 0) sb.append(" · 平均 ").append(avgHr).append(" · 最大 ").append(maxHr).append(" bpm");
            sb.append(" · ");
        }
        sb.append("卡路里 ").append(String.format(java.util.Locale.US, "%.0f", kcal)).append(" kcal");
        String goal = goalProgressText(type, dist, moving, kcal, 0);
        if (goal != null) sb.append(" · ").append(goal);
        sb.append('\n');
        sb.append(String.format(java.util.Locale.US,
                "海拔 %.1f m (%s) · 爬升 +%.1f m · 步数 %d(%s) · GPS %d / 北斗 %d · 轨迹点 %d",
                alt, src, gain, steps, stepSrc, mapView.gpsCount(), mapView.beidouCount(), loadedData.points.size()));
        tvStats.setText(sb.toString());
    }

    /** 清空实时运动指标缓存：加载历史 / 恢复 / 新运动时调用，下一次界面刷新改从 .data 计算。 */
    private void resetLiveStats() {
        lastDistM = -1;
        lastKcal = 0;
        lastHr = 0; lastAvgHr = 0; lastMaxHr = 0;
        lastCadence = 0; lastAvgCadence = 0;
        lastLapCount = 0;
        lastAutoPaused = false;
        lastJumps = -1;
        lastMovingS = -1;
    }

    private String goalProgressText(String type, double dist, long moving, double kcal, int jumps) {
        String gt = Workout.normalizeGoal(loadedData.goalType);
        double gv = loadedData.goalValue;
        if (gv <= 0 || Workout.GOAL_NONE.equals(gt)) return null;
        if (Workout.GOAL_JUMPS.equals(gt)) {
            int pct = (int) Math.min(100, jumps / gv * 100);
            return "目标 " + String.format(java.util.Locale.US, "%.0f 次", gv) + "（" + pct + "%）"
                    + (jumps >= gv ? " 已达成" : "");
        }
        if (Workout.GOAL_DISTANCE.equals(gt)) {
            int pct = (int) Math.min(100, dist / (gv * 1000.0) * 100);
            return "目标 " + String.format(java.util.Locale.US, "%.1f km", gv) + "（" + pct + "%）"
                    + (dist >= gv * 1000.0 ? " 已达成" : "");
        }
        if (Workout.GOAL_TIME.equals(gt)) {
            int pct = (int) Math.min(100, moving / (gv * 60.0) * 100);
            return "目标 " + String.format(java.util.Locale.US, "%.0f 分钟", gv) + "（" + pct + "%）"
                    + (moving >= gv * 60.0 ? " 已达成" : "");
        }
        int pct = kcal > 0 ? (int) Math.min(100, kcal / gv * 100) : 0;
        return "目标 " + String.format(java.util.Locale.US, "%.0f kcal", gv) + "（" + pct + "%）"
                + (kcal >= gv ? " 已达成" : "");
    }

    private void refreshTitleAccount() {
        tvTitleAccount.setText(loadedData.accountName
                + (loadedData.accountId.isEmpty() ? "" : " · " + loadedData.accountId));
        mapView.setAccount(loadedData.accountName, loadedData.accountId);
    }

    private void showAccountDialog() {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(20), dp(12), dp(20), dp(4));
        final EditText etName = new EditText(this);
        etName.setHint("账户名称（如：张三）");
        etName.setText(loadedData.accountName);
        final EditText etId = new EditText(this);
        etId.setHint("账户 ID（可选）");
        etId.setText(loadedData.accountId);
        box.addView(etName);
        box.addView(etId);
        final SharedPreferences spAcc = getSharedPreferences(PREF, MODE_PRIVATE);
        LinearLayout profileRow = new LinearLayout(this);
        profileRow.setOrientation(LinearLayout.HORIZONTAL);
        final EditText etWeight = new EditText(this);
        etWeight.setHint("体重 kg");
        etWeight.setInputType(android.text.InputType.TYPE_CLASS_NUMBER | android.text.InputType.TYPE_NUMBER_FLAG_DECIMAL);
        etWeight.setText(fmtNum(spAcc.getFloat("weight_kg", 60f)));
        etWeight.setLayoutParams(new LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f));
        profileRow.addView(etWeight);
        final EditText etAge = new EditText(this);
        etAge.setHint("年龄");
        etAge.setInputType(android.text.InputType.TYPE_CLASS_NUMBER);
        etAge.setText(String.valueOf(spAcc.getInt("age_years", 30)));
        etAge.setLayoutParams(new LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f));
        profileRow.addView(etAge);
        box.addView(profileRow);
        new AlertDialog.Builder(this)
                .setTitle("GPSHP 账户信息与个人资料")
                .setMessage("账户信息会写入 .data 文件，并在保存后显示于右上角；体重与年龄用于卡路里与心率区间估算，只存本机。")
                .setView(box)
                .setPositiveButton("保存", new DialogInterface.OnClickListener() {
                    @Override public void onClick(DialogInterface d, int which) {
                        loadedData.accountName = etName.getText().toString().trim();
                        if (loadedData.accountName.isEmpty()) loadedData.accountName = "GPSHP 用户";
                        loadedData.accountId = etId.getText().toString().trim();
                        float w = 60f;
                        try {
                            double v = Double.parseDouble(etWeight.getText().toString().trim().replace(',', '.'));
                            if (v >= 20 && v <= 300) w = (float) v;
                        } catch (Throwable ignored) { }
                        int age = 30;
                        try {
                            int v = Integer.parseInt(etAge.getText().toString().trim());
                            if (v >= 5 && v <= 120) age = v;
                        } catch (Throwable ignored) { }
                        spAcc.edit()
                                .putString("account_name", loadedData.accountName)
                                .putString("account_id", loadedData.accountId)
                                .putFloat("weight_kg", w)
                                .putInt("age_years", age).apply();
                        loadedData.weightKg = w;
                        refreshTitleAccount();
                        mapView.setSaveNotice("账户：" + loadedData.accountName);
                        updateStats();
                        Toast.makeText(MainActivity.this, "已保存（体重 " + fmtNum(w)
                                + " kg · 年龄 " + age + " 岁）", Toast.LENGTH_SHORT).show();
                    }
                })
                .setNegativeButton("取消", null)
                .show();
    }

    private void showHistory() {
        try {
            final List<TrackStore.Summary> entries = TrackStore.listSummaries(this);
            if (entries.isEmpty()) {
                Toast.makeText(this, "GPSHP/data 下暂无 .data 保存记录", Toast.LENGTH_LONG).show();
                return;
            }
            ScrollView sv = new ScrollView(this);
            LinearLayout box = new LinearLayout(this);
            box.setOrientation(LinearLayout.VERTICAL);
            box.setPadding(dp(16), dp(6), dp(16), dp(4));
            sv.addView(box);
            java.text.SimpleDateFormat fmt = new java.text.SimpleDateFormat("MM-dd HH:mm", java.util.Locale.US);
            for (int i = 0; i < entries.size(); i++) {
                final TrackStore.Summary e = entries.get(i);
                TextView tv = new TextView(this);
                tv.setText(e.name + "\n" + fmt.format(new java.util.Date(e.modified))
                        + " · " + String.format(java.util.Locale.US, "%.1f KB", e.size / 1024.0));
                tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
                tv.setTextColor(Color.parseColor(isNightPref() ? "#E0E0E0" : "#212121"));
                tv.setPadding(0, dp(9), 0, dp(9));
                tv.setBackgroundColor(Color.TRANSPARENT);
                tv.setOnClickListener(new View.OnClickListener() {
                    @Override public void onClick(View v) { showRecordActions(e); }
                });
                box.addView(tv);
                View line = new View(this);
                line.setBackgroundColor(Color.parseColor(isNightPref() ? "#3A3A3A" : "#E0E0E0"));
                line.setLayoutParams(new LinearLayout.LayoutParams(MATCH_PARENT, dp(1)));
                box.addView(line);
            }
            AlertDialog dlg = new AlertDialog.Builder(this)
                    .setTitle("记录管理（点一条记录：加载 / 重命名 / 删除 / 分享）")
                    .setView(sv)
                    .setPositiveButton("备份全部", new DialogInterface.OnClickListener() {
                        @Override public void onClick(DialogInterface d, int which) { showBackupDialog(); }
                    })
                    .setNegativeButton("关闭", null)
                    .create();
            dlg.show();
        } catch (Throwable t) {
            RawLogger.error(this, "HISTORY_LIST_FAILED", t);
            Toast.makeText(this, "读取历史记录失败：" + t.getMessage(), Toast.LENGTH_LONG).show();
        }
    }

    /** v1.9.15 记录操作菜单：自定义 ScrollView 列表，避开部分 ROM 上 AlertDialog.setMessage+setItems
     *  只显示说明、不显示列表项的问题（与 v1.9.9 JSON 插件列表同类修复）。 */
    private void showRecordActions(final TrackStore.Summary e) {
        String content = TrackStore.read(this, e.name);
        String stats;
        if (content == null) stats = "（读取失败）";
        else if (TrackCipher.isEncrypted(content)) stats = "（已加密存档，加载时需输入密码）";
        else stats = PublicSupport.recordStatsLine(GpshpData.parse(content));

        boolean night = isNightPref();
        int fg = Color.parseColor(night ? "#E0E0E0" : "#212121");
        int sub = Color.parseColor(night ? "#BDBDBD" : "#616161");
        int sep = Color.parseColor(night ? "#3A3A3A" : "#E0E0E0");

        ScrollView sv = new ScrollView(this);
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(16), dp(8), dp(16), dp(8));

        TextView info = new TextView(this);
        info.setText(e.name + "\n" + stats);
        info.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        info.setTextColor(sub);
        info.setPadding(0, 0, 0, dp(6));
        box.addView(info);
        View line = new View(this);
        line.setBackgroundColor(sep);
        line.setLayoutParams(new LinearLayout.LayoutParams(MATCH_PARENT, dp(1)));
        box.addView(line);

        final String[] actions = {"加载这条记录", "回放轨迹（独立窗口）", "编辑 / 加密", "重命名", "删除", "分享摘要"};
        for (int i = 0; i < actions.length; i++) {
            final int which = i;
            TextView row = new TextView(this);
            row.setText((which == 0 ? "▶ " : "· ") + actions[which]);
            row.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15);
            row.setTextColor(which == 0 ? Color.parseColor("#4CAF50")
                    : (which == 4 ? Color.parseColor("#E57373") : fg));
            row.setPadding(dp(4), dp(13), dp(4), dp(13));
            row.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) { handleRecordAction(e, which); }
            });
            box.addView(row);
            if (i < actions.length - 1) {
                View d = new View(this);
                d.setBackgroundColor(sep);
                d.setLayoutParams(new LinearLayout.LayoutParams(MATCH_PARENT, dp(1)));
                box.addView(d);
            }
        }
        sv.addView(box);
        new AlertDialog.Builder(this)
                .setTitle("记录操作 · " + e.name)
                .setView(sv)
                .setNegativeButton("取消", null)
                .show();
    }

    private void handleRecordAction(final TrackStore.Summary e, int which) {
        if (which == 0) {
            loadRecord(e.name);
        } else if (which == 1) {
            // v1.9.13 独立回放窗口
            startActivity(new Intent(MainActivity.this, PlaybackActivity.class)
                    .putExtra(PlaybackActivity.EXTRA_FILE, e.name));
        } else if (which == 2) {
            // v1.9.13 编辑 / 加密
            startActivity(new Intent(MainActivity.this, TrackEditorActivity.class)
                    .putExtra(TrackEditorActivity.EXTRA_FILE, e.name));
        } else if (which == 3) {
            showRenameDialog(e);
        } else if (which == 4) {
            confirmDeleteRecord(e);
        } else {
            shareRecordSummary(e.name);
        }
    }

    private void loadRecord(String fileName) {
        try {
            String content = TrackStore.read(this, fileName);
            if (content == null) {
                Toast.makeText(this, "读取失败：" + fileName, Toast.LENGTH_LONG).show();
                return;
            }
            if (TrackCipher.isEncrypted(content)) {
                askLoadPassword(fileName, content);
                return;
            }
            applyLoadedData(fileName, content);
        } catch (Throwable t) {
            RawLogger.error(this, "HISTORY_LOAD_FAILED", t);
            Toast.makeText(this, "加载失败：" + t.getMessage(), Toast.LENGTH_LONG).show();
        }
    }

    /** v1.9.15 加密存档加载：弹密码框解密后走同一套加载流程。 */
    private void askLoadPassword(final String fileName, final String encrypted) {
        final EditText et = new EditText(this);
        et.setInputType(android.text.InputType.TYPE_CLASS_TEXT
                | android.text.InputType.TYPE_TEXT_VARIATION_PASSWORD);
        et.setHint("存档密码");
        new AlertDialog.Builder(this)
                .setTitle("加密存档 · " + fileName)
                .setMessage("请输入密码解密后加载")
                .setView(et)
                .setPositiveButton("加载", new DialogInterface.OnClickListener() {
                    @Override public void onClick(DialogInterface d, int w) {
                        String plain = TrackCipher.decrypt(encrypted, et.getText().toString());
                        if (plain == null) {
                            Toast.makeText(MainActivity.this, "密码错误或文件损坏", Toast.LENGTH_LONG).show();
                            return;
                        }
                        applyLoadedData(fileName, plain);
                    }
                })
                .setNegativeButton("取消", null)
                .show();
    }

    private void applyLoadedData(String fileName, String content) {
        loadedData = GpshpData.parse(content);
        currentFileName = fileName;
        resetLiveStats();
        mapView.setTrack(loadedData, true);
        mapView.setAccount(loadedData.accountName, loadedData.accountId);
        mapView.setSaveNotice("已加载 " + fileName);
        tvStatus.setText("文件：" + TrackStore.locationDescription(this) + "/" + fileName);
        updateStats();
        refreshTitleAccount();
        setTracking(tracking);
        Toast.makeText(this, "加载完成，可继续记录或导出", Toast.LENGTH_SHORT).show();
        RawLogger.write(MainActivity.this, "EVENT", "HISTORY_LOAD_OK|file=" + fileName
                + "|points=" + loadedData.points.size());
    }

    private void showRenameDialog(final TrackStore.Summary e) {
        final EditText et = new EditText(this);
        String base = e.name.toLowerCase(java.util.Locale.ROOT).endsWith(".data")
                ? e.name.substring(0, e.name.length() - 5) : e.name;
        et.setText(base);
        et.setHint("新名称（自动补 .data）");
        et.setSelectAllOnFocus(true);
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(20), dp(10), dp(20), dp(4));
        box.addView(et);
        new AlertDialog.Builder(this)
                .setTitle("重命名记录")
                .setView(box)
                .setPositiveButton("保存", new DialogInterface.OnClickListener() {
                    @Override public void onClick(DialogInterface d, int which) {
                        String newName = PublicSupport.sanitizeDataFileName(
                                et.getText().toString(), e.name);
                        if (newName.equals(e.name)) return;
                        if (TrackStore.read(MainActivity.this, newName) != null) {
                            Toast.makeText(MainActivity.this, "已存在同名记录：" + newName,
                                    Toast.LENGTH_LONG).show();
                            return;
                        }
                        boolean ok = TrackStore.rename(MainActivity.this, e.name, newName);
                        if (ok) {
                            if (e.name.equals(currentFileName)) {
                                currentFileName = newName;
                                tvStatus.setText("文件：" + TrackStore.locationDescription(MainActivity.this)
                                        + "/" + newName);
                            }
                            Toast.makeText(MainActivity.this, "已重命名为 " + newName,
                                    Toast.LENGTH_LONG).show();
                        } else {
                            Toast.makeText(MainActivity.this, "重命名失败（请检查存储权限）",
                                    Toast.LENGTH_LONG).show();
                        }
                    }
                })
                .setNegativeButton("取消", null)
                .show();
    }

    private void confirmDeleteRecord(final TrackStore.Summary e) {
        new AlertDialog.Builder(this)
                .setTitle("删除记录")
                .setMessage("确定删除 " + e.name + "？删除后不可恢复，建议先「备份全部」。")
                .setPositiveButton("删除", new DialogInterface.OnClickListener() {
                    @Override public void onClick(DialogInterface d, int which) {
                        TrackStore.delete(MainActivity.this, e.name);
                        boolean removedCurrent = e.name.equals(currentFileName);
                        if (removedCurrent) {
                            SharedPreferences sp = getSharedPreferences(PREF, MODE_PRIVATE);
                            loadedData = new GpshpData();
                            loadedData.accountName = sp.getString("account_name", "GPSHP 用户");
                            loadedData.accountId = sp.getString("account_id", "");
                            currentFileName = "";
                            resetLiveStats();
                            mapView.clearTrack();
                            mapView.setAccount(loadedData.accountName, loadedData.accountId);
                            updateStats();
                            refreshTitleAccount();
                            setTracking(tracking);
                        }
                        RawLogger.write(MainActivity.this, "EVENT", "HISTORY_DELETE|file=" + e.name);
                        Toast.makeText(MainActivity.this, "已删除 " + e.name, Toast.LENGTH_SHORT).show();
                    }
                })
                .setNegativeButton("取消", null)
                .show();
    }

    private void shareRecordSummary(String fileName) {
        String content = TrackStore.read(this, fileName);
        if (content == null) {
            Toast.makeText(this, "读取失败：" + fileName, Toast.LENGTH_LONG).show();
            return;
        }
        shareText(PublicSupport.shareSummary(GpshpData.parse(content)));
    }

    private void shareText(String text) {
        try {
            Intent share = new Intent(Intent.ACTION_SEND);
            share.setType("text/plain");
            share.putExtra(Intent.EXTRA_TEXT, text);
            startActivity(Intent.createChooser(share, "分享运动摘要"));
        } catch (Throwable t) {
            Toast.makeText(this, "无法调起系统分享：" + t.getMessage(), Toast.LENGTH_LONG).show();
        }
    }

    private void showShareDialog() {
        if (loadedData.points.isEmpty() && !loadedData.hasJumpSession()) {
            Toast.makeText(this, "暂无可分享的运动记录，请先记录或加载历史记录", Toast.LENGTH_LONG).show();
            return;
        }
        String[] items = {
                "分享文字摘要（微信 / 朋友圈 / 短信）",
                "导出活动图并分享（带底图 PNG，另存到 CAMM PhotoAddress）"
        };
        new AlertDialog.Builder(this)
                .setTitle("分享本次运动")
                .setItems(items, new DialogInterface.OnClickListener() {
                    @Override public void onClick(DialogInterface d, int which) {
                        if (which == 0) shareText(PublicSupport.shareSummary(loadedData));
                        else exportActivityImage();
                    }
                })
                .setNegativeButton("取消", null)
                .show();
    }

    private void showPermissionGuide() {
        new AlertDialog.Builder(this)
                .setTitle("免费定位权限（GPS / 北斗）")
                .setMessage("本应用使用系统免费 GPS / 北斗 / 网络定位，不收取费用。\n" +
                        "1. 请允许「仅使用期间允许」精确位置；需要在后台持续记录时可选择「始终允许」。\n" +
                        "2. 北斗与 GPS 由手机 GNSS 芯片联合接收，应用会显示参与定位的卫星数量。"
                        + (DeviceCompat.isXiaomi()
                            ? "\n3. HyperOS 请在应用详情 → 权限中确认「精确位置」已开，并在省电策略中选「无限制」。"
                            : ""))
                .setPositiveButton("申请定位权限", new DialogInterface.OnClickListener() {
                    @Override public void onClick(DialogInterface d, int which) { ensurePermissions(); }
                })
                .setNeutralButton("系统定位设置", new DialogInterface.OnClickListener() {
                    @Override public void onClick(DialogInterface d, int which) {
                        startActivity(new Intent(Settings.ACTION_LOCATION_SOURCE_SETTINGS));
                    }
                })
                .setNegativeButton("取消", null)
                .show();
    }

    private void showStorageGuide() {
        String msg = "目标目录：/storage/emulated/0/GPSHP/data/\n当前：" + TrackStore.locationDescription(this)
                + "\n\nAndroid 11 及以上需授权「允许管理所有文件」才能直接写入公共存储根目录；" +
                "也可以选择 GPSHP 文件夹授权，或保存到 Download/GPSHP/data。";
        AlertDialog.Builder b = new AlertDialog.Builder(this)
                .setTitle("公共存储授权")
                .setMessage(msg)
                .setPositiveButton("授权管理所有文件", new DialogInterface.OnClickListener() {
                    @Override public void onClick(DialogInterface d, int which) {
                        if (Build.VERSION.SDK_INT >= 30) {
                            try {
                                startActivity(new Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION,
                                        Uri.parse("package:" + getPackageName())));
                            } catch (Exception e) {
                                startActivity(new Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION));
                            }
                        } else {
                            ensurePermissions();
                        }
                    }
                })
                .setNeutralButton("选择 GPSHP 文件夹", new DialogInterface.OnClickListener() {
                    @Override public void onClick(DialogInterface d, int which) {
                        try { startActivityForResult(StorageBackends.openTreeIntent(), REQ_SAF_TREE); }
                        catch (Exception e) { Toast.makeText(MainActivity.this, "当前系统不支持目录授权", Toast.LENGTH_SHORT).show(); }
                    }
                })
                .setNegativeButton("取消", null);
        b.show();
    }

    /**
     * v1.9.18 加固：后台线程读取日志尾部（不整文件加载、不阻塞主线程），
     * 自定义防挤压按钮栏（复制 / 分享 / 刷新或授权 / 关闭），全程异常兜底。
     */
    private void showRawLog() {
        if (isFinishing() || isDestroyed()) return;
        final AlertDialog loading = new AlertDialog.Builder(this)
                .setTitle("原样日志")
                .setMessage("正在读取日志末尾…")
                .setCancelable(false)
                .show();
        new Thread(new Runnable() {
            @Override public void run() {
                String crash = null, recent = null, err = null;
                try {
                    crash = RawLogger.readCrashTail(MainActivity.this, 4000);
                    recent = RawLogger.readRecent(MainActivity.this, 6000);
                } catch (Throwable t) {
                    err = t.toString();
                }
                final String fCrash = crash, fRecent = recent, fErr = err;
                runOnUiThread(new Runnable() {
                    @Override public void run() {
                        try { loading.dismiss(); } catch (Throwable ignored) { }
                        if (!isFinishing() && !isDestroyed()) showRawLogDialog(fCrash, fRecent, fErr);
                    }
                });
            }
        }, "gpshp-rawlog").start();
    }

    private void showRawLogDialog(String crash, String recent, String err) {
        final String path = TrackStore.logLocationDescription(this) + RawLogger.fileName();
        final String device = DeviceCompat.deviceLabel();
        StringBuilder sb = new StringBuilder();
        if (err != null && err.length() > 0) sb.append("读取异常：").append(err).append("\n\n");
        if (crash != null && crash.length() > 0) {
            sb.append("===== 崩溃堆栈 ").append(RawLogger.crashFileName()).append(" =====\n")
                    .append(crash).append("\n===== 原样日志 =====\n");
        }
        if (recent != null && recent.length() > 0) {
            sb.append(recent);
        } else {
            sb.append("暂无原样日志。\n")
                    .append("· 点「开始记录」后会自动写入原始 Location / NMEA / 卫星状态；\n")
                    .append("· 已有记录仍看不到时，点「存储授权」或先复制诊断；\n")
                    .append("· 日志目录：").append(path).append("\n")
                    .append("· 设备：").append(device).append("\n");
        }
        final String log = sb.toString();
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(10), dp(8), dp(10), dp(4));

        TextView meta = new TextView(this);
        meta.setText("目录：" + path + "\n设备：" + device);
        meta.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 9);
        meta.setTextColor(Color.parseColor("#607D6B"));
        box.addView(meta);

        ScrollView sv = new ScrollView(this);
        TextView tv = new TextView(this);
        tv.setText(log);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 10);
        tv.setTypeface(Typeface.MONOSPACE);
        tv.setTextIsSelectable(true);
        sv.addView(tv);
        box.addView(sv, new LinearLayout.LayoutParams(MATCH_PARENT, 0, 1f));

        LinearLayout bar = new LinearLayout(this);
        bar.setOrientation(LinearLayout.HORIZONTAL);
        boolean needGrant = !TrackStore.hasDirectAccess(this) && !TrackStore.hasSaf(this);
        final String[] labels = needGrant
                ? new String[]{"复制", "分享", "存储授权", "关闭"}
                : new String[]{"复制", "分享", "刷新", "关闭"};
        final AlertDialog[] holder = new AlertDialog[1];
        for (int i = 0; i < labels.length; i++) {
            final String action = labels[i];
            Button b = new Button(this);
            b.setText(action);
            b.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 12);
            b.setAllCaps(false);
            b.setPadding(dp(2), 0, dp(2), 0);
            bar.addView(b, new LinearLayout.LayoutParams(0, dp(40), 1f));
            b.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) {
                    try {
                        if ("复制".equals(action)) {
                            android.content.ClipboardManager cm = (android.content.ClipboardManager)
                                    getSystemService(Context.CLIPBOARD_SERVICE);
                            if (cm != null) cm.setPrimaryClip(
                                    android.content.ClipData.newPlainText("GPSHP 原样日志", log));
                            Toast.makeText(MainActivity.this, "已复制，可直接粘贴发给排查",
                                    Toast.LENGTH_SHORT).show();
                        } else if ("分享".equals(action)) {
                            Intent share = new Intent(Intent.ACTION_SEND);
                            share.setType("text/plain");
                            share.putExtra(Intent.EXTRA_SUBJECT, "GPSHP 原样日志 " + RawLogger.fileName());
                            share.putExtra(Intent.EXTRA_TEXT, log);
                            startActivity(Intent.createChooser(share, "分享原样日志"));
                        } else if ("刷新".equals(action)) {
                            if (holder[0] != null) holder[0].dismiss();
                            showRawLog();
                            return;
                        } else if ("存储授权".equals(action)) {
                            if (holder[0] != null) holder[0].dismiss();
                            showStorageGuide();
                            return;
                        } else {
                            if (holder[0] != null) holder[0].dismiss();
                            return;
                        }
                    } catch (Throwable t) {
                        Toast.makeText(MainActivity.this, action + "失败：" + t.getMessage(),
                                Toast.LENGTH_SHORT).show();
                    }
                }
            });
        }
        box.addView(bar);
        holder[0] = new AlertDialog.Builder(this)
                .setTitle("原样定位日志（未做任何修改）")
                .setView(box)
                .show();
    }

    private void showDiagnosis() {
        android.location.LocationManager lm = (android.location.LocationManager) getSystemService(LOCATION_SERVICE);
        String fine = checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION)
                == PackageManager.PERMISSION_GRANTED ? "已授予" : "未授予";
        String bg = Build.VERSION.SDK_INT >= 29
                ? (checkSelfPermission(Manifest.permission.ACCESS_BACKGROUND_LOCATION)
                    == PackageManager.PERMISSION_GRANTED ? "已授予" : "未授予（仅影响后台持续记录）")
                : "无需";
        String gpsOn = lm != null && lm.isProviderEnabled(android.location.LocationManager.GPS_PROVIDER) ? "开启" : "关闭";
        String netOn = lm != null && lm.isProviderEnabled(android.location.LocationManager.NETWORK_PROVIDER) ? "开启" : "关闭";
        String text = "账户：" + loadedData.accountName + " [" + loadedData.accountId + "]\n"
                + "精确位置权限：" + fine + "\n"
                + "后台定位权限：" + bg + "\n"
                + "系统 GPS/北斗开关：" + gpsOn + "  ·  网络定位：" + netOn + "\n"
                + "记录服务运行中：" + (tracking ? "是" : "否（需点击「开始记录」）") + "\n"
                + "GPS 星数：" + mapView.gpsCount() + "  ·  北斗星数：" + mapView.beidouCount() + "\n"
                + "已采轨迹点：" + loadedData.points.size() + "  ·  当前文件：" + currentFileName + "\n"
                + "高度来源：" + ("BAROMETER".equals(lastAltSource) ? "气压计" : "GPS / 北斗海拔")
                + "  ·  步数：" + lastSteps + "（"
                + ("ESTIMATED".equals(lastStepSource) ? "距离估算" : "计步传感器") + "）\n"
                + "活动识别（计步）权限：" + (Build.VERSION.SDK_INT < 29 ? "无需" :
                    (checkSelfPermission(Manifest.permission.ACTIVITY_RECOGNITION)
                        == PackageManager.PERMISSION_GRANTED ? "已授予" : "未授予")) + "\n"
                + (lastSensorText.isEmpty() ? "传感器：点「传感器」按钮查看全部硬件列表与实时读数\n" : lastSensorText)
                + "轨迹目录：" + TrackStore.locationDescription(this) + "\n"
                + "原样日志：" + TrackStore.logLocationDescription(this) + RawLogger.fileName() + "\n\n"
                + "排查提示：\n"
                + "1. 必须点「开始记录」才会采点；首次 GPS/北斗定位在室外开阔处约需 10–60 秒。\n"
                + "2. 若原样日志中有 RAW_LOCATION_IN 但没有 RAW_LOCATION_ACCEPTED，看 DROPPED 行给出的精度原因。\n"
                + "3. 若 SAVE_OK 路径在 Download/GPSHP/data，说明尚未授权「管理所有文件」，请点「存储授权」。\n"
                + "4. vivo 部分机型 (部分机型 / 部分机型) 无气压计硬件，海拔自动使用 GPS/北斗（误差约 5–15 m）；"
                + "所有传感器的原始读数在日志 RAW_SENSOR / RAW_SENSOR_LIST 中。\n"
                + "5. 蓝色箭头实时跟随本机电子罗盘（地磁+加速度）指向磁北，静止时也会随手机转向；"
                + "若受磁场干扰偏斜，手持手机在空中画 8 字即可校准。";
        new AlertDialog.Builder(this)
                .setTitle("定位与全传感器诊断")
                .setMessage(text)
                .setPositiveButton("查看原样日志", new DialogInterface.OnClickListener() {
                    @Override public void onClick(DialogInterface d, int which) { showRawLog(); }
                })
                .setNegativeButton("关闭", null)
                .show();
    }

    private String sensorHelp() {
        return "\n说明：\n"
                + "· 已自动注册本机全部可用传感器，原始读数（type/name/timestampNs/accuracy/values）一字不改写入 RAW_SENSOR 日志。\n"
                + "· .data 文件中每 2 秒追加一条 SENSOR 汇总行，与坐标同文件保存。\n"
                + "· 计算链路优先用硬件传感器，无对应硬件则回退基本算法：\n"
                + "  罗盘：旋转矢量 > 地磁旋转矢量 > 方向 > 重力+地磁 > 定位方向；\n"
                + "  静止判定：线性加速度 > 加速度波动 > GNSS 速度；\n"
                + "  步数：STEP_COUNTER > STEP_DETECTOR > 距离/步幅估算；\n"
                + "  海拔：气压计 > GPS/北斗海拔。\n"
                + "· Android 10+ 计步需要「活动识别」权限，请点「授予计步权限」并在授予后重新开始记录。\n"
                + "· vivo 部分机型 (部分机型 / 部分机型) 实测 26 个传感器、无气压计，海拔走 GPS/北斗（误差约 5–15 m）。\n"
                + "· v1.8.2 进入应用会自动做校准检查：位置 / 海拔 / 加速度自动校准，罗盘精度低时画 8 字；\n"
                + "  也可在本面板点「传感器校准」随时重新打开。\n";
    }

    private void showSensorPanel() {
        if (!tracking && previewSensors == null) {
            previewSensors = new SensorHub();
            SharedPreferences sp = getSharedPreferences(PREF, MODE_PRIVATE);
            previewSensors.setRateHz(sp.getInt("sensor_rate_hz", SensorHub.RATE_1HZ));
            previewSensors.start(this, null);
        }
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(12), dp(8), dp(12), dp(8));
        sensorDialogText = new TextView(this);
        sensorDialogText.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 12);
        sensorDialogText.setTypeface(Typeface.MONOSPACE);
        sensorDialogText.setTextIsSelectable(true);
        sensorDialogText.setText((tracking ? lastSensorText
                : (previewSensors == null ? "" : previewSensors.statusText())) + sensorHelp());
        box.addView(sensorDialogText);

        LinearLayout r1 = new LinearLayout(this);
        r1.addView(miniButton("高度校零", new View.OnClickListener() {
            @Override public void onClick(View v) {
                if (tracking) sendSensorAction("zero");
                else if (previewSensors != null) previewSensors.calibrateZero();
                Toast.makeText(MainActivity.this, "已把当前高度设为 0 m", Toast.LENGTH_SHORT).show();
            }
        }));
        r1.addView(miniButton("恢复基准", new View.OnClickListener() {
            @Override public void onClick(View v) {
                if (tracking) sendSensorAction("reset");
                else if (previewSensors != null) previewSensors.resetZero();
                Toast.makeText(MainActivity.this, "已恢复海拔基准", Toast.LENGTH_SHORT).show();
            }
        }));
        box.addView(r1);

        LinearLayout r2 = new LinearLayout(this);
        r2.addView(miniButton("1 Hz", new View.OnClickListener() {
            @Override public void onClick(View v) { setSensorRate(1); }
        }));
        r2.addView(miniButton("5 Hz", new View.OnClickListener() {
            @Override public void onClick(View v) { setSensorRate(5); }
        }));
        r2.addView(miniButton("关闭日志", new View.OnClickListener() {
            @Override public void onClick(View v) { setSensorRate(0); }
        }));
        box.addView(r2);

        LinearLayout r3 = new LinearLayout(this);
        r3.addView(miniButton("传感器清单", new View.OnClickListener() {
            @Override public void onClick(View v) {
                String report = tracking ? lastSensorReport
                        : (previewSensors == null ? "" : previewSensors.getSensorReport());
                ScrollView sv = new ScrollView(MainActivity.this);
                TextView tv = new TextView(MainActivity.this);
                tv.setText(report.isEmpty() ? "暂无传感器清单" : report.replace(" ; ", "\n"));
                tv.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 10);
                tv.setTypeface(Typeface.MONOSPACE);
                tv.setTextIsSelectable(true);
                sv.addView(tv);
                new AlertDialog.Builder(MainActivity.this)
                        .setTitle("全部传感器清单（原样）").setView(sv)
                        .setPositiveButton("关闭", null).show();
            }
        }));
        r3.addView(miniButton("复制状态", new View.OnClickListener() {
            @Override public void onClick(View v) {
                String txt = sensorDialogText.getText().toString();
                android.content.ClipboardManager cm = (android.content.ClipboardManager)
                        getSystemService(Context.CLIPBOARD_SERVICE);
                if (cm != null) cm.setPrimaryClip(android.content.ClipData.newPlainText("GPSHP 传感器", txt));
                Toast.makeText(MainActivity.this, "已复制传感器状态", Toast.LENGTH_SHORT).show();
            }
        }));
        box.addView(r3);

        LinearLayout r4 = new LinearLayout(this);
        r4.addView(miniButton("授予计步权限", new View.OnClickListener() {
            @Override public void onClick(View v) { ensurePermissions(); }
        }));
        r4.addView(miniButton("传感器校准", new View.OnClickListener() {
            @Override public void onClick(View v) {
                if (sensorDialog != null) sensorDialog.dismiss();
                CalibrationDialog.show(MainActivity.this, "manual");
            }
        }));
        box.addView(r4);

        ScrollView sv = new ScrollView(this);
        sv.addView(box);
        sensorDialog = new AlertDialog.Builder(this)
                .setTitle("全传感器 · 实时读数")
                .setView(sv)
                .setPositiveButton("关闭", null)
                .create();
        sensorDialog.setOnDismissListener(new DialogInterface.OnDismissListener() {
            @Override public void onDismiss(DialogInterface d) {
                sensorDialog = null;
                sensorDialogText = null;
                sensorUiHandler.removeCallbacks(sensorUiTick);
                if (previewSensors != null) {
                    previewSensors.stop();
                    previewSensors = null;
                }
            }
        });
        sensorDialog.show();
        sensorUiHandler.postDelayed(sensorUiTick, 1000);
    }

    private Button miniButton(String text, View.OnClickListener l) {
        Button b = new Button(this);
        b.setText(text);
        b.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 12);
        b.setAllCaps(false);
        b.setBackgroundColor(Color.parseColor("#EEEEEE"));
        b.setTextColor(Color.parseColor("#333333"));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, dp(40), 1);
        lp.setMargins(dp(3), dp(3), dp(3), dp(3));
        b.setLayoutParams(lp);
        b.setOnClickListener(l);
        return b;
    }

    private void sendSensorAction(String mode) {
        startService(new Intent(this, TrackService.class)
                .setAction(TrackService.ACTION_SENSOR).putExtra("mode", mode));
    }

    private void setSensorRate(int hz) {
        getSharedPreferences(PREF, MODE_PRIVATE).edit().putInt("sensor_rate_hz", hz).apply();
        if (tracking) sendSensorAction(hz == 5 ? "rate5" : (hz == 1 ? "rate1" : "rate0"));
        else if (previewSensors != null) previewSensors.setRateHz(hz);
        Toast.makeText(this, "传感器原始日志频率：" + (hz == 0 ? "关闭" : hz + " Hz"), Toast.LENGTH_SHORT).show();
    }

    private void ensurePermissions() {
        java.util.List<String> need = new java.util.ArrayList<>();
        if (checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) != PackageManager.PERMISSION_GRANTED)
            need.add(Manifest.permission.ACCESS_FINE_LOCATION);
        if (checkSelfPermission(Manifest.permission.ACCESS_COARSE_LOCATION) != PackageManager.PERMISSION_GRANTED)
            need.add(Manifest.permission.ACCESS_COARSE_LOCATION);
        if (Build.VERSION.SDK_INT <= 29 && checkSelfPermission(Manifest.permission.WRITE_EXTERNAL_STORAGE)
                != PackageManager.PERMISSION_GRANTED)
            need.add(Manifest.permission.WRITE_EXTERNAL_STORAGE);
        if (Build.VERSION.SDK_INT >= 33 && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS)
                != PackageManager.PERMISSION_GRANTED)
            need.add(Manifest.permission.POST_NOTIFICATIONS);
        // Android 10+ 计步传感器必需；不然 部分机型 的 STEP_COUNTER / STEP_DETECTOR 会被系统拒绝注册
        if (Build.VERSION.SDK_INT >= 29
                && checkSelfPermission(Manifest.permission.ACTIVITY_RECOGNITION)
                    != PackageManager.PERMISSION_GRANTED)
            need.add(Manifest.permission.ACTIVITY_RECOGNITION);
        if (Build.VERSION.SDK_INT >= 34
                && checkSelfPermission(Manifest.permission.BODY_SENSORS)
                    != PackageManager.PERMISSION_GRANTED)
            need.add(Manifest.permission.BODY_SENSORS);
        if (!need.isEmpty()) requestPermissions(need.toArray(new String[0]), REQ_PERMISSIONS);
    }

    @Override public void onRequestPermissionsResult(int req, String[] perms, int[] results) {
        if (req == REQ_PERMISSIONS) {
            boolean ok = true;
            boolean activityGranted = false;
            for (int i = 0; i < results.length; i++) {
                if (results[i] != PackageManager.PERMISSION_GRANTED) ok = false;
                else if (perms != null && i < perms.length
                        && Manifest.permission.ACTIVITY_RECOGNITION.equals(perms[i]))
                    activityGranted = true;
            }
            if (!ok) Toast.makeText(this, "请授予精确位置与活动识别（计步）权限，否则定位/计步会回退", Toast.LENGTH_LONG).show();
            else Toast.makeText(this, "权限已授予", Toast.LENGTH_SHORT).show();
            if (activityGranted) {
                Intent restart = new Intent(TrackService.ACTION_SENSOR_RESTART);
                restart.setPackage(getPackageName());
                sendBroadcast(restart);
                if (!tracking && previewSensors != null) {
                    previewSensors.stop();
                    previewSensors.start(this, null);
                }
            }
            tvStatus.setText("存储位置：" + TrackStore.locationDescription(this));
        } else if (req == REQ_BG_LOCATION) {
            boolean ok = results != null && results.length > 0
                    && results[0] == PackageManager.PERMISSION_GRANTED;
            Toast.makeText(this, ok ? "后台定位权限已授予（始终允许）"
                    : "未授予后台定位，切后台可能停止定位", Toast.LENGTH_LONG).show();
        } else if (req == REQ_BLE_PERMS) {
            boolean ok = results != null && results.length > 0;
            if (results != null) for (int r : results) if (r != PackageManager.PERMISSION_GRANTED) ok = false;
            pendingBleScan = false;
            if (ok) {
                Toast.makeText(this, "蓝牙权限已授予", Toast.LENGTH_SHORT).show();
                openHrScanDialog(pendingHrBindingText);
            } else {
                Toast.makeText(this, "未授予蓝牙权限，无法扫描心率设备（Android 12+ 需「附近的设备」）",
                        Toast.LENGTH_LONG).show();
            }
        } else if (req == REQ_NEARBY_PERMS) {
            boolean ok = results != null && results.length > 0;
            if (results != null) for (int r : results) if (r != PackageManager.PERMISSION_GRANTED) ok = false;
            int act = pendingNearbyAction;
            pendingNearbyAction = 0;
            if (!ok) {
                Toast.makeText(this, "未授予「附近的设备」权限，无法广播或发现周围设备",
                        Toast.LENGTH_LONG).show();
            } else if (act == 1) {
                showNearbyPanel();
            } else if (act == 2) {
                if (!nearbyPanelShowing) showNearbyPanel();
                enableNearbyBroadcast();
            }
        }
    }

    @Override protected void onActivityResult(int req, int res, Intent data) {
        super.onActivityResult(req, res, data);
        if (req == REQ_SAF_TREE && res == RESULT_OK && data != null && data.getData() != null) {
            Uri uri = data.getData();
            StorageBackends.takePersistablePermission(this, uri);
            StorageBackends.saveSafTree(this, uri);
            tvStatus.setText("存储位置：" + TrackStore.locationDescription(this));
            Toast.makeText(this, "已授权 GPSHP 目录", Toast.LENGTH_SHORT).show();
        } else if (req == REQ_GPX_IMPORT && res == RESULT_OK && data != null && data.getData() != null) {
            handleGpxImport(data.getData());
        } else if (req == REQ_RESTORE_ZIP && res == RESULT_OK && data != null && data.getData() != null) {
            handleRestoreZip(data.getData());
        } else if (req == REQ_JSON_PLUGIN && res == RESULT_OK && data != null && data.getData() != null) {
            handleJsonPluginImport(data.getData());
        }
    }

    // ===================== v1.9.0 面向大众：主题 / 简单模式 / 引导 / 保活自检 / 备份 / 导入 =====================

    private boolean isNightPref() {
        return getSharedPreferences(PREF, MODE_PRIVATE).getBoolean("night_mode", false);
    }

    /** 应用日间 / 夜间配色到主界面与地图（不改动记录逻辑）。 */
    private void applyTheme() {
        boolean night = isNightPref();
        TileMapView.setNightMode(night);
        // 主题变化时移除旧实验面板，下次打开按新配色重建（同时停止广播）
        if (nearbyPanel != null) {
            if (nearbyPanelShowing) hideNearbyPanel();
            if (rootHost != null) rootHost.removeView(nearbyPanel);
            nearbyPanel = null;
            tvNearbyIntro = tvNearbyMy = tvNearbyStatus = tvNearbyTitle = tvNearbyPeers = null;
            btnNearbyToggle = btnNearbyRadius = null;
            btnPluginToggle = btnPluginManage = btnPluginJson = null;
            tvPluginState = null;
            tvBetaDir = null;
        }
        if (rootLayout != null) {
            rootLayout.setBackgroundColor(Color.parseColor(night ? "#121212" : "#F5F5F5"));
        }
        if (headerLayout != null) {
            headerLayout.setBackgroundColor(Color.parseColor(night ? "#8E1B1B" : "#B71C1C"));
        }
        if (tvStats != null) {
            tvStats.setBackgroundColor(Color.parseColor(night ? "#1E1E1E" : "#FFFFFF"));
            tvStats.setTextColor(Color.parseColor(night ? "#E0E0E0" : "#212121"));
        }
        if (tvStatus != null) {
            tvStatus.setBackgroundColor(Color.parseColor(night ? "#33291A" : "#FFF3E0"));
            tvStatus.setTextColor(Color.parseColor(night ? "#FFB74D" : "#8D4E00"));
        }
        for (Button b : allButtons) {
            if (b == btnMapMode) continue;
            if (b == btnRecord) continue;
            b.setBackgroundColor(Color.parseColor(night ? "#2C2C2C" : "#FFFFFF"));
            b.setTextColor(Color.parseColor(night ? "#E0E0E0" : "#424242"));
        }
        if (btnRecord != null) {
            btnRecord.setTextColor(Color.WHITE);
            btnRecord.setBackgroundColor(Color.parseColor(tracking ? "#424242"
                    : (night ? "#C62828" : "#E53935")));
        }
        if (btnMapMode != null) {
            btnMapMode.setTextColor(Color.WHITE);
            btnMapMode.setBackgroundColor(Color.parseColor("#CC212121"));
        }
        updatePauseButton();
        if (mapView != null) mapView.invalidate();
    }

    /** 简单模式：隐藏高级按钮（账户 / 权限 / 存储 / 日志 / 诊断 / 传感器），放大主要字体。 */
    private void applySimpleMode() {
        boolean simple = getSharedPreferences(PREF, MODE_PRIVATE).getBoolean("simple_mode", false);
        if (rowAdvancedAccount != null) rowAdvancedAccount.setVisibility(simple ? View.GONE : View.VISIBLE);
        if (rowAdvancedTools != null) rowAdvancedTools.setVisibility(simple ? View.GONE : View.VISIBLE);
        int sp = simple ? 15 : 13;
        for (Button b : allButtons) {
            if (b == btnMapMode) continue;
            b.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp);
        }
        int rowH = dp(simple ? 52 : 44);
        for (LinearLayout r : allRows) {
            for (int i = 0; i < r.getChildCount(); i++) {
                View v = r.getChildAt(i);
                ViewGroup.LayoutParams lp = v.getLayoutParams();
                if (lp != null) {
                    lp.height = rowH;
                    v.setLayoutParams(lp);
                }
            }
        }
        if (tvStats != null) tvStats.setTextSize(TypedValue.COMPLEX_UNIT_DIP, simple ? 16 : 14);
        if (tvStatus != null) tvStatus.setTextSize(TypedValue.COMPLEX_UNIT_DIP, simple ? 14 : 12);
        if (tvTitleAccount != null) tvTitleAccount.setTextSize(TypedValue.COMPLEX_UNIT_DIP, simple ? 14 : 13);
        if (tracking || loadedData.hasSession() || !loadedData.points.isEmpty()) updateStats();
    }

    private void showOnboardingStep(final int step) {
        if (step >= PublicSupport.ONBOARDING_STEPS) {
            finishOnboarding();
            return;
        }
        AlertDialog.Builder b = new AlertDialog.Builder(this)
                .setTitle(PublicSupport.onboardingTitle(step))
                .setMessage(PublicSupport.onboardingText(step))
                .setCancelable(false);
        final DialogInterface.OnClickListener skip = new DialogInterface.OnClickListener() {
            @Override public void onClick(DialogInterface d, int which) { finishOnboarding(); }
        };
        if (step == 0) {
            b.setPositiveButton("下一步", new DialogInterface.OnClickListener() {
                @Override public void onClick(DialogInterface d, int which) { showOnboardingStep(1); }
            }).setNegativeButton("跳过", skip);
        } else if (step == 1) {
            b.setPositiveButton("下一步", new DialogInterface.OnClickListener() {
                @Override public void onClick(DialogInterface d, int which) { showOnboardingStep(2); }
            }).setNeutralButton("申请定位权限", new DialogInterface.OnClickListener() {
                @Override public void onClick(DialogInterface d, int which) { ensurePermissions(); }
            }).setNegativeButton("跳过", skip);
        } else if (step == 2) {
            b.setPositiveButton("下一步", new DialogInterface.OnClickListener() {
                @Override public void onClick(DialogInterface d, int which) { showOnboardingStep(3); }
            }).setNeutralButton("去电池优化", new DialogInterface.OnClickListener() {
                @Override public void onClick(DialogInterface d, int which) { openBatteryWhitelist(); }
            }).setNegativeButton("跳过", skip);
        } else {
            b.setPositiveButton("开始使用", new DialogInterface.OnClickListener() {
                @Override public void onClick(DialogInterface d, int which) { finishOnboarding(); }
            }).setNeutralButton("后台保活设置", new DialogInterface.OnClickListener() {
                @Override public void onClick(DialogInterface d, int which) { openBatteryWhitelist(); }
            });
        }
        b.show();
    }

    private void finishOnboarding() {
        getSharedPreferences(PREF, MODE_PRIVATE).edit().putBoolean("onboarding_done", true).apply();
        new android.os.Handler(android.os.Looper.getMainLooper()).postDelayed(new Runnable() {
            @Override public void run() {
                try { CalibrationDialog.showIfNeeded(MainActivity.this); }
                catch (Throwable t) { RawLogger.error(MainActivity.this, "CALIB_PROMPT", t); }
            }
        }, 500L);
    }

    private void showPrivacyHelp() {
        new AlertDialog.Builder(this)
                .setTitle("新手引导与隐私说明")
                .setMessage("GPSHP 是纯离线工具：不需要账号，不联网同步，不接广告或统计 SDK；轨迹与心率只保存在本机。\n\n"
                        + "· 数据目录：" + TrackStore.locationDescription(this) + "\n"
                        + "· 备份目录：" + BackupRestore.backupDirDescription(this) + "/\n"
                        + "· 换机前请用「备份与恢复」导出 zip。\n\n"
                        + "常见问题：\n"
                        + "1. 锁屏后轨迹断了？点「后台保活自检」按厂商指引设置。\n"
                        + "2. 想要大字 / 更简洁？打开「简单模式」。\n"
                        + "3. 晚上刺眼？打开「夜间模式」。\n"
                        + "4. 想发朋友圈？用「分享本次运动」。")
                .setPositiveButton("重看新手引导", new DialogInterface.OnClickListener() {
                    @Override public void onClick(DialogInterface d, int which) { showOnboardingStep(0); }
                })
                .setNegativeButton("关闭", null)
                .show();
    }

    private boolean hasBgLocationPermission() {
        return Build.VERSION.SDK_INT < 29
                || checkSelfPermission(Manifest.permission.ACCESS_BACKGROUND_LOCATION)
                        == PackageManager.PERMISSION_GRANTED;
    }

    /** 后台保活自检：电池优化白名单、后台定位、通知权限 + 厂商路径提示。 */
    private void checkKeepAlive(boolean manual) {
        SharedPreferences sp = getSharedPreferences(PREF, MODE_PRIVATE);
        final boolean batt = isBatteryWhitelisted();
        final boolean bg = hasBgLocationPermission();
        final boolean notif = NotifyPerm.allowed(this);
        boolean allGood = batt && bg && notif;
        if (!manual) {
            if (allGood) return;
            long last = sp.getLong("keepalive_prompt_ms", 0L);
            if (System.currentTimeMillis() - last < 7L * 86400000L) return;
            sp.edit().putLong("keepalive_prompt_ms", System.currentTimeMillis()).apply();
        }
        String status = "电池优化白名单：" + (batt ? "已加入 ✓" : "未加入")
                + "\n后台定位权限：" + (bg ? "始终允许 ✓" : "未授予")
                + "\n通知权限：" + (notif ? "已允许 ✓" : "未允许");
        final boolean xiaomi = DeviceCompat.isXiaomi();
        String hint = xiaomi ? DeviceCompat.hyperOsHint()
                : PublicSupport.oemKeepAliveHint(Build.MANUFACTURER);
        String msg = (allGood ? "当前后台记录所需的设置都已就绪，锁屏记录一般不会被系统限制。\n\n"
                : "后台记录可能被系统中断，建议按下面两步设置：\n\n")
                + status + "\n\n" + hint;
        new AlertDialog.Builder(this)
                .setTitle(manual ? "后台保活自检" : "后台记录检查")
                .setMessage(msg)
                .setPositiveButton(xiaomi ? "应用设置" : "电池优化", new DialogInterface.OnClickListener() {
                    @Override public void onClick(DialogInterface d, int which) {
                        if (xiaomi) {
                            if (!DeviceCompat.openAppDetails(MainActivity.this))
                                Toast.makeText(MainActivity.this,
                                        "无法跳转，请手动进入 设置 → 应用管理 → GPSHP",
                                        Toast.LENGTH_LONG).show();
                        } else openBatteryWhitelist();
                    }
                })
                .setNeutralButton("后台定位", new DialogInterface.OnClickListener() {
                    @Override public void onClick(DialogInterface d, int which) { openBackgroundLocation(); }
                })
                .setNegativeButton("关闭", null)
                .show();
    }

    private void showBackupDialog() {
        int count = TrackStore.listSummaries(this).size();
        String msg = "当前共有 " + count + " 条轨迹记录。\n"
                + "备份内容：全部 .data 轨迹 + 应用设置（不含蓝牙认证密钥）。\n"
                + "备份保存位置：" + BackupRestore.backupDirDescription(this) + "/\n\n"
                + "换新手机时，把备份 zip 拷到新手机，再点「从备份文件恢复」选择它即可。";
        String[] items = {"立即备份（生成 zip）", "从备份文件恢复（选择 .zip）"};
        new AlertDialog.Builder(this)
                .setTitle("备份与恢复（换机迁移）")
                .setMessage(msg)
                .setItems(items, new DialogInterface.OnClickListener() {
                    @Override public void onClick(DialogInterface d, int which) {
                        if (which == 0) doBackup();
                        else pickRestoreFile();
                    }
                })
                .setNegativeButton("关闭", null)
                .show();
    }

    private void doBackup() {
        Toast.makeText(this, "正在备份…", Toast.LENGTH_SHORT).show();
        new Thread(new Runnable() {
            @Override public void run() {
                String path = null, err = null;
                int records = 0;
                try {
                    byte[] zip = BackupRestore.buildBackupZip(MainActivity.this);
                    records = TrackStore.listSummaries(MainActivity.this).size();
                    path = BackupRestore.saveBackupPackage(MainActivity.this,
                            PublicSupport.backupFileName(System.currentTimeMillis()), zip);
                } catch (Throwable t) {
                    err = t.getMessage() == null ? t.toString() : t.getMessage();
                }
                final String fPath = path, fErr = err;
                final int fRecords = records;
                runOnUiThread(new Runnable() {
                    @Override public void run() {
                        if (fErr != null || fPath == null) {
                            RawLogger.error(MainActivity.this, "BACKUP_FAILED",
                                    new Exception(String.valueOf(fErr)));
                            Toast.makeText(MainActivity.this, "备份失败：" + fErr, Toast.LENGTH_LONG).show();
                            return;
                        }
                        RawLogger.write(MainActivity.this, "EVENT",
                                "BACKUP_OK|path=" + fPath + "|records=" + fRecords);
                        tvStatus.setText("备份已保存：" + fPath);
                        new AlertDialog.Builder(MainActivity.this)
                                .setTitle("备份完成")
                                .setMessage("已备份 " + fRecords + " 条记录。\n位置：" + fPath
                                        + "\n\n把该 zip 复制到新手机 → 更多功能 → 备份与恢复 → 从备份文件恢复。")
                                .setPositiveButton("知道了", null)
                                .show();
                    }
                });
            }
        }, "backup").start();
    }

    private void pickRestoreFile() {
        try {
            Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT);
            i.addCategory(Intent.CATEGORY_OPENABLE);
            i.setType("*/*");
            startActivityForResult(i, REQ_RESTORE_ZIP);
        } catch (Throwable t) {
            Toast.makeText(this, "当前系统不支持选择文件：" + t.getMessage(), Toast.LENGTH_LONG).show();
        }
    }

    private void handleRestoreZip(final Uri uri) {
        Toast.makeText(this, "正在读取备份…", Toast.LENGTH_SHORT).show();
        new Thread(new Runnable() {
            @Override public void run() {
                String msg = null, err = null;
                InputStream in = null;
                try {
                    in = getContentResolver().openInputStream(uri);
                    if (in == null) throw new IOException("无法打开备份文件");
                    msg = BackupRestore.restoreFromStream(MainActivity.this, in);
                } catch (Throwable t) {
                    err = t.getMessage() == null ? t.toString() : t.getMessage();
                } finally {
                    if (in != null) try { in.close(); } catch (Throwable ignored) { }
                }
                final String fMsg = msg, fErr = err;
                runOnUiThread(new Runnable() {
                    @Override public void run() {
                        if (fErr != null) {
                            RawLogger.error(MainActivity.this, "RESTORE_FAILED", new Exception(String.valueOf(fErr)));
                            Toast.makeText(MainActivity.this, "恢复失败：" + fErr, Toast.LENGTH_LONG).show();
                            return;
                        }
                        RawLogger.write(MainActivity.this, "EVENT", "RESTORE_OK|" + fMsg);
                        applyTheme();
                        applySimpleMode();
                        SharedPreferences spR = getSharedPreferences(PREF, MODE_PRIVATE);
                        loadedData.accountName = spR.getString("account_name", "GPSHP 用户");
                        loadedData.accountId = spR.getString("account_id", "");
                        refreshTitleAccount();
                        new AlertDialog.Builder(MainActivity.this)
                                .setTitle("恢复完成")
                                .setMessage(fMsg + "\n\n设置已同步（夜间模式 / 简单模式等立即生效）；"
                                        + "记录可在「历史记录」中查看。")
                                .setPositiveButton("知道了", null)
                                .show();
                    }
                });
            }
        }, "restore").start();
    }

    private void importGpx() {
        try {
            Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT);
            i.addCategory(Intent.CATEGORY_OPENABLE);
            i.setType("*/*");
            startActivityForResult(i, REQ_GPX_IMPORT);
        } catch (Throwable t) {
            Toast.makeText(this, "当前系统不支持选择文件：" + t.getMessage(), Toast.LENGTH_LONG).show();
        }
    }

    private void handleGpxImport(final Uri uri) {
        Toast.makeText(this, "正在解析 GPX…", Toast.LENGTH_SHORT).show();
        new Thread(new Runnable() {
            @Override public void run() {
                String err = null, savedName = null;
                int count = 0;
                InputStream in = null;
                try {
                    in = getContentResolver().openInputStream(uri);
                    if (in == null) throw new IOException("无法打开文件");
                    String text = readTextLimited(in, 12 * 1024 * 1024);
                    if (!GpxImporter.looksLikeGpx(text)) {
                        throw new IOException("不是有效的 GPX 文件（缺少 <gpx> / <trkpt>）");
                    }
                    GpshpData d = GpxImporter.parse(text);
                    count = d.points.size();
                    if (count == 0) throw new IOException("GPX 里没有可用的轨迹点");
                    String base = PublicSupport.importFileName(System.currentTimeMillis());
                    String name = base;
                    int n = 1;
                    while (TrackStore.read(MainActivity.this, name) != null && n < 100) {
                        name = base.replaceAll("\\.data$", "_" + n + ".data");
                        n++;
                    }
                    TrackStore.save(MainActivity.this, name, d.serialize(), null);
                    savedName = name;
                } catch (Throwable t) {
                    err = t.getMessage() == null ? t.toString() : t.getMessage();
                } finally {
                    if (in != null) try { in.close(); } catch (Throwable ignored) { }
                }
                final String fErr = err, fName = savedName;
                final int fCount = count;
                runOnUiThread(new Runnable() {
                    @Override public void run() {
                        if (fErr != null || fName == null) {
                            RawLogger.error(MainActivity.this, "GPX_IMPORT_FAILED",
                                    new Exception(String.valueOf(fErr)));
                            Toast.makeText(MainActivity.this, "导入失败：" + fErr, Toast.LENGTH_LONG).show();
                            return;
                        }
                        RawLogger.write(MainActivity.this, "EVENT",
                                "GPX_IMPORT_OK|file=" + fName + "|points=" + fCount);
                        loadRecord(fName);
                        Toast.makeText(MainActivity.this, "已导入 " + fCount
                                + " 个轨迹点，保存为 " + fName, Toast.LENGTH_LONG).show();
                    }
                });
            }
        }, "gpx-import").start();
    }

    private static String readTextLimited(InputStream in, int maxBytes) throws IOException {
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        byte[] buf = new byte[8192];
        int total = 0, n;
        while ((n = in.read(buf)) > 0) {
            total += n;
            if (total > maxBytes) throw new IOException("文件过大（超过 " + (maxBytes / 1024 / 1024) + " MB）");
            bos.write(buf, 0, n);
        }
        return new String(bos.toByteArray(), java.nio.charset.StandardCharsets.UTF_8);
    }

    // ===================== v1.9.1 实验性功能：向周围广播自己 =====================

    private boolean isExperimentalEnabled() {
        return Experimental.masterEnabled(this);
    }

    /** 实验性功能开关控制主界面功能栏入口的显示/隐藏（默认关闭、入口隐藏）。 */
    private void applyExperimentalEntry() {
        if (rowExperimental != null) {
            rowExperimental.setVisibility(isExperimentalEnabled() ? View.VISIBLE : View.GONE);
        }
    }

    private void toggleNearbyPanel() {
        if (nearbyPanelShowing) {
            hideNearbyPanel();
            return;
        }
        if (!NearbyRadio.hasPermissions(this)) {
            pendingNearbyAction = 1;
            requestPermissions(NearbyRadio.requiredPermissions(), REQ_NEARBY_PERMS);
            return;
        }
        showNearbyPanel();
    }

    private Button nearbySmallButton(String text, boolean night) {
        Button b = new Button(this);
        b.setText(text);
        b.setAllCaps(false);
        b.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        b.setTextColor(Color.parseColor(night ? "#E0E0E0" : "#424242"));
        b.setBackgroundColor(Color.parseColor(night ? "#2C2C2C" : "#FFFFFF"));
        b.setPadding(dp(6), 0, dp(6), 0);
        b.setMinHeight(0);
        b.setMinimumHeight(0);
        b.setMinWidth(0);
        b.setMinimumWidth(0);
        return b;
    }

    private void showNearbyPanel() {
        if (rootHost == null || nearbyPanelShowing) return;
        if (nearbyPanel == null) buildNearbyPanel();
        nearbyPanelShowing = true;
        nearbyPanel.setVisibility(View.VISIBLE);
        if (nearbyRadio == null) nearbyRadio = new NearbyRadio(this);
        SharedPreferences sp = getSharedPreferences(PREF, MODE_PRIVATE);
        nearbyRadiusM = NearbyRadio.nearestRadius(sp.getInt("nearby_radius_m", NearbyRadio.DEFAULT_RADIUS_M));
        nearbyBroadcasting = false;
        lastNearbySentPayload = null;
        lastNearbySentAtMs = 0L;
        if (btnNearbyRadius != null) btnNearbyRadius.setText("范围：" + nearbyRadiusM + " 米");
        String scanErr = nearbyRadio.startScan();
        if (scanErr != null && tvNearbyPeers != null) tvNearbyPeers.setText("扫描未启动：" + scanErr);
        nearbyHandler.removeCallbacks(nearbyTick);
        nearbyHandler.post(nearbyTick);
        // v1.9.7 总开关已开启时补齐 GPSHP/BETA（含 plugins/）目录与示例文件
        BetaDir.ensureCreated(this);
        refreshNearbyUi();
        refreshPluginUi();
    }

    private void buildNearbyPanel() {
        final boolean night = isNightPref();
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setBackgroundColor(Color.parseColor(night ? "#1E1E1E" : "#F7F7F7"));
        box.setPadding(dp(12), dp(8), dp(12), dp(10));
        box.setClickable(true);

        LinearLayout top = new LinearLayout(this);
        top.setOrientation(LinearLayout.HORIZONTAL);
        top.setGravity(Gravity.CENTER_VERTICAL);
        TextView title = new TextView(this);
        title.setText(Experimental.panelTitle());
        title.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 15);
        title.setTypeface(null, Typeface.BOLD);
        title.setTextColor(Color.parseColor(night ? "#FFFFFF" : "#212121"));
        top.addView(title, new LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f));
        Button close = nearbySmallButton("收起", night);
        close.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { hideNearbyPanel(); }
        });
        top.addView(close, new LinearLayout.LayoutParams(dp(60), dp(34)));
        box.addView(top);

        // v1.9.2 通用容器：顶部固定提示（风险 + 仅内部使用、不对外开放 API）
        TextView containerNote = new TextView(this);
        containerNote.setText(Experimental.WARN_NOTE + "\n" + Experimental.INTERNAL_ONLY_NOTE);
        containerNote.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 10);
        containerNote.setTextColor(Color.parseColor(night ? "#9E9E9E" : "#757575"));
        containerNote.setLineSpacing(0f, 1.1f);
        box.addView(containerNote);

        // ---- 实验项 1：向周围广播自己（每个实验项独立区块，后续 BETA 功能按同样格式追加）----
        Experimental.Module nearbyModule = Experimental.find(Experimental.ID_NEARBY);
        TextView moduleHeader = new TextView(this);
        moduleHeader.setText(Experimental.moduleHeader(nearbyModule));
        moduleHeader.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 13);
        moduleHeader.setTypeface(null, Typeface.BOLD);
        moduleHeader.setTextColor(Color.parseColor(night ? "#FFCC80" : "#8D4E00"));
        moduleHeader.setPadding(0, dp(6), 0, 0);
        box.addView(moduleHeader);

        tvNearbyIntro = new TextView(this);
        tvNearbyIntro.setText("纯离线蓝牙广播（无服务器、不联网）：把昵称、最近位置、运动状态和范围发出去。"
                + "附近同样打开本页的 GPSHP 设备会在地图上用彩色箭头 + 名字显示你（每台设备一种颜色）。\n"
                + "默认关闭；离开本页或切到后台会自动停止。");
        tvNearbyIntro.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 11);
        tvNearbyIntro.setTextColor(Color.parseColor(night ? "#BDBDBD" : "#616161"));
        box.addView(tvNearbyIntro);

        LinearLayout btnRow = new LinearLayout(this);
        btnRow.setOrientation(LinearLayout.HORIZONTAL);
        btnNearbyToggle = nearbySmallButton("向周围广播：已关闭", night);
        btnNearbyToggle.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        btnNearbyToggle.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { toggleNearbyBroadcast(); }
        });
        btnNearbyRadius = nearbySmallButton("范围：" + nearbyRadiusM + " 米", night);
        btnNearbyRadius.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        btnNearbyRadius.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { pickNearbyRadius(); }
        });
        LinearLayout.LayoutParams lp1 = new LinearLayout.LayoutParams(0, dp(42), 1.3f);
        lp1.setMargins(0, dp(6), dp(6), dp(2));
        btnRow.addView(btnNearbyToggle, lp1);
        LinearLayout.LayoutParams lp2 = new LinearLayout.LayoutParams(0, dp(42), 1f);
        lp2.setMargins(0, dp(6), 0, dp(2));
        btnRow.addView(btnNearbyRadius, lp2);
        box.addView(btnRow);

        tvNearbyMy = new TextView(this);
        tvNearbyMy.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 11);
        tvNearbyMy.setTextColor(Color.parseColor(night ? "#E0E0E0" : "#424242"));
        box.addView(tvNearbyMy);

        tvNearbyStatus = new TextView(this);
        tvNearbyStatus.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 11);
        tvNearbyStatus.setTextColor(Color.parseColor(night ? "#FFB74D" : "#8D4E00"));
        box.addView(tvNearbyStatus);

        tvNearbyTitle = new TextView(this);
        tvNearbyTitle.setText("周围的 GPSHP 设备（扫描中…）");
        tvNearbyTitle.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 12);
        tvNearbyTitle.setTypeface(null, Typeface.BOLD);
        tvNearbyTitle.setTextColor(Color.parseColor(night ? "#FFFFFF" : "#212121"));
        tvNearbyTitle.setPadding(0, dp(4), 0, 0);
        box.addView(tvNearbyTitle);

        tvNearbyPeers = new TextView(this);
        tvNearbyPeers.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 12);
        tvNearbyPeers.setTextColor(Color.parseColor(night ? "#E0E0E0" : "#424242"));
        tvNearbyPeers.setLineSpacing(0f, 1.15f);
        tvNearbyPeers.setText("正在扫描…");
        ScrollView sc = new ScrollView(this);
        sc.addView(tvNearbyPeers, new ScrollView.LayoutParams(MATCH_PARENT, WRAP_CONTENT));
        box.addView(sc, new LinearLayout.LayoutParams(MATCH_PARENT, dp(84)));

        // ---- 实验项 2：插件系统（v1.9.3，BETA，默认关闭；关闭时网关组件禁用，API 完全不可用）----
        Experimental.Module pluginModule = Experimental.find(Experimental.ID_PLUGIN);
        TextView pluginHeader = new TextView(this);
        pluginHeader.setText(Experimental.moduleHeader(pluginModule));
        pluginHeader.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 13);
        pluginHeader.setTypeface(null, Typeface.BOLD);
        pluginHeader.setTextColor(Color.parseColor(night ? "#FFCC80" : "#8D4E00"));
        pluginHeader.setPadding(0, dp(6), 0, 0);
        box.addView(pluginHeader);

        TextView tvPluginIntro = new TextView(this);
        tvPluginIntro.setText("受控网关：仅允许已授权插件读取记录状态摘要（不含坐标、不含轨迹），并控制已开始的记录（暂停 / 继续 / 计圈 / 停止）。插件不能启动新记录。默认关闭；关闭时网关组件禁用，其他应用无法绑定或调用。");
        tvPluginIntro.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 10);
        tvPluginIntro.setTextColor(Color.parseColor(night ? "#BDBDBD" : "#616161"));
        tvPluginIntro.setLineSpacing(0f, 1.1f);
        box.addView(tvPluginIntro);

        LinearLayout pluginRow = new LinearLayout(this);
        pluginRow.setOrientation(LinearLayout.HORIZONTAL);
        btnPluginToggle = nearbySmallButton("插件系统：已关闭", night);
        btnPluginToggle.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        btnPluginToggle.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { togglePluginSystem(); }
        });
        btnPluginManage = nearbySmallButton("插件列表", night);
        btnPluginManage.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        btnPluginManage.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { showPluginManageDialog(); }
        });
        LinearLayout.LayoutParams pl1 = new LinearLayout.LayoutParams(0, dp(38), 1.3f);
        pl1.setMargins(0, dp(4), dp(6), dp(2));
        pluginRow.addView(btnPluginToggle, pl1);
        LinearLayout.LayoutParams pl2 = new LinearLayout.LayoutParams(0, dp(38), 1f);
        pl2.setMargins(0, dp(4), 0, dp(2));
        pluginRow.addView(btnPluginManage, pl2);
        box.addView(pluginRow);

        tvPluginState = new TextView(this);
        tvPluginState.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 10);
        tvPluginState.setTextColor(Color.parseColor(night ? "#E0E0E0" : "#424242"));
        box.addView(tvPluginState);

        // v1.9.7 实验性功能外置目录（GPSHP/BETA/，与 data 同级；仅总开关开启时创建）
        tvBetaDir = new TextView(this);
        tvBetaDir.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 10);
        tvBetaDir.setTextColor(Color.parseColor(night ? "#BDBDBD" : "#616161"));
        tvBetaDir.setLineSpacing(0f, 1.1f);
        tvBetaDir.setPadding(0, dp(3), 0, 0);
        box.addView(tvBetaDir);

        // v1.9.4 JSON 声明式插件：内置「调试工具」默认安装，插件系统关闭时不启用
        btnPluginJson = nearbySmallButton("JSON 插件（" + JsonPlugin.installedCount(this) + "）", night);
        btnPluginJson.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        btnPluginJson.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { showJsonPluginDialog(); }
        });
        LinearLayout.LayoutParams jlp = new LinearLayout.LayoutParams(MATCH_PARENT, dp(38));
        jlp.setMargins(0, dp(2), 0, dp(2));
        box.addView(btnPluginJson, jlp);

        // ---- 实验项 3：额外内容扩展（DEX，v1.9.11，默认关闭；可执行任意代码，门槛最高）----
        Experimental.Module extModule = Experimental.find(Experimental.ID_EXT);
        TextView extHeader = new TextView(this);
        extHeader.setText(Experimental.moduleHeader(extModule));
        extHeader.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 13);
        extHeader.setTypeface(null, Typeface.BOLD);
        extHeader.setTextColor(Color.parseColor(night ? "#EF9A9A" : "#B71C1C"));
        extHeader.setPadding(0, dp(8), 0, 0);
        box.addView(extHeader);

        TextView tvExtIntro = new TextView(this);
        tvExtIntro.setText("DEX 扩展插件可执行任意代码，能力远大于 JSON 声明式插件。需开启下面两层开关并逐插件授权（绑定 .dex 指纹）。默认关闭；扩展插件不受官方可控，风险自负。");
        tvExtIntro.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 10);
        tvExtIntro.setTextColor(Color.parseColor(night ? "#BDBDBD" : "#616161"));
        tvExtIntro.setLineSpacing(0f, 1.1f);
        box.addView(tvExtIntro);

        btnExtPlugin = nearbySmallButton(ExtApproval.pluginApprovedLabel(false), night);
        btnExtPlugin.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        btnExtPlugin.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { toggleExtPlugin(); }
        });
        LinearLayout.LayoutParams elp1 = new LinearLayout.LayoutParams(MATCH_PARENT, dp(38));
        elp1.setMargins(0, dp(2), 0, dp(2));
        box.addView(btnExtPlugin, elp1);

        btnExtExec = nearbySmallButton(ExtApproval.execApprovedLabel(false), night);
        btnExtExec.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        btnExtExec.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { toggleExtExec(); }
        });
        LinearLayout.LayoutParams elp2 = new LinearLayout.LayoutParams(MATCH_PARENT, dp(38));
        elp2.setMargins(0, dp(2), 0, dp(2));
        box.addView(btnExtExec, elp2);

        btnExtManage = nearbySmallButton("扩展插件（0）", night);
        btnExtManage.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        btnExtManage.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { showExtManageDialog(); }
        });
        LinearLayout.LayoutParams elp3 = new LinearLayout.LayoutParams(MATCH_PARENT, dp(38));
        elp3.setMargins(0, dp(2), 0, dp(2));
        box.addView(btnExtManage, elp3);

        tvExtState = new TextView(this);
        tvExtState.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 10);
        tvExtState.setTextColor(Color.parseColor(night ? "#E0E0E0" : "#424242"));
        box.addView(tvExtState);

        // ---- v1.9.13 实验项：声明式规则引擎 ----
        Experimental.Module rulesModule = Experimental.find(Experimental.ID_RULES);
        TextView rulesHeader = new TextView(this);
        rulesHeader.setText(Experimental.moduleHeader(rulesModule));
        rulesHeader.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 13);
        rulesHeader.setTypeface(null, Typeface.BOLD);
        rulesHeader.setTextColor(Color.parseColor(night ? "#FFCC80" : "#8D4E00"));
        rulesHeader.setPadding(0, dp(6), 0, 0);
        box.addView(rulesHeader);

        TextView tvRulesIntro = new TextView(this);
        tvRulesIntro.setText("JSON 声明条件→动作规则（如每公里自动计圈、速度过低暂停）。规则文件放 GPSHP/BETA/plugins/rules/*.json，不加载代码，安全。默认关闭。");
        tvRulesIntro.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 10);
        tvRulesIntro.setTextColor(Color.parseColor(night ? "#BDBDBD" : "#616161"));
        box.addView(tvRulesIntro);

        btnRulesToggle = nearbySmallButton("规则引擎：已关闭", night);
        btnRulesToggle.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        btnRulesToggle.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { toggleRules(); }
        });
        LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(MATCH_PARENT, dp(38));
        rlp.setMargins(0, dp(2), 0, dp(2));
        box.addView(btnRulesToggle, rlp);

        tvRulesState = new TextView(this);
        tvRulesState.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 10);
        tvRulesState.setTextColor(Color.parseColor(night ? "#E0E0E0" : "#424242"));
        box.addView(tvRulesState);

        // ---- v1.9.16 实验项：360° 卫星雷达（绿点 + Web SDR / TLE） ----
        Experimental.Module skyModule = Experimental.find(Experimental.ID_SKY);
        TextView skyHeader = new TextView(this);
        skyHeader.setText(Experimental.moduleHeader(skyModule));
        skyHeader.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 13);
        skyHeader.setTypeface(null, Typeface.BOLD);
        skyHeader.setTextColor(Color.parseColor(night ? "#FFCC80" : "#8D4E00"));
        skyHeader.setPadding(0, dp(6), 0, 0);
        box.addView(skyHeader);

        TextView tvSkyIntro = new TextView(this);
        tvSkyIntro.setText("360° 雷达图绿点显示卫星，点选看方位 / 仰角 / 信噪比。三源：本机 GNSS 实测、本地 TLE + SGP4 推算（CelesTrak 免费拉取或手动导入 .tle）、自建 Web SDR 前端 API（支持 KiwiSDR /status）。默认关闭。");
        tvSkyIntro.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 10);
        tvSkyIntro.setTextColor(Color.parseColor(night ? "#BDBDBD" : "#616161"));
        box.addView(tvSkyIntro);

        btnSkyToggle = nearbySmallButton("卫星雷达：已关闭", night);
        btnSkyToggle.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        btnSkyToggle.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { toggleSky(); }
        });
        LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(MATCH_PARENT, dp(38));
        slp.setMargins(0, dp(2), 0, dp(2));
        box.addView(btnSkyToggle, slp);

        btnSkyOpen = nearbySmallButton("打开 360° 卫星雷达", night);
        btnSkyOpen.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        btnSkyOpen.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                startActivity(new Intent(MainActivity.this, SkyActivity.class));
            }
        });
        box.addView(btnSkyOpen, slp);

        tvSkyState = new TextView(this);
        tvSkyState.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 10);
        tvSkyState.setTextColor(Color.parseColor(night ? "#E0E0E0" : "#424242"));
        box.addView(tvSkyState);

        // ---- v1.9.16 实验项：Intent 自动化出口 ----
        Experimental.Module autoModule = Experimental.find(Experimental.ID_AUTOMATION);
        TextView autoHeader = new TextView(this);
        autoHeader.setText(Experimental.moduleHeader(autoModule));
        autoHeader.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 13);
        autoHeader.setTypeface(null, Typeface.BOLD);
        autoHeader.setTextColor(Color.parseColor(night ? "#FFCC80" : "#8D4E00"));
        autoHeader.setPadding(0, dp(6), 0, 0);
        box.addView(autoHeader);

        TextView tvAutoIntro = new TextView(this);
        tvAutoIntro.setText("开启后响应本机 AUTO_START / PAUSE / RESUME / STOP / LAP / MARK / LOAD_ARCHIVE 广播（am broadcast / MacroDroid）。默认关闭，不回传坐标或轨迹。");
        tvAutoIntro.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 10);
        tvAutoIntro.setTextColor(Color.parseColor(night ? "#BDBDBD" : "#616161"));
        box.addView(tvAutoIntro);

        btnAutoToggle = nearbySmallButton("Intent 自动化：已关闭", night);
        btnAutoToggle.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        btnAutoToggle.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { toggleAutomation(); }
        });
        box.addView(btnAutoToggle, slp);

        tvAutoState = new TextView(this);
        tvAutoState.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 10);
        tvAutoState.setTextColor(Color.parseColor(night ? "#E0E0E0" : "#424242"));
        box.addView(tvAutoState);

        box.setOnApplyWindowInsetsListener(new View.OnApplyWindowInsetsListener() {
            @Override public WindowInsets onApplyWindowInsets(View v, WindowInsets insets) {
                v.setPadding(dp(12), dp(8), dp(12), dp(10) + insets.getSystemWindowInsetBottom());
                return insets;
            }
        });
        // v1.9.12 BETA 面板内容过长，包进 ScrollView 让底部可上下滚动；
        // 限制最大高度为屏幕高度 - 140dp（顶部留给地图），gravity BOTTOM 保持底部浮层视觉。
        int maxH = (int) getResources().getDisplayMetrics().heightPixels - dp(140);
        if (maxH < dp(200)) maxH = dp(200); // 兜底，避免极小屏为负
        ScrollView betaSc = new ScrollView(this);
        betaSc.addView(box, new ScrollView.LayoutParams(MATCH_PARENT, WRAP_CONTENT));
        betaSc.setFillViewport(true);
        betaSc.setVerticalScrollBarEnabled(false);
        nearbyPanel = betaSc;
        FrameLayout.LayoutParams flp = new FrameLayout.LayoutParams(MATCH_PARENT, maxH);
        flp.gravity = Gravity.BOTTOM;
        rootHost.addView(betaSc, flp);
    }

    private void hideNearbyPanel() {
        stopNearbySession();
        nearbyPanelShowing = false;
        if (nearbyPanel != null) nearbyPanel.setVisibility(View.GONE);
    }

    private void stopNearbySession() {
        nearbyHandler.removeCallbacks(nearbyTick);
        nearbyBroadcasting = false;
        nearbyPeerCount = 0;
        lastNearbySentPayload = null;
        lastNearbySentAtMs = 0L;
        if (nearbyRadio != null) {
            try { nearbyRadio.stopBroadcast(); } catch (Throwable ignored) { }
            try { nearbyRadio.stopScan(); } catch (Throwable ignored) { }
        }
        if (mapView != null) mapView.clearNearbyArrows();
        if (btnNearbyToggle != null) btnNearbyToggle.setText("向周围广播：已关闭（点击开启）");
    }

    private void toggleNearbyBroadcast() {
        if (nearbyBroadcasting) {
            nearbyBroadcasting = false;
            lastNearbySentPayload = null;
            lastNearbySentAtMs = 0L;
            if (nearbyRadio != null) nearbyRadio.stopBroadcast();
            refreshNearbyUi();
            Toast.makeText(this, "已停止向周围广播", Toast.LENGTH_SHORT).show();
            return;
        }
        if (!NearbyRadio.hasPermissions(this)) {
            pendingNearbyAction = 2;
            requestPermissions(NearbyRadio.requiredPermissions(), REQ_NEARBY_PERMS);
            return;
        }
        enableNearbyBroadcast();
    }

    private void enableNearbyBroadcast() {
        if (nearbyRadio == null) nearbyRadio = new NearbyRadio(this);
        byte[] payload = currentNearbyPayload();
        String err = nearbyRadio.startBroadcast(payload, nearbyRadiusM);
        if (err != null) {
            nearbyBroadcasting = false;
            Toast.makeText(this, err, Toast.LENGTH_LONG).show();
            refreshNearbyUi();
            return;
        }
        nearbyBroadcasting = true;
        lastNearbySentPayload = payload;
        lastNearbySentAtMs = System.currentTimeMillis();
        RawLogger.write(this, "EVENT", "NEARBY_BROADCAST_ON|radius=" + nearbyRadiusM);
        refreshNearbyUi();
        Toast.makeText(this, "已开始向周围广播（半径 " + nearbyRadiusM + " 米，仅本页前台生效）",
                Toast.LENGTH_LONG).show();
    }

    private void pickNearbyRadius() {
        final int[] levels = NearbyRadio.RADIUS_LEVELS;
        String[] labels = new String[levels.length];
        for (int i = 0; i < levels.length; i++) {
            labels[i] = levels[i] + " 米" + (levels[i] == NearbyRadio.DEFAULT_RADIUS_M ? "（默认）" : "");
        }
        new AlertDialog.Builder(this)
                .setTitle("广播范围半径")
                .setItems(labels, new DialogInterface.OnClickListener() {
                    @Override public void onClick(DialogInterface d, int which) {
                        nearbyRadiusM = levels[which];
                        getSharedPreferences(PREF, MODE_PRIVATE).edit()
                                .putInt("nearby_radius_m", nearbyRadiusM).apply();
                        if (btnNearbyRadius != null) btnNearbyRadius.setText("范围：" + nearbyRadiusM + " 米");
                        Toast.makeText(MainActivity.this, "广播半径已设为 " + nearbyRadiusM
                                + " 米" + (nearbyBroadcasting ? "（几秒内自动生效）" : ""),
                                Toast.LENGTH_SHORT).show();
                        refreshNearbyUi();
                    }
                })
                .setNegativeButton("取消", null)
                .show();
    }

    private byte[] currentNearbyPayload() {
        SharedPreferences sp = getSharedPreferences(PREF, MODE_PRIVATE);
        String name = loadedData.accountName;
        if (name == null || name.trim().isEmpty()) name = sp.getString("account_name", "GPSHP 用户");
        double[] loc = myRecentLocation();
        double lat = loc[0], lon = loc[1];
        boolean hasLoc = TileMapView.isValidGeo(lat, lon);
        if (!hasLoc && loadedData.points != null && !loadedData.points.isEmpty()) {
            TrackPoint p = loadedData.points.get(loadedData.points.size() - 1);
            if (TileMapView.isValidGeo(p.lat, p.lon)) {
                lat = p.lat;
                lon = p.lon;
                hasLoc = true;
            }
        }
        int state = NearbyRadio.stateCode(tracking, paused);
        boolean hasBearing = tracking;
        return NearbyRadio.buildPayload(name, state, hasLoc, lat, lon,
                nearbyRadiusM, hasBearing, NearbyRadio.clampBearing(lastBearing));
    }

    /** 本机最近一次定位（与地图冷启动中心共用 gpshp_state 的 last_fix_lat/lon）。 */
    private double[] myRecentLocation() {
        double lat = Double.NaN, lon = Double.NaN;
        try {
            SharedPreferences sp = getSharedPreferences(PREF, MODE_PRIVATE);
            lat = Double.parseDouble(sp.getString("last_fix_lat", ""));
            lon = Double.parseDouble(sp.getString("last_fix_lon", ""));
        } catch (Throwable ignored) { }
        return new double[]{lat, lon};
    }

    private void refreshNearbyUi() {
        sNearbyBroadcasting = nearbyBroadcasting;
        sNearbyPeers = nearbyPeerCount;
        if (nearbyPanel == null || btnNearbyToggle == null) return;
        boolean night = isNightPref();
        btnNearbyToggle.setText(nearbyBroadcasting
                ? "向周围广播：已开启（点击关闭）" : "向周围广播：已关闭（点击开启）");
        btnNearbyToggle.setTextColor(nearbyBroadcasting ? Color.WHITE
                : Color.parseColor(night ? "#E0E0E0" : "#424242"));
        btnNearbyToggle.setBackgroundColor(nearbyBroadcasting ? Color.parseColor("#2E7D32")
                : Color.parseColor(night ? "#2C2C2C" : "#FFFFFF"));
        btnNearbyRadius.setText("范围：" + nearbyRadiusM + " 米");
        SharedPreferences sp = getSharedPreferences(PREF, MODE_PRIVATE);
        String name = loadedData.accountName;
        if (name == null || name.trim().isEmpty()) name = sp.getString("account_name", "GPSHP 用户");
        double[] loc = myRecentLocation();
        boolean hasLoc = TileMapView.isValidGeo(loc[0], loc[1]);
        String locText = hasLoc
                ? String.format(java.util.Locale.US, "%.5f, %.5f", loc[0], loc[1]) : "暂无最近定位";
        if (tvNearbyMy != null) {
            tvNearbyMy.setText("我的广播：" + name + " · "
                    + NearbyRadio.stateName(NearbyRadio.stateCode(tracking, paused))
                    + " · " + locText + " · 半径 " + nearbyRadiusM + " 米");
        }
        if (tvNearbyStatus != null) {
            String err = nearbyRadio == null ? "" : nearbyRadio.lastError();
            if (nearbyBroadcasting) {
                tvNearbyStatus.setText(nearbyRadio != null && nearbyRadio.isAdvertising()
                        ? "正在广播：蓝牙 BLE 广播中（仅本页前台时生效）"
                        : (err.isEmpty() ? "广播启动中…" : "广播未生效：" + err));
            } else {
                tvNearbyStatus.setText("广播未开启（默认关闭）；下方列表为扫描到的周围设备");
            }
        }
    }

    private void updateNearbyTick() {
        if (!nearbyPanelShowing || nearbyRadio == null) return;
        // 广播中：昵称 / 状态 / 位置 / 半径变化时刷新广播（最多 3 秒一次，避免频繁重启）
        if (nearbyBroadcasting) {
            byte[] payload = currentNearbyPayload();
            long now = System.currentTimeMillis();
            boolean changed = lastNearbySentPayload == null
                    || !java.util.Arrays.equals(payload, lastNearbySentPayload);
            if (changed && now - lastNearbySentAtMs >= 3000L) {
                String err = nearbyRadio.updateBroadcast(payload, nearbyRadiusM);
                if (err != null) {
                    nearbyBroadcasting = false;
                    Toast.makeText(this, err, Toast.LENGTH_LONG).show();
                } else {
                    lastNearbySentPayload = payload;
                    lastNearbySentAtMs = now;
                }
            }
        }
        double[] loc = myRecentLocation();
        boolean myHasLoc = TileMapView.isValidGeo(loc[0], loc[1]);
        List<NearbyRadio.Peer> peers = nearbyRadio.peers(loc[0], loc[1], myHasLoc);
        nearbyPeerCount = peers.size();
        if (tvNearbyPeers != null) {
            if (peers.isEmpty()) {
                tvNearbyPeers.setText("暂未发现周围的 GPSHP 设备。\n对方需开启「向周围广播」并处于其广播半径内。");
            } else {
                SpannableStringBuilder sb = new SpannableStringBuilder();
                for (int i = 0; i < peers.size(); i++) {
                    NearbyRadio.Peer p = peers.get(i);
                    if (i > 0) sb.append("\n");
                    int dotStart = sb.length();
                    sb.append("● ");
                    sb.setSpan(new ForegroundColorSpan(
                                    Color.HSVToColor(new float[]{p.hue, 0.9f, 0.95f})),
                            dotStart, sb.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                    sb.append(p.name).append(" · ").append(NearbyRadio.stateName(p.state))
                            .append(" · ").append(NearbyRadio.distanceLabel(p))
                            .append(" · 信号 ").append(String.valueOf(p.rssi)).append(" dBm");
                }
                tvNearbyPeers.setText(sb);
            }
        }
        if (tvNearbyTitle != null) {
            tvNearbyTitle.setText("周围的 GPSHP 设备（" + peers.size() + " 台，扫描中…）");
        }
        // 地图上显示彩色箭头（只画带位置的设备），箭头下面跟名字
        List<TileMapView.NearbyArrow> arrows = new ArrayList<>();
        for (NearbyRadio.Peer p : peers) {
            if (!p.hasLoc) continue;
            TileMapView.NearbyArrow a = new TileMapView.NearbyArrow();
            a.name = p.name;
            a.lat = p.lat;
            a.lon = p.lon;
            a.bearing = p.hasBearing ? p.bearingDeg : 0f;
            a.hue = p.hue;
            arrows.add(a);
        }
        if (mapView != null) mapView.setNearbyArrows(arrows);
        refreshNearbyUi();
    }

    // ===================== v1.9.3 实验性功能 · 插件系统（BETA，默认关闭） =====================

    /** 插件发现候选项（插件 App 在清单中声明 action = PluginApi.PLUGIN_DISCOVER_ACTION）。 */
    private static final class PluginCandidate {
        String pkg;
        String label;
        String sig;
        boolean authorized;
        int caps;
    }

    private void refreshPluginUi() {
        if (btnPluginToggle == null) return;
        boolean night = isNightPref();
        boolean on = PluginTrust.isSystemEnabled(this);
        btnPluginToggle.setText(on ? "插件系统：已开启（点击关闭）" : "插件系统：已关闭（点击开启）");
        btnPluginToggle.setTextColor(on ? Color.WHITE : Color.parseColor(night ? "#E0E0E0" : "#424242"));
        btnPluginToggle.setBackgroundColor(on ? Color.parseColor("#2E7D32")
                : Color.parseColor(night ? "#2C2C2C" : "#FFFFFF"));
        int n = PluginTrust.count(this);
        List<JsonPlugin.Plugin> js = JsonPlugin.installed(this);
        int enabledJson = 0;
        for (JsonPlugin.Plugin p : js) {
            if (JsonPlugin.isEnabledPref(this, p.id)) enabledJson++;
        }
        if (btnPluginManage != null) btnPluginManage.setText("插件列表（" + (js.size() + n) + "）");
        if (btnPluginJson != null) btnPluginJson.setText("JSON 插件（" + js.size() + "）");
        if (tvPluginState != null) {
            if (on) {
                tvPluginState.setText("网关 API 已开放：已授权第三方插件 " + n + " 个；内置 / JSON 插件 "
                        + js.size() + " 个（启用 " + enabledJson + " 个）。点「插件列表」查看完整列表、启用 / 停用与授权；点「JSON 插件」打开调试窗口或加载插件。");
            } else {
                tvPluginState.setText("API 已关闭：网关组件禁用；内置 / JSON 插件全部不启用。");
            }
        }
        if (tvBetaDir != null) {
            if (Experimental.masterEnabled(this)) {
                tvBetaDir.setVisibility(View.VISIBLE);
                tvBetaDir.setText("BETA 目录（与 data 同级）：GPSHP/BETA/，其中 plugins/ 放 JSON 插件文件。\n"
                        + "插件目录：" + BetaDir.locationDescription(this)
                        + "（放入 .json 后在「JSON 插件」里出现，点击即可加载）");
            } else {
                tvBetaDir.setVisibility(View.GONE);
            }
        }
        refreshExtUi();
    }

    private void togglePluginSystem() {
        if (PluginTrust.isSystemEnabled(this)) {
            PluginTrust.setEnabled(this, false);
            ExtApproval.syncState(this);
            // v1.9.4 插件系统关闭：立即收起调试浮窗，JSON 插件（含内置调试工具）不再启用
            hideDebugOverlay();
            refreshPluginUi();
            Toast.makeText(this, "插件系统已关闭：API 已禁用，已绑定插件的后续调用立即失效；调试工具与 JSON 插件已停用",
                    Toast.LENGTH_LONG).show();
            return;
        }
        new AlertDialog.Builder(this)
                .setTitle("开启插件系统（BETA）")
                .setMessage("开启后，只有你在「授权插件」里逐个授权的第三方 App 才能通过受控网关：\n\n"
                        + "· 读取记录状态摘要（不含坐标、不含轨迹文件）\n"
                        + "· 控制已开始的记录：暂停 / 继续 / 计圈 / 停止并保存\n\n"
                        + "同时启用默认安装的内置 JSON 插件「调试工具」（Activity 可移动调试窗口，"
                        + "显示本机底层全部采集信息：GNSS / 记录 / 全部传感器 / 系统权限 / 插件 / 原样日志），"
                        + "也可加载其他 JSON 声明式插件（不加载代码）。\n\n"
                        + "插件不能启动新记录，不能读取坐标或历史轨迹。关闭插件系统或实验性功能后网关组件立即禁用，所有调用被拒。")
                .setPositiveButton("开启", new DialogInterface.OnClickListener() {
                    @Override public void onClick(DialogInterface d, int which) {
                        PluginTrust.setEnabled(MainActivity.this, true);
                        refreshPluginUi();
                        Toast.makeText(MainActivity.this, "插件系统已开启：内置「调试工具」已启用，可在「JSON 插件」里打开",
                                Toast.LENGTH_LONG).show();
                    }
                })
                .setNegativeButton("取消", null)
                .show();
    }

    // ===================== v1.9.11 额外内容扩展（DEX，BETA，门槛最高） =====================

    // ===================== v1.9.13 声明式规则引擎 =====================

    private void toggleRules() {
        boolean on = Experimental.isEnabled(this, Experimental.ID_RULES);
        if (!on && !Experimental.masterEnabled(this)) {
            Toast.makeText(this, "请先开启实验性功能总开关", Toast.LENGTH_SHORT).show();
            return;
        }
        Experimental.setEnabled(this, Experimental.ID_RULES, !on);
        refreshRulesState();
        Toast.makeText(this, !on ? "规则引擎已开启（记录中自动评估）" : "规则引擎已关闭",
                Toast.LENGTH_SHORT).show();
    }

    private void refreshRulesState() {
        if (btnRulesToggle == null) return;
        boolean night = isNightPref();
        boolean on = Experimental.isEnabled(this, Experimental.ID_RULES);
        btnRulesToggle.setText(on ? "规则引擎：已开启（点击关闭）" : "规则引擎：已关闭（点击开启）");
        btnRulesToggle.setTextColor(on ? Color.WHITE : Color.parseColor(night ? "#E0E0E0" : "#424242"));
        btnRulesToggle.setBackgroundColor(on ? Color.parseColor("#2E7D32")
                : Color.parseColor(night ? "#2C2C2C" : "#FFFFFF"));
        if (tvRulesState != null) {
            if (on) {
                int n = 0;
                try { n = BetaDir.listRuleFiles(this).size(); } catch (Throwable ignored) { }
                tvRulesState.setText("规则目录：" + BetaDir.locationDescription(this)
                        + "/rules/\n已发现 " + n + " 个规则文件（.json）。记录开始时自动加载。");
            } else {
                tvRulesState.setText("规则文件放 GPSHP/BETA/plugins/rules/*.json");
            }
        }
        refreshV1916State();
    }

    // ===================== v1.9.16 卫星雷达 / 自动化出口 =====================

    private void toggleSky() {
        boolean on = Experimental.isEnabled(this, Experimental.ID_SKY);
        if (!on && !Experimental.masterEnabled(this)) {
            Toast.makeText(this, "请先开启实验性功能总开关", Toast.LENGTH_SHORT).show();
            return;
        }
        Experimental.setEnabled(this, Experimental.ID_SKY, !on);
        refreshV1916State();
        Toast.makeText(this, !on ? "卫星雷达已开启，点下方按钮打开 360° 雷达图"
                : "卫星雷达已关闭", Toast.LENGTH_SHORT).show();
    }

    private void toggleAutomation() {
        boolean on = Experimental.isEnabled(this, Experimental.ID_AUTOMATION);
        if (!on && !Experimental.masterEnabled(this)) {
            Toast.makeText(this, "请先开启实验性功能总开关", Toast.LENGTH_SHORT).show();
            return;
        }
        Experimental.setEnabled(this, Experimental.ID_AUTOMATION, !on);
        refreshV1916State();
        Toast.makeText(this, !on ? "Intent 自动化出口已开启" : "Intent 自动化出口已关闭",
                Toast.LENGTH_SHORT).show();
    }

    private void refreshV1916State() {
        if (btnSkyToggle == null) return;
        boolean night = isNightPref();
        boolean sky = Experimental.isEnabled(this, Experimental.ID_SKY);
        boolean auto = Experimental.isEnabled(this, Experimental.ID_AUTOMATION);
        btnSkyToggle.setText(sky ? "卫星雷达：已开启（点击关闭）" : "卫星雷达：已关闭（点击开启）");
        btnSkyToggle.setTextColor(sky ? Color.WHITE : Color.parseColor(night ? "#E0E0E0" : "#424242"));
        btnSkyToggle.setBackgroundColor(sky ? Color.parseColor("#2E7D32")
                : Color.parseColor(night ? "#2C2C2C" : "#FFFFFF"));
        if (btnSkyOpen != null) btnSkyOpen.setEnabled(sky);
        if (tvSkyState != null) {
            int n = TleStore.cachedSats(this).size();
            String ep = SdrNode.loadEndpoint(this);
            tvSkyState.setText("TLE 缓存 " + n + " 星 · Web SDR 节点 "
                    + (ep.isEmpty() ? "未配置" : ep)
                    + "\n快捷设置磁贴 / 桌面小组件可在下拉栏与桌面一键开始、暂停、继续。");
        }
        btnAutoToggle.setText(auto ? "Intent 自动化：已开启（点击关闭）" : "Intent 自动化：已关闭（点击开启）");
        btnAutoToggle.setTextColor(auto ? Color.WHITE : Color.parseColor(night ? "#E0E0E0" : "#424242"));
        btnAutoToggle.setBackgroundColor(auto ? Color.parseColor("#2E7D32")
                : Color.parseColor(night ? "#2C2C2C" : "#FFFFFF"));
        if (tvAutoState != null) {
            tvAutoState.setText(auto
                    ? "am broadcast -a com.gpshp.tracker.action.AUTO_START -p com.gpshp.tracker"
                    : "默认关闭；快捷磁贴与小组件无需开启本项即可使用。");
        }
    }

    private void refreshExtUi() {
        if (btnExtPlugin == null) return;
        boolean night = isNightPref();
        boolean pluginOn = ExtApproval.isPluginApproved(this);
        boolean execOn = ExtApproval.isExecApproved(this);
        boolean ready = ExtApproval.isSystemReady(this);
        btnExtPlugin.setText(ExtApproval.pluginApprovedLabel(pluginOn));
        btnExtPlugin.setTextColor(pluginOn ? Color.WHITE : Color.parseColor(night ? "#E0E0E0" : "#424242"));
        btnExtPlugin.setBackgroundColor(pluginOn ? Color.parseColor("#B71C1C")
                : Color.parseColor(night ? "#2C2C2C" : "#FFFFFF"));
        btnExtExec.setText(ExtApproval.execApprovedLabel(execOn));
        btnExtExec.setTextColor(execOn ? Color.WHITE : Color.parseColor(night ? "#E0E0E0" : "#424242"));
        btnExtExec.setBackgroundColor(execOn ? Color.parseColor("#B71C1C")
                : Color.parseColor(night ? "#2C2C2C" : "#FFFFFF"));
        btnExtExec.setEnabled(pluginOn);
        int n = extDexCount();
        if (btnExtManage != null) {
            btnExtManage.setText("扩展插件（" + n + "）");
            btnExtManage.setEnabled(ready);
        }
        if (tvExtState != null) {
            if (!PluginTrust.isSystemEnabled(this)) {
                tvExtState.setText("需先开启「插件系统」才能使用扩展功能。");
            } else if (!pluginOn) {
                tvExtState.setText("层3 未开：开启「可额外扩展插件批准」后才能开启执行批准。");
            } else if (!execOn) {
                tvExtState.setText("层4 未开：开启「额外内容插件执行命令批准」后才能加载扩展插件。");
            } else {
                tvExtState.setText("扩展功能已就绪：可加载 .dex 扩展插件（GPSHP/BETA/plugins/ext/）。");
            }
        }
        refreshRulesState();
    }

    private void toggleExtPlugin() {
        if (ExtApproval.isPluginApproved(this)) {
            ExtApproval.setPluginApproved(this, false);
            refreshExtUi();
            Toast.makeText(this, "已关闭「可额外扩展插件批准」（层4 联动关闭）", Toast.LENGTH_SHORT).show();
            return;
        }
        if (!PluginTrust.isSystemEnabled(this)) {
            Toast.makeText(this, "需先开启「插件系统」", Toast.LENGTH_SHORT).show();
            return;
        }
        new AlertDialog.Builder(this)
                .setTitle("开启「可额外扩展插件批准」")
                .setMessage("开启后才能进一步开启「额外内容插件执行命令批准」，并加载 .dex 扩展插件。\n\n"
                        + "DEX 扩展插件可执行任意代码，不受官方可控。")
                .setPositiveButton("开启", new DialogInterface.OnClickListener() {
                    @Override public void onClick(DialogInterface d, int w) {
                        ExtApproval.setPluginApproved(MainActivity.this, true);
                        refreshExtUi();
                        Toast.makeText(MainActivity.this, "已开启层3；可继续开启层4", Toast.LENGTH_SHORT).show();
                    }
                })
                .setNegativeButton("取消", null)
                .show();
    }

    private void toggleExtExec() {
        if (ExtApproval.isExecApproved(this)) {
            ExtApproval.setExecApproved(this, false);
            refreshExtUi();
            Toast.makeText(this, "已关闭「额外内容插件执行命令批准」", Toast.LENGTH_SHORT).show();
            return;
        }
        if (!ExtApproval.isPluginApproved(this)) {
            Toast.makeText(this, "需先开启「可额外扩展插件批准」", Toast.LENGTH_SHORT).show();
            return;
        }
        // 开启前先弹风险警告，用户确认后才真正写入
        ExtWarnDialog.show(this, new Runnable() {
            @Override public void run() {
                ExtApproval.setExecApproved(MainActivity.this, true);
                refreshExtUi();
                Toast.makeText(MainActivity.this, "已开启层4：可加载扩展插件", Toast.LENGTH_SHORT).show();
            }
        }, new Runnable() {
            @Override public void run() {
                refreshExtUi();
            }
        });
    }

    private File extPluginsDir() {
        return new File(BetaDir.pluginsDir(), "ext");
    }

    private int extDexCount() {
        if (!TrackStore.hasDirectAccess(this)) return 0;
        File dir = extPluginsDir();
        File[] fs = dir.isDirectory() ? dir.listFiles() : null;
        if (fs == null) return 0;
        int n = 0;
        for (File f : fs) {
            if (f.isFile() && ExtLoader.idFromFileName(f.getName()) != null) n++;
        }
        return n;
    }

    private void showExtManageDialog() {
        if (!ExtApproval.isSystemReady(this)) {
            Toast.makeText(this, "扩展功能未启用（需 5 层开关全开）", Toast.LENGTH_LONG).show();
            return;
        }
        if (!TrackStore.hasDirectAccess(this)) {
            new AlertDialog.Builder(this)
                    .setTitle("扩展插件")
                    .setMessage("当前存储模式不支持直接读取扩展插件目录。\n\n"
                            + "请授予存储权限或「所有文件访问」权限后重试。")
                    .setPositiveButton("确定", null)
                    .show();
            return;
        }
        File dir = extPluginsDir();
        File[] fs = dir.isDirectory() ? dir.listFiles() : null;
        final java.util.List<File> dexes = new java.util.ArrayList<>();
        if (fs != null) {
            for (File f : fs) {
                if (f.isFile() && ExtLoader.idFromFileName(f.getName()) != null) dexes.add(f);
            }
        }
        if (dexes.isEmpty()) {
            new AlertDialog.Builder(this)
                    .setTitle("扩展插件")
                    .setMessage("BETA/plugins/ext/ 目录下没有合法的 .dex 文件。\n\n"
                            + "把扩展插件 .dex 放到：\n" + dir.getAbsolutePath()
                            + "\n（文件名需小写字母开头，a-z 0-9 _，.dex 结尾）")
                    .setPositiveButton("确定", null)
                    .show();
            return;
        }
        final String[] items = new String[dexes.size()];
        for (int i = 0; i < dexes.size(); i++) {
            File f = dexes.get(i);
            String id = ExtLoader.idFromFileName(f.getName());
            boolean granted = ExtGrant.grantFor(this, id) != null;
            items[i] = id + (granted ? " · 已授权" : " · 未授权");
        }
        new AlertDialog.Builder(this)
                .setTitle("扩展插件（" + dexes.size() + "）")
                .setItems(items, new DialogInterface.OnClickListener() {
                    @Override public void onClick(DialogInterface d, int which) {
                        showExtDetail(dexes.get(which));
                    }
                })
                .setPositiveButton("确定", null)
                .show();
    }

    private void showExtDetail(final File dexFile) {
        final String id = ExtLoader.idFromFileName(dexFile.getName());
        if (id == null) return;
        final byte[] bytes;
        final String sha;
        try {
            bytes = ExtLoader.readDex(dexFile);
            sha = ExtGrant.fingerprint(bytes);
        } catch (Throwable t) {
            new AlertDialog.Builder(this)
                    .setTitle(id)
                    .setMessage("读取失败：" + t.getMessage())
                    .setPositiveButton("确定", null)
                    .show();
            return;
        }
        if (sha.isEmpty()) {
            Toast.makeText(this, "指纹计算失败", Toast.LENGTH_SHORT).show();
            return;
        }
        ExtGrant.Grant g = ExtGrant.grantFor(this, id);
        final boolean granted = ExtGrant.grantUsable(g, sha);
        String[] meta = ExtGrant.metaFor(this, id);
        final String name = meta != null && meta.length > 1 && !meta[1].isEmpty() ? meta[1] : id;
        String ver = meta != null && meta.length > 2 && !meta[2].isEmpty() ? meta[2] : "1.0";
        String msg = "文件：" + dexFile.getName() + "\n"
                + "id：" + id + "\n"
                + "名称：" + name + "\n"
                + "版本：" + ver + "\n"
                + "大小：" + dexFile.length() + " B\n"
                + "指纹：" + PluginTrust.shortSig(sha) + "…\n"
                + "授权：" + (granted ? "已授权（指纹一致）" : (g != null ? "已失效（.dex 内容已变）" : "未授权"));
        new AlertDialog.Builder(this)
                .setTitle("扩展插件 · " + id)
                .setMessage(msg)
                .setPositiveButton(granted ? "撤销授权" : "授权加载", new DialogInterface.OnClickListener() {
                    @Override public void onClick(DialogInterface d, int w) {
                        if (granted) {
                            ExtGrant.revoke(MainActivity.this, id);
                            Toast.makeText(MainActivity.this, "已撤销「" + id + "」授权", Toast.LENGTH_SHORT).show();
                        } else {
                            ExtGrant.authorize(MainActivity.this, id, sha);
                            Toast.makeText(MainActivity.this, "已授权「" + id + "」（绑定 .dex 指纹）", Toast.LENGTH_SHORT).show();
                        }
                        refreshExtUi();
                    }
                })
                .setNeutralButton("打开终端", new DialogInterface.OnClickListener() {
                    @Override public void onClick(DialogInterface d, int w) {
                        if (!granted) {
                            Toast.makeText(MainActivity.this, "请先授权后再打开终端", Toast.LENGTH_SHORT).show();
                            return;
                        }
                        // v1.9.14 启动 ShellActivity 终端窗口，由 Activity 自行 ExtLoader.load
                        android.content.Intent si = new android.content.Intent(MainActivity.this, ShellActivity.class)
                                .putExtra(ShellActivity.EXTRA_DEX_PATH, dexFile.getAbsolutePath())
                                .putExtra(ShellActivity.EXTRA_PLUGIN_ID, id)
                                .putExtra(ShellActivity.EXTRA_PLUGIN_NAME, name);
                        startActivity(si);
                    }
                })
                .setNegativeButton("关闭", null)
                .show();
    }

    /** v1.9.13 扩展插件命令执行弹窗：输入命令 → onCommand → 显示结果，可继续或卸载。 */
    private void showExtCommandDialog(final IGpshpExtension ext, final GpshpHostImpl host, final String id) {
        final android.widget.EditText et = new android.widget.EditText(this);
        et.setHint("输入命令（如 help / status / all）");
        new AlertDialog.Builder(this)
                .setTitle("扩展命令 · " + id)
                .setView(et)
                .setPositiveButton("执行", new DialogInterface.OnClickListener() {
                    @Override public void onClick(DialogInterface d, int w) {
                        String line = et.getText().toString().trim();
                        if (line.isEmpty()) return;
                        String[] parts = line.split("\\s+", 3);
                        String cmd = parts[0];
                        String[] args;
                        if (parts.length == 3) args = new String[]{parts[1], parts[2]};
                        else if (parts.length == 2) args = new String[]{parts[1]};
                        else args = new String[0];
                        String result;
                        try { result = ext.onCommand(cmd, args); }
                        catch (Throwable t) { result = "异常：" + t.getMessage(); }
                        new AlertDialog.Builder(MainActivity.this)
                                .setTitle("结果")
                                .setMessage(result == null ? "(null)" : result)
                                .setPositiveButton("继续", new DialogInterface.OnClickListener() {
                                    @Override public void onClick(DialogInterface d2, int w2) {
                                        showExtCommandDialog(ext, host, id);
                                    }
                                })
                                .setNegativeButton("卸载", new DialogInterface.OnClickListener() {
                                    @Override public void onClick(DialogInterface d2, int w2) {
                                        try { ext.onUnload(); } catch (Throwable ignored) { }
                                        host.invalidate();
                                        Toast.makeText(MainActivity.this, "已卸载 " + id, Toast.LENGTH_SHORT).show();
                                    }
                                })
                                .show();
                    }
                })
                .setNegativeButton("卸载", new DialogInterface.OnClickListener() {
                    @Override public void onClick(DialogInterface d, int w) {
                        try { ext.onUnload(); } catch (Throwable ignored) { }
                        host.invalidate();
                        Toast.makeText(MainActivity.this, "已卸载 " + id, Toast.LENGTH_SHORT).show();
                    }
                })
                .show();
    }

    /** 扫描已安装的第三方插件 App（声明 action = PluginApi.PLUGIN_DISCOVER_ACTION）。 */
    private List<PluginCandidate> scanPluginCandidates() {
        List<PluginCandidate> list = new ArrayList<>();
        try {
            PackageManager pm = getPackageManager();
            Intent probe = new Intent(PluginApi.PLUGIN_DISCOVER_ACTION);
            List<ResolveInfo> ris = pm.queryIntentActivities(probe, 0);
            HashSet<String> seen = new HashSet<>();
            if (ris != null) {
                for (ResolveInfo ri : ris) {
                    if (ri == null || ri.activityInfo == null) continue;
                    String pkg = ri.activityInfo.packageName;
                    if (pkg == null || pkg.equals(getPackageName()) || !seen.add(pkg)) continue;
                    if (!PluginApi.isValidPackageName(pkg)) continue;
                    String sig = PluginTrust.signingSha256(this, pkg);
                    if (sig.isEmpty()) continue;
                    PluginCandidate c = new PluginCandidate();
                    c.pkg = pkg;
                    c.label = String.valueOf(ri.loadLabel(pm));
                    c.sig = sig;
                    PluginTrust.Grant g = PluginTrust.grantFor(this, pkg);
                    c.authorized = PluginTrust.grantUsable(g, sig);
                    c.caps = c.authorized ? g.caps : 0;
                    list.add(c);
                }
            }
        } catch (Throwable t) {
            RawLogger.error(this, "PLUGIN_SCAN", t);
        }
        return list;
    }

    private TextView pluginSectionHeader(String text, int color) {
        TextView tv = new TextView(this);
        tv.setText(text);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        tv.setTypeface(null, Typeface.BOLD);
        tv.setTextColor(color);
        tv.setPadding(0, dp(10), 0, dp(3));
        return tv;
    }

    private LinearLayout pluginListRow(String title, String subtitle, String action, boolean active,
                                       boolean night, int cMain, int cSub, int cAccent,
                                       View.OnClickListener click) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setBackgroundColor(Color.parseColor(night ? "#2C2C2C" : "#F1F1F1"));
        row.setPadding(dp(10), dp(8), dp(10), dp(8));
        row.setClickable(true);
        row.setOnClickListener(click);

        LinearLayout texts = new LinearLayout(this);
        texts.setOrientation(LinearLayout.VERTICAL);
        TextView tvTitle = new TextView(this);
        tvTitle.setText(title);
        tvTitle.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
        tvTitle.setTypeface(null, Typeface.BOLD);
        tvTitle.setTextColor(cMain);
        tvTitle.setSingleLine(true);
        tvTitle.setEllipsize(TextUtils.TruncateAt.END);
        texts.addView(tvTitle);
        TextView tvSub = new TextView(this);
        tvSub.setText(subtitle);
        tvSub.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11);
        tvSub.setTextColor(cSub);
        tvSub.setLineSpacing(0f, 1.1f);
        texts.addView(tvSub);
        row.addView(texts, new LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f));

        TextView tvAct = new TextView(this);
        tvAct.setText(action + " ›");
        tvAct.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        tvAct.setTextColor(active ? cAccent : cSub);
        tvAct.setPadding(dp(10), 0, 0, 0);
        row.addView(tvAct);

        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT);
        lp.setMargins(0, dp(3), 0, 0);
        row.setLayoutParams(lp);
        return row;
    }

    /** v1.9.6 插件列表：内置 / JSON 插件（启用、停用）+ 第三方插件 App（逐个授权）。 */
    private void showPluginManageDialog() {
        final List<PluginCandidate> candidates = scanPluginCandidates();
        final List<JsonPlugin.Plugin> js = JsonPlugin.installed(this);
        final boolean night = isNightPref();
        final int cMain = Color.parseColor(night ? "#F5F5F5" : "#212121");
        final int cSub = Color.parseColor(night ? "#BDBDBD" : "#616161");
        final int cSection = Color.parseColor(night ? "#FFCC80" : "#8D4E00");
        final int cAccent = Color.parseColor(night ? "#81D4FA" : "#1565C0");
        final AlertDialog[] holder = new AlertDialog[1];
        final boolean systemOn = PluginTrust.isSystemEnabled(this);

        LinearLayout body = new LinearLayout(this);
        body.setOrientation(LinearLayout.VERTICAL);
        body.setPadding(dp(16), dp(4), dp(16), dp(8));

        TextView intro = new TextView(this);
        intro.setText("内置 / JSON 插件可直接启用或停用；第三方插件 App 需在此逐个授权后，才能通过受控网关读取记录状态摘要（不含坐标、不含轨迹）并控制已开始的记录。");
        intro.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        intro.setTextColor(cSub);
        intro.setLineSpacing(0f, 1.15f);
        body.addView(intro);

        // ---------- 分节一：内置 / JSON 插件 ----------
        int enabledJson = 0;
        for (JsonPlugin.Plugin p : js) {
            if (JsonPlugin.isEnabledPref(this, p.id)) enabledJson++;
        }
        body.addView(pluginSectionHeader("内置 / JSON 插件（" + js.size() + " 个 · 启用 "
                + (systemOn ? enabledJson : 0) + " 个）", cSection));
        if (js.isEmpty()) {
            TextView none = new TextView(this);
            none.setText("没有可用的 JSON 插件。");
            none.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
            none.setTextColor(cSub);
            body.addView(none);
        }
        for (final JsonPlugin.Plugin p : js) {
            boolean enabled = JsonPlugin.isEnabled(this, p.id);
            String sub = (p.builtin ? "内置" : "已加载") + " · type=" + p.type + " · v" + p.version + " · "
                    + (JsonPlugin.TYPE_DEBUG.equals(p.type)
                    ? "Activity 可移动调试窗口（底层全部采集信息）"
                    : (JsonPlugin.TYPE_CONTROL.equals(p.type)
                    ? "受控面板（状态摘要 + 控制，需逐项授权）" : "应用内声明浮窗（白名单字段）"));
            body.addView(pluginListRow(p.name, sub,
                    enabled ? "已启用" : "已停用", enabled, night, cMain, cSub, cAccent,
                    new View.OnClickListener() {
                        @Override public void onClick(View v) {
                            if (holder[0] != null) holder[0].dismiss();
                            showJsonPluginSettings(p);
                        }
                    }));
        }

        // ---------- 分节二：第三方插件 App · 受控网关 ----------
        body.addView(pluginSectionHeader("第三方插件 App · 受控网关（已授权 "
                + PluginTrust.count(this) + " 个）", cSection));
        if (candidates.isEmpty()) {
            TextView hint = new TextView(this);
            hint.setText("未发现已安装的第三方插件 App。\n"
                    + "插件 App 需在清单中声明：\n"
                    + "action = " + PluginApi.PLUGIN_DISCOVER_ACTION + "\n"
                    + "安装后点下方「刷新」即可出现在此列表里并逐个授权。\n"
                    + "授权按「包名 + 签名证书」绑定；插件换签名后授权自动失效。协议见开源目录 PLUGIN_API.md。");
            hint.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
            hint.setTextColor(cSub);
            hint.setLineSpacing(0f, 1.15f);
            hint.setPadding(0, dp(4), 0, dp(6));
            body.addView(hint);
        } else {
            for (final PluginCandidate c : candidates) {
                String sub = c.pkg + " · 证书 " + PluginTrust.shortSig(c.sig);
                String act = c.authorized ? "已授权：" + PluginApi.capsSummary(c.caps) : "未授权";
                body.addView(pluginListRow(c.label, sub, act, c.authorized, night, cMain, cSub, cAccent,
                        new View.OnClickListener() {
                            @Override public void onClick(View v) {
                                if (holder[0] != null) holder[0].dismiss();
                                showPluginCapDialog(c);
                            }
                        }));
            }
        }

        ScrollView sc = new ScrollView(this);
        sc.addView(body, new ScrollView.LayoutParams(MATCH_PARENT, WRAP_CONTENT));
        AlertDialog.Builder b = new AlertDialog.Builder(this)
                .setTitle("插件列表 · " + Experimental.BADGE)
                .setView(sc)
                .setPositiveButton("刷新", new DialogInterface.OnClickListener() {
                    @Override public void onClick(DialogInterface d, int which) {
                        showPluginManageDialog();
                    }
                })
                .setNegativeButton("关闭", null);
        if (PluginTrust.count(this) > 0) {
            b.setNeutralButton("撤销全部授权", new DialogInterface.OnClickListener() {
                @Override public void onClick(DialogInterface d, int which) {
                    PluginTrust.revokeAll(MainActivity.this);
                    refreshPluginUi();
                    Toast.makeText(MainActivity.this, "已撤销全部第三方插件授权", Toast.LENGTH_SHORT).show();
                }
            });
        }
        holder[0] = b.show();
    }

    /** v1.9.6 单个 JSON 插件的详情 / 启用 / 停用 / 打开。 */
    private void showJsonPluginSettings(final JsonPlugin.Plugin p) {
        if (p == null) return;
        final boolean enabled = JsonPlugin.isEnabled(this, p.id);
        final boolean isDebug = JsonPlugin.TYPE_DEBUG.equals(p.type);
        final boolean isControl = JsonPlugin.TYPE_CONTROL.equals(p.type);
        StringBuilder msg = new StringBuilder();
        msg.append("来源：").append(p.builtin ? "内置（默认安装）" : "用户加载的 JSON 插件")
                .append("\nid：").append(p.id)
                .append("\n版本：").append(p.version)
                .append("\n类型：").append(p.type)
                .append(isDebug ? "（Activity 可移动调试窗口，显示底层全部采集信息）"
                        : (isControl ? "（受控面板：状态摘要 + 控制已开始的记录，需逐项授权）"
                        : "（应用内声明浮窗，白名单字段）"))
                .append("\n标题：").append(p.title)
                .append("\n刷新间隔：").append(p.refreshMs).append(" ms");
        if (isControl) {
            msg.append("\n申请能力：").append(JsonPlugin.capsSummary(p.requestCaps))
                    .append("\n可执行动作：").append(JsonPlugin.actionsSummary(p.actions))
                    .append("\n内容指纹：").append(PluginTrust.shortSig(JsonPlugin.fingerprint(p)));
            JsonPlugin.Grant jg = JsonPlugin.grantFor(this, p.id);
            if (JsonPlugin.isGranted(this, p)) {
                msg.append("\n授权：已授权（").append(JsonPlugin.capsSummary(jg.caps)).append("）");
            } else if (jg != null) {
                msg.append("\n授权：已失效（插件内容已变化，需重新授权）");
            } else {
                msg.append("\n授权：未授权（打开时需逐项确认授权）");
            }
        }
        if (!isDebug && p.fields.length > 0) {
            msg.append("\n字段（").append(p.fields.length).append("）：")
                    .append(TextUtils.join(" / ", p.fields));
        }
        msg.append("\n状态：").append(JsonPlugin.enabledLabel(enabled));
        if (!enabled) {
            msg.append("\n\n已停用：不会自动打开，也不出现在「JSON 插件」的可打开列表里；"
                    + "若调试窗口或声明浮窗正在显示，停用后会立即关闭。");
        }
        msg.append("\n\n声明式 JSON 插件，不加载任何代码、不申请新权限。");

        AlertDialog.Builder b = new AlertDialog.Builder(this)
                .setTitle(p.name)
                .setMessage(msg.toString())
                .setNegativeButton("关闭", null);
        if (!enabled) {
            b.setPositiveButton("启用", new DialogInterface.OnClickListener() {
                @Override public void onClick(DialogInterface d, int which) {
                    if (JsonPlugin.setEnabled(MainActivity.this, p.id, true)) {
                        refreshPluginUi();
                        Toast.makeText(MainActivity.this, "已启用「" + p.name + "」", Toast.LENGTH_SHORT).show();
                    } else {
                        Toast.makeText(MainActivity.this, "启用失败：插件系统未开启", Toast.LENGTH_SHORT).show();
                    }
                }
            });
        } else {
            b.setPositiveButton(isDebug ? "打开调试窗口"
                            : (isControl ? "打开受控面板" : "打开声明浮窗"),
                    new DialogInterface.OnClickListener() {
                        @Override public void onClick(DialogInterface d, int which) {
                            openJsonPlugin(p);
                        }
                    });
            b.setNeutralButton("停用", new DialogInterface.OnClickListener() {
                @Override public void onClick(DialogInterface d, int which) {
                    if (JsonPlugin.setEnabled(MainActivity.this, p.id, false)) {
                        if (debugOverlayShowing && debugOverlayPlugin != null
                                && p.id.equals(debugOverlayPlugin.id)) {
                            hideDebugOverlay();
                        }
                        refreshPluginUi();
                        Toast.makeText(MainActivity.this, "已停用「" + p.name + "」",
                                Toast.LENGTH_SHORT).show();
                    } else {
                        Toast.makeText(MainActivity.this, "停用失败：插件系统未开启",
                                Toast.LENGTH_SHORT).show();
                    }
                }
            });
        }
        b.show();
    }

    private void showPluginCapDialog(final PluginCandidate c) {
        final String[] capLabels = {
                "读取记录状态摘要（不含坐标）",
                "控制已开始的记录（暂停 / 继续 / 计圈 / 停止）"
        };
        final boolean[] checked = new boolean[]{
                c.authorized && (c.caps & PluginApi.CAP_STATUS) != 0,
                c.authorized && (c.caps & PluginApi.CAP_CONTROL) != 0
        };
        if (!c.authorized) checked[0] = true; // 默认只勾选只读状态，控制能力需用户手动勾选
        AlertDialog.Builder b = new AlertDialog.Builder(this)
                .setTitle(c.label)
                .setMessage("包名：" + c.pkg + "\n签名指纹（SHA-256 前 16 位）：" + PluginTrust.shortSig(c.sig)
                        + "\n\n授权绑定此签名；插件更新换签名后授权自动失效。"
                        + "插件系统关闭时，下面这些能力全部不可用。")
                .setMultiChoiceItems(capLabels, checked, new DialogInterface.OnMultiChoiceClickListener() {
                    @Override public void onClick(DialogInterface d, int which, boolean isChecked) {
                        checked[which] = isChecked;
                    }
                })
                .setPositiveButton("保存授权", new DialogInterface.OnClickListener() {
                    @Override public void onClick(DialogInterface d, int which) {
                        int mask = (checked[0] ? PluginApi.CAP_STATUS : 0)
                                | (checked[1] ? PluginApi.CAP_CONTROL : 0);
                        if (mask == 0) {
                            PluginTrust.revoke(MainActivity.this, c.pkg);
                            Toast.makeText(MainActivity.this, "未勾选任何能力，已撤销该插件授权",
                                    Toast.LENGTH_LONG).show();
                        } else if (PluginTrust.authorize(MainActivity.this, c.pkg, c.sig, mask)) {
                            Toast.makeText(MainActivity.this,
                                    "已授权「" + c.label + "」：" + PluginApi.capsSummary(mask),
                                    Toast.LENGTH_LONG).show();
                        } else {
                            Toast.makeText(MainActivity.this, "授权失败：无法读取插件签名", Toast.LENGTH_LONG).show();
                        }
                        refreshPluginUi();
                    }
                })
                .setNegativeButton("取消", null);
        if (c.authorized) {
            b.setNeutralButton("撤销授权", new DialogInterface.OnClickListener() {
                @Override public void onClick(DialogInterface d, int which) {
                    PluginTrust.revoke(MainActivity.this, c.pkg);
                    refreshPluginUi();
                    Toast.makeText(MainActivity.this, "已撤销「" + c.label + "」的授权", Toast.LENGTH_SHORT).show();
                }
            });
        }
        b.show();
    }

    // ===================== v1.9.4 插件系统 · JSON 声明式插件（内置「调试工具」） =====================

    /** v1.9.9 JSON 插件列表：自定义滚动列表（已安装插件 / BETA/plugins 发现 / 加载与移除入口）。 */
    private void showJsonPluginDialog() {
        if (!PluginTrust.isSystemEnabled(this)) {
            new AlertDialog.Builder(this)
                    .setTitle("JSON 插件 · " + Experimental.BADGE)
                    .setMessage("插件系统未开启。\n\n内置插件「调试工具」默认已安装，但在插件系统关闭状态下不启用；已加载的 JSON 插件同样不启用。\n\n请先开启「插件系统」。")
                    .setPositiveButton("去开启", new DialogInterface.OnClickListener() {
                        @Override public void onClick(DialogInterface d, int which) { togglePluginSystem(); }
                    })
                    .setNegativeButton("关闭", null)
                    .show();
            return;
        }
        final List<JsonPlugin.Plugin> list = JsonPlugin.installed(this);
        final List<JsonPlugin.Plugin> users = new ArrayList<>();
        for (JsonPlugin.Plugin p : list) {
            if (!p.builtin) users.add(p);
        }
        final List<BetaDir.Entry> folder = BetaDir.listJsonPlugins(this);
        final boolean night = isNightPref();
        final int cMain = Color.parseColor(night ? "#F5F5F5" : "#212121");
        final int cSub = Color.parseColor(night ? "#BDBDBD" : "#616161");
        final int cSection = Color.parseColor(night ? "#FFCC80" : "#8D4E00");
        final int cAccent = Color.parseColor(night ? "#81D4FA" : "#1565C0");
        final AlertDialog[] holder = new AlertDialog[1];

        LinearLayout body = new LinearLayout(this);
        body.setOrientation(LinearLayout.VERTICAL);
        body.setPadding(dp(16), dp(4), dp(16), dp(8));

        TextView intro = new TextView(this);
        intro.setText("声明式 JSON 插件：不加载代码、不申请新权限。\n"
                + "· debug：Activity 可移动调试窗口（底层全部采集信息）\n"
                + "· overlay：按白名单字段显示应用内声明浮窗\n"
                + "· control：受控面板（状态摘要 + 暂停 / 继续 / 计圈 / 停止），需逐项授权，授权绑定 JSON 内容指纹\n"
                + "BETA 插件目录：" + BetaDir.locationDescription(this));
        intro.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11);
        intro.setTextColor(cSub);
        intro.setLineSpacing(0f, 1.15f);
        body.addView(intro);

        // ---------- 分节一：已安装 JSON 插件 ----------
        body.addView(pluginSectionHeader("已安装的 JSON 插件（" + list.size() + " 个）", cSection));
        if (list.isEmpty()) {
            TextView none = new TextView(this);
            none.setText("没有已安装的 JSON 插件。");
            none.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
            none.setTextColor(cSub);
            body.addView(none);
        }
        for (final JsonPlugin.Plugin p : list) {
            boolean isDebugWindow = JsonPlugin.TYPE_DEBUG.equals(p.type);
            boolean isControl = JsonPlugin.TYPE_CONTROL.equals(p.type);
            boolean open = debugOverlayShowing && debugOverlayPlugin != null
                    && debugOverlayPlugin.id.equals(p.id);
            boolean enabled = JsonPlugin.isEnabled(this, p.id);
            String sub = (p.builtin ? "内置" : "已加载") + " · type=" + p.type + " · v" + p.version
                    + " · " + (isDebugWindow ? "Activity 可移动调试窗口"
                    : (isControl ? "受控面板（需逐项授权）" : "应用内声明浮窗"));
            String act;
            boolean active;
            if (!enabled) {
                act = "已停用";
                active = false;
            } else if (isDebugWindow) {
                act = "打开";
                active = true;
            } else if (isControl) {
                boolean granted = JsonPlugin.isGranted(this, p);
                act = granted ? "打开" : "打开（需授权）";
                active = granted;
            } else {
                act = open ? "浮窗已打开" : "打开浮窗";
                active = true;
            }
            body.addView(pluginListRow(p.name, sub, act, active, night, cMain, cSub, cAccent,
                    new View.OnClickListener() {
                        @Override public void onClick(View v) {
                            if (holder[0] != null) holder[0].dismiss();
                            if (!JsonPlugin.isEnabled(MainActivity.this, p.id)) {
                                showJsonPluginSettings(p);
                            } else {
                                toggleJsonPlugin(p);
                            }
                        }
                    }));
        }

        // ---------- 分节二：BETA/plugins 发现的文件 ----------
        body.addView(pluginSectionHeader("BETA/plugins 发现的文件（" + folder.size() + " 个）", cSection));
        if (folder.isEmpty()) {
            TextView hint = new TextView(this);
            hint.setText("把 .json 插件文件放进 BETA 插件目录后，重新打开本列表即可在此看到并点击加载。\n"
                    + "目录：" + BetaDir.locationDescription(this));
            hint.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
            hint.setTextColor(cSub);
            hint.setLineSpacing(0f, 1.15f);
            hint.setPadding(0, dp(2), 0, dp(4));
            body.addView(hint);
        } else {
            for (final BetaDir.Entry e : folder) {
                JsonPlugin.Result fr = JsonPlugin.parse(e.content);
                String sub = fr.ok()
                        ? fr.plugin.name + " v" + fr.plugin.version + " · type=" + fr.plugin.type
                        : "无效：" + fr.error;
                body.addView(pluginListRow(e.name, sub, fr.ok() ? "加载" : "查看错误",
                        fr.ok(), night, cMain, cSub, cAccent,
                        new View.OnClickListener() {
                            @Override public void onClick(View v) {
                                if (holder[0] != null) holder[0].dismiss();
                                handleBetaFolderPlugin(e);
                            }
                        }));
            }
        }

        // ---------- 分节三：加载 / 移除入口 ----------
        body.addView(pluginSectionHeader("加载 / 移除", cSection));
        body.addView(pluginListRow("＋ 加载 JSON 插件文件…",
                "通过系统文件选择器选择 .json（首部必须是对象，gpshp_plugin = 1）",
                "选择", true, night, cMain, cSub, cAccent,
                new View.OnClickListener() {
                    @Override public void onClick(View v) {
                        if (holder[0] != null) holder[0].dismiss();
                        pickJsonPluginFile();
                    }
                }));
        if (!users.isEmpty()) {
            body.addView(pluginListRow("移除已加载的 JSON 插件…",
                    "共 " + users.size() + " 个用户加载的插件（不删除 BETA/plugins 里的文件）",
                    "管理", false, night, cMain, cSub, cAccent,
                    new View.OnClickListener() {
                        @Override public void onClick(View v) {
                            if (holder[0] != null) holder[0].dismiss();
                            showRemoveJsonPluginDialog(users);
                        }
                    }));
        }

        ScrollView sc = new ScrollView(this);
        sc.addView(body, new ScrollView.LayoutParams(MATCH_PARENT, WRAP_CONTENT));
        AlertDialog.Builder b = new AlertDialog.Builder(this)
                .setTitle("JSON 插件 · " + Experimental.BADGE)
                .setView(sc)
                .setPositiveButton("刷新", new DialogInterface.OnClickListener() {
                    @Override public void onClick(DialogInterface d, int which) {
                        showJsonPluginDialog();
                    }
                })
                .setNegativeButton("关闭", null);
        holder[0] = b.show();
    }

    /** v1.9.7 点击 BETA/plugins 发现的 JSON 插件：校验 → 安装 → 弹出已加载确认。 */
    private void handleBetaFolderPlugin(final BetaDir.Entry e) {
        if (e == null) return;
        if (!PluginTrust.isSystemEnabled(this)) {
            Toast.makeText(this, "插件系统未开启，不能加载 JSON 插件", Toast.LENGTH_LONG).show();
            return;
        }
        JsonPlugin.Result r = JsonPlugin.parse(e.content);
        if (!r.ok()) {
            RawLogger.error(this, "JSON_PLUGIN_LOAD_FAILED",
                    new Exception("BETA/plugins/" + e.name + "：" + r.error));
            new AlertDialog.Builder(this)
                    .setTitle("无法加载「" + e.name + "」")
                    .setMessage("来源：" + e.source + "\n\n" + r.error)
                    .setPositiveButton("知道了", null)
                    .show();
            return;
        }
        String saveErr;
        try {
            saveErr = JsonPlugin.install(this, r);
        } catch (Throwable t) {
            saveErr = t.getMessage() == null ? t.toString() : t.getMessage();
        }
        if (saveErr != null) {
            new AlertDialog.Builder(this)
                    .setTitle("加载插件失败")
                    .setMessage(saveErr)
                    .setPositiveButton("知道了", null)
                    .show();
            return;
        }
        refreshPluginUi();
        showLoadedJsonPluginDialog(r.plugin);
    }

    /** 加载成功后的确认弹窗：显示插件信息，并可立即打开。 */
    private void showLoadedJsonPluginDialog(final JsonPlugin.Plugin p) {
        if (p == null) return;
        final boolean typeDebug = JsonPlugin.TYPE_DEBUG.equals(p.type);
        final boolean typeControl = JsonPlugin.TYPE_CONTROL.equals(p.type);
        String typeDesc = typeDebug ? "（Activity 可移动调试窗口，显示底层全部采集信息）"
                : (typeControl ? "（受控面板：状态摘要 + 控制，需逐项授权）" : "（应用内声明浮窗）");
        String extra = typeControl
                ? "申请能力：" + JsonPlugin.capsSummary(p.requestCaps)
                + " · 动作：" + JsonPlugin.actionsSummary(p.actions) + "\n"
                + "打开前需逐项确认授权；授权绑定 JSON 内容指纹，内容修改后自动失效。\n"
                : (typeDebug ? "" : "字段 " + p.fields.length + " 个 · ");
        new AlertDialog.Builder(this)
                .setTitle("已加载插件「" + p.name + "」")
                .setMessage("id：" + p.id + "\n版本：" + p.version + "\n类型：" + p.type + typeDesc
                        + "\n标题：" + p.title + "\n" + extra
                        + "刷新 " + p.refreshMs + " ms\n\n声明式 JSON 插件，不执行任何外部代码。")
                .setPositiveButton(typeDebug ? "打开调试窗口"
                                : (typeControl ? "打开受控面板" : "打开调试浮窗"),
                        new DialogInterface.OnClickListener() {
                    @Override public void onClick(DialogInterface d, int which) { openJsonPlugin(p); }
                })
                .setNegativeButton("关闭", null)
                .show();
    }

    private void pickJsonPluginFile() {
        if (!PluginTrust.isSystemEnabled(this)) {
            Toast.makeText(this, "插件系统未开启，不能加载 JSON 插件", Toast.LENGTH_LONG).show();
            return;
        }
        Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        i.addCategory(Intent.CATEGORY_OPENABLE);
        i.setType("*/*");
        i.putExtra(Intent.EXTRA_MIME_TYPES, new String[]{
                "application/json", "text/plain", "application/octet-stream"
        });
        try {
            startActivityForResult(i, REQ_JSON_PLUGIN);
        } catch (Throwable t) {
            Toast.makeText(this, "无法打开文件选择器：" + t.getMessage(), Toast.LENGTH_LONG).show();
        }
    }

    private void handleJsonPluginImport(Uri uri) {
        if (uri == null) return;
        if (!PluginTrust.isSystemEnabled(this)) {
            Toast.makeText(this, "插件系统未开启，不能加载 JSON 插件", Toast.LENGTH_LONG).show();
            return;
        }
        JsonPlugin.Plugin loaded = null;
        String err = null;
        InputStream in = null;
        try {
            in = getContentResolver().openInputStream(uri);
            String text = JsonPlugin.readAll(in, JsonPlugin.MAX_BYTES);
            JsonPlugin.Result r = JsonPlugin.parse(text);
            if (!r.ok()) throw new IOException(r.error);
            String saveErr = JsonPlugin.install(this, r);
            if (saveErr != null) throw new IOException(saveErr);
            loaded = r.plugin;
        } catch (Throwable t) {
            err = t.getMessage() == null ? t.toString() : t.getMessage();
        } finally {
            if (in != null) try { in.close(); } catch (Throwable ignored) { }
        }
        if (err != null || loaded == null) {
            RawLogger.error(this, "JSON_PLUGIN_LOAD_FAILED", new Exception(String.valueOf(err)));
            new AlertDialog.Builder(this)
                    .setTitle("加载插件失败")
                    .setMessage(String.valueOf(err))
                    .setPositiveButton("知道了", null)
                    .show();
            return;
        }
        refreshPluginUi();
        showLoadedJsonPluginDialog(loaded);
    }

    private void showRemoveJsonPluginDialog(final List<JsonPlugin.Plugin> users) {
        if (users == null || users.isEmpty()) return;
        String[] labels = new String[users.size()];
        for (int i = 0; i < users.size(); i++) {
            labels[i] = users.get(i).name + "（" + users.get(i).id + "）";
        }
        new AlertDialog.Builder(this)
                .setTitle("移除已加载的 JSON 插件")
                .setItems(labels, new DialogInterface.OnClickListener() {
                    @Override public void onClick(DialogInterface d, int which) {
                        JsonPlugin.Plugin p = users.get(which);
                        if (JsonPlugin.remove(MainActivity.this, p.id)) {
                            if (debugOverlayShowing && debugOverlayPlugin != null
                                    && p.id.equals(debugOverlayPlugin.id)) {
                                hideDebugOverlay();
                            }
                            refreshPluginUi();
                            Toast.makeText(MainActivity.this, "已移除「" + p.name + "」",
                                    Toast.LENGTH_SHORT).show();
                        } else {
                            Toast.makeText(MainActivity.this, "移除失败", Toast.LENGTH_SHORT).show();
                        }
                    }
                })
                .setNegativeButton("取消", null)
                .show();
    }

    /** 按插件声明的 type 打开：debug → 调试窗口；control → 受控面板（需授权）；overlay → 声明浮窗。 */
    private void openJsonPlugin(JsonPlugin.Plugin p) {
        if (p == null) return;
        if (JsonPlugin.TYPE_DEBUG.equals(p.type)) openDebugToolWindow(p);
        else if (JsonPlugin.TYPE_CONTROL.equals(p.type)) openControlPanel(p);
        else showDebugOverlay(p);
    }

    /** v1.9.8 打开受控面板：未授权时先弹逐项授权弹窗，授权成功后再打开。 */
    private void openControlPanel(final JsonPlugin.Plugin p) {
        if (p == null) return;
        if (!PluginTrust.isSystemEnabled(this)) {
            Toast.makeText(this, "插件系统未开启，「" + p.name + "」不启用", Toast.LENGTH_LONG).show();
            return;
        }
        if (!JsonPlugin.isEnabled(this, p.id)) {
            Toast.makeText(this, "「" + p.name + "」已停用，请先在「插件列表」里启用", Toast.LENGTH_LONG).show();
            return;
        }
        final JsonPlugin.Plugin fresh = JsonPlugin.findInstalled(this, p.id);
        if (fresh == null || !fresh.isControl()) {
            Toast.makeText(this, "插件已不存在或不是受控插件", Toast.LENGTH_LONG).show();
            return;
        }
        if (JsonPlugin.isGranted(this, fresh)) {
            startControlPanel(fresh);
            return;
        }
        JsonGrantDialog.show(this, fresh, new JsonGrantDialog.Callback() {
            @Override public void onGranted() {
                refreshPluginUi();
                if (JsonPlugin.isGranted(MainActivity.this, fresh)) startControlPanel(fresh);
            }
        });
    }

    private void startControlPanel(JsonPlugin.Plugin p) {
        Intent i = new Intent(this, ControlPanelActivity.class);
        i.putExtra(ControlPanelActivity.EXTRA_PLUGIN_ID, p.id);
        i.putExtra(ControlPanelActivity.EXTRA_TITLE, p.title);
        i.putExtra(ControlPanelActivity.EXTRA_REFRESH_MS, p.refreshMs);
        i.addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP);
        try {
            startActivity(i);
            RawLogger.write(this, "EVENT", "CONTROL_PANEL_OPEN|plugin=" + p.id);
        } catch (Throwable t) {
            Toast.makeText(this, "无法打开受控面板：" + t.getMessage(), Toast.LENGTH_LONG).show();
        }
    }

    /** v1.9.5 打开调试工具 Activity 可移动窗口（底层全部采集信息，插件系统关闭即停用）。 */
    private void openDebugToolWindow(JsonPlugin.Plugin p) {
        if (p == null) return;
        if (!PluginTrust.isSystemEnabled(this)) {
            Toast.makeText(this, "插件系统未开启，「" + p.name + "」不启用", Toast.LENGTH_LONG).show();
            return;
        }
        if (!JsonPlugin.isEnabled(this, p.id)) {
            Toast.makeText(this, "「" + p.name + "」已停用，请先在「插件列表」里启用", Toast.LENGTH_LONG).show();
            return;
        }
        Intent i = new Intent(this, DebugToolActivity.class);
        i.putExtra(DebugToolActivity.EXTRA_TITLE, p.title);
        i.putExtra(DebugToolActivity.EXTRA_REFRESH_MS, p.refreshMs);
        i.putExtra(DebugToolActivity.EXTRA_PLUGIN_ID, p.id);
        i.addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP);
        try {
            startActivity(i);
            RawLogger.write(this, "EVENT", "DEBUG_WINDOW_OPEN|plugin=" + p.id);
        } catch (Throwable t) {
            Toast.makeText(this, "无法打开调试窗口：" + t.getMessage(), Toast.LENGTH_LONG).show();
        }
    }

    private void toggleJsonPlugin(final JsonPlugin.Plugin p) {
        if (p == null) return;
        if (!PluginTrust.isSystemEnabled(this)) {
            Toast.makeText(this, "插件系统未开启，「" + p.name + "」不启用", Toast.LENGTH_LONG).show();
            return;
        }
        if (!JsonPlugin.isEnabled(this, p.id)) {
            Toast.makeText(this, "「" + p.name + "」已停用，请先在「插件列表」里启用", Toast.LENGTH_LONG).show();
            return;
        }
        if (JsonPlugin.TYPE_DEBUG.equals(p.type)) {
            openDebugToolWindow(p);
            return;
        }
        if (JsonPlugin.TYPE_CONTROL.equals(p.type)) {
            openControlPanel(p);
            return;
        }
        if (debugOverlayShowing && debugOverlayPlugin != null && debugOverlayPlugin.id.equals(p.id)) {
            hideDebugOverlay();
            Toast.makeText(this, "已关闭「" + p.name + "」浮窗", Toast.LENGTH_SHORT).show();
            return;
        }
        showDebugOverlay(p);
    }

    /** 显示可移动的调试浮窗（应用内浮层，不申请系统悬浮窗权限）。 */
    private void showDebugOverlay(final JsonPlugin.Plugin p) {
        if (rootHost == null || p == null) return;
        if (!PluginTrust.isSystemEnabled(this)) {
            Toast.makeText(this, "插件系统未开启，「" + p.name + "」不启用", Toast.LENGTH_LONG).show();
            return;
        }
        if (!JsonPlugin.isEnabled(this, p.id)) {
            Toast.makeText(this, "「" + p.name + "」已停用，请先在「插件列表」里启用", Toast.LENGTH_LONG).show();
            return;
        }
        if (debugOverlay != null && rootHost.indexOfChild(debugOverlay) >= 0) {
            rootHost.removeView(debugOverlay);
        }
        debugOverlayHandler.removeCallbacks(debugOverlayTick);
        debugOverlayPlugin = p;

        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setBackgroundColor(Color.parseColor("#E6222222"));
        box.setPadding(dp(10), dp(6), dp(8), dp(8));
        box.setElevation(dp(6));

        LinearLayout titleRow = new LinearLayout(this);
        titleRow.setOrientation(LinearLayout.HORIZONTAL);
        titleRow.setGravity(Gravity.CENTER_VERTICAL);
        TextView title = new TextView(this);
        title.setText(p.name + " · " + p.title);
        title.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        title.setTypeface(null, Typeface.BOLD);
        title.setTextColor(Color.WHITE);
        title.setSingleLine(true);
        title.setEllipsize(TextUtils.TruncateAt.END);
        titleRow.addView(title, new LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f));

        TextView close = new TextView(this);
        close.setText("×");
        close.setTextSize(TypedValue.COMPLEX_UNIT_SP, 18);
        close.setTextColor(Color.parseColor("#FFCDD2"));
        close.setPadding(dp(12), dp(0), dp(6), dp(2));
        close.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { hideDebugOverlay(); }
        });
        titleRow.addView(close);
        box.addView(titleRow);

        tvDebugOverlayContent = new TextView(this);
        tvDebugOverlayContent.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10);
        tvDebugOverlayContent.setTypeface(Typeface.MONOSPACE);
        tvDebugOverlayContent.setTextColor(Color.parseColor("#E0F2F1"));
        tvDebugOverlayContent.setLineSpacing(0f, 1.15f);
        tvDebugOverlayContent.setText(JsonPlugin.format(p, buildDebugSnapshot()));
        box.addView(tvDebugOverlayContent);

        // 拖动：按下记录初始边距和手指位置，移动时夹在 rootHost 范围内
        final int[] startMargin = new int[2];
        final float[] downRaw = new float[2];
        box.setOnTouchListener(new View.OnTouchListener() {
            @Override public boolean onTouch(View v, MotionEvent ev) {
                FrameLayout.LayoutParams lp = (FrameLayout.LayoutParams) v.getLayoutParams();
                if (lp == null) return false;
                switch (ev.getActionMasked()) {
                    case MotionEvent.ACTION_DOWN:
                        startMargin[0] = lp.leftMargin;
                        startMargin[1] = lp.topMargin;
                        downRaw[0] = ev.getRawX();
                        downRaw[1] = ev.getRawY();
                        return true;
                    case MotionEvent.ACTION_MOVE: {
                        int maxX = Math.max(0, rootHost.getWidth() - v.getWidth());
                        int maxY = Math.max(0, rootHost.getHeight() - v.getHeight());
                        int nx = startMargin[0] + (int) (ev.getRawX() - downRaw[0]);
                        int ny = startMargin[1] + (int) (ev.getRawY() - downRaw[1]);
                        lp.leftMargin = Math.max(0, Math.min(maxX, nx));
                        lp.topMargin = Math.max(0, Math.min(maxY, ny));
                        lp.gravity = Gravity.TOP | Gravity.START;
                        v.setLayoutParams(lp);
                        return true;
                    }
                    case MotionEvent.ACTION_UP:
                    case MotionEvent.ACTION_CANCEL:
                        return true;
                    default:
                        return false;
                }
            }
        });

        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(dp(250), WRAP_CONTENT);
        lp.gravity = Gravity.TOP | Gravity.START;
        lp.setMargins(dp(12), dp(56), 0, 0);
        debugOverlay = box;
        rootHost.addView(box, lp);
        box.bringToFront();
        debugOverlayShowing = true;
        debugOverlayHandler.postDelayed(debugOverlayTick, p.refreshMs);
        Toast.makeText(this, "已打开「" + p.name + "」（可按住拖动）", Toast.LENGTH_SHORT).show();
    }

    private void hideDebugOverlay() {
        debugOverlayShowing = false;
        debugOverlayHandler.removeCallbacks(debugOverlayTick);
        if (debugOverlay != null && rootHost != null) rootHost.removeView(debugOverlay);
        debugOverlay = null;
        tvDebugOverlayContent = null;
        debugOverlayPlugin = null;
    }

    private void updateDebugOverlayText() {
        if (!debugOverlayShowing || debugOverlayPlugin == null || tvDebugOverlayContent == null) return;
        if (!PluginTrust.isSystemEnabled(this)) {
            hideDebugOverlay();
            return;
        }
        tvDebugOverlayContent.setText(JsonPlugin.format(debugOverlayPlugin, buildDebugSnapshot()));
    }

    private JsonPlugin.Snapshot buildDebugSnapshot() {
        JsonPlugin.Snapshot s = new JsonPlugin.Snapshot();
        s.timeMs = System.currentTimeMillis();
        s.hasFix = debugHasFix;
        s.lat = debugLat;
        s.lon = debugLon;
        s.accuracy = debugAccuracy;
        s.speed = debugSpeed;
        s.gpsSats = debugGpsSats;
        s.beidouSats = debugBeidouSats;
        s.hr = lastHr;
        s.avgHr = lastAvgHr;
        s.tracking = tracking;
        s.paused = paused;
        s.points = loadedData.points.size();
        s.distM = lastDistM >= 0 ? lastDistM
                : (loadedData.points.size() > 1 ? loadedData.totalDistanceMeters() : 0);
        s.pluginSystemOn = PluginTrust.isSystemEnabled(this);
        s.pluginGrants = PluginTrust.count(this);
        s.bearing = lastBearing;
        s.nearbyBroadcasting = nearbyBroadcasting;
        s.nearbyRadiusM = nearbyRadiusM;
        s.nearbyPeers = nearbyPeerCount;
        return s;
    }

    @Override protected void onResume() {
        super.onResume();
        tvStatus.setText("存储位置：" + TrackStore.locationDescription(this));
        syncTrackingFromService();
        // v1.9.16 从卫星雷达返回时同步 TLE 缓存与 Web SDR 节点显示
        refreshV1916State();
        // v1.9.15 兜底：广播发出时 Activity 可能尚未注册，回到前台再消费一次 pending
        consumePendingArchive();
        // 新手引导未完成时不主动弹系统权限框，由引导第 2 屏或「开始记录」按钮触发
        if (getSharedPreferences(PREF, MODE_PRIVATE).getBoolean("onboarding_done", false)) {
            ensurePermissions();
        }
        // v1.9.3 回到前台时再同步一次插件网关组件状态（外部改动 / 系统恢复后保持关闭即禁用）
        PluginTrust.syncState(this);
        // v1.9.4 插件系统关闭时调试浮窗不得继续显示；仍开启则恢复刷新
        if (debugOverlayShowing) {
            if (!PluginTrust.isSystemEnabled(this)) {
                hideDebugOverlay();
            } else if (debugOverlayPlugin != null) {
                updateDebugOverlayText();
                debugOverlayHandler.removeCallbacks(debugOverlayTick);
                debugOverlayHandler.postDelayed(debugOverlayTick, debugOverlayPlugin.refreshMs);
            }
        }
        autoTileHandler.removeCallbacks(autoTileTick);
        autoTileHandler.postDelayed(autoTileTick, 900);
    }

    @Override protected void onStop() {
        autoTileHandler.removeCallbacks(autoTileTick);
        // v1.9.1 实验性功能：离开页面 / 切后台 / 锁屏时自动停止广播与扫描（默认关闭，避免忘关）
        if (nearbyPanelShowing) hideNearbyPanel();
        // v1.9.4 切后台时暂停调试浮窗刷新（回到前台若插件系统仍开启则自动恢复）
        debugOverlayHandler.removeCallbacks(debugOverlayTick);
        // 切到后台 / 锁屏 / 按 Home 时静默保存一次，覆盖同一个 .data 文件，不反复新建
        if (tracking) {
            try {
                startService(new Intent(this, TrackService.class)
                        .setAction(TrackService.ACTION_SAVE)
                        .putExtra(TrackService.EXTRA_SILENT, true));
            } catch (Throwable ignored) { }
        }
        RawLogger.flushNow();
        super.onStop();
    }

    private static String fmtBytes(long b) {
        if (b < 1024) return b + " B";
        if (b < 1024 * 1024) return String.format(java.util.Locale.US, "%.1f KB", b / 1024.0);
        return String.format(java.util.Locale.US, "%.2f MB", b / 1024.0 / 1024.0);
    }

    private void showMoreDialog() {
        final SharedPreferences sp = getSharedPreferences(PREF, MODE_PRIVATE);
        final boolean night = sp.getBoolean("night_mode", false);
        final boolean simple = sp.getBoolean("simple_mode", false);
        final boolean exp = sp.getBoolean(Experimental.PREF_MASTER, false);
        final String[] items = {
                "导出轨迹（GPX / KML / CSV）",
                "导入 GPX 轨迹（其他 App 导出的 .gpx）",
                "分享本次运动（文字摘要 / 活动图）",
                "备份与恢复（换机迁移）",
                "预缓存" + TileMapView.mapModeName() + "瓦片（周边全部缩放级别）",
                "存储管理（日志 / 瓦片 / 活动图）",
                "后台保活自检（电池优化 / 后台定位）",
                "记录设置（低功耗 / 自动分段 / 权限引导）",
                (night ? "夜间模式：已开启（点击关闭）" : "夜间模式：已关闭（点击开启）"),
                (simple ? "简单模式（大字）：已开启（点击关闭）" : "简单模式（大字）：已关闭（点击开启）"),
                (mapView.isSpeedColorMode() ? "速度着色：已开启（点击关闭）" : "速度着色：已关闭（点击开启）"),
                "切换底图：街道地图 / 卫星影像（当前：" + TileMapView.mapModeName() + "）",
                "心率设备（BLE 手环 / 手表 / 心率带）",
                "新手引导与隐私说明",
                (exp ? Experimental.masterSwitchLabel(true) : Experimental.masterSwitchLabel(false))
        };
        new AlertDialog.Builder(this)
                .setTitle("更多功能")
                .setItems(items, new DialogInterface.OnClickListener() {
                    @Override public void onClick(DialogInterface d, int which) {
                        switch (which) {
                            case 0: showExportDialog(); break;
                            case 1: importGpx(); break;
                            case 2: showShareDialog(); break;
                            case 3: showBackupDialog(); break;
                            case 4: startPrecache(); break;
                            case 5: showStorageManager(); break;
                            case 6: checkKeepAlive(true); break;
                            case 7: showRecordSettings(); break;
                            case 8:
                                sp.edit().putBoolean("night_mode", !night).apply();
                                applyTheme();
                                Toast.makeText(MainActivity.this,
                                        !night ? "夜间模式已开启" : "夜间模式已关闭", Toast.LENGTH_SHORT).show();
                                break;
                            case 9:
                                sp.edit().putBoolean("simple_mode", !simple).apply();
                                applySimpleMode();
                                Toast.makeText(MainActivity.this, !simple
                                        ? "简单模式已开启（隐藏高级按钮、放大字体）" : "简单模式已关闭",
                                        Toast.LENGTH_LONG).show();
                                break;
                            case 10: {
                                boolean on = !mapView.isSpeedColorMode();
                                mapView.setSpeedColorMode(on);
                                Toast.makeText(MainActivity.this, on
                                        ? "速度着色：蓝=慢 · 绿=步行 · 橙=快 · 红=很快"
                                        : "已恢复红线轨迹", Toast.LENGTH_LONG).show();
                                break;
                            }
                            case 11: toggleMapMode(); break;
                            case 12: showHrDeviceDialog(); break;
                            case 13: showPrivacyHelp(); break;
                            case 14: {
                                boolean e = !exp;
                                sp.edit().putBoolean(Experimental.PREF_MASTER, e).apply();
                                if (!e && nearbyPanelShowing) hideNearbyPanel();
                                // v1.9.3/1.9.4 关闭实验性功能总开关时强制关闭插件系统并禁用网关组件，同时收起调试浮窗
                                if (!e) {
                                    PluginTrust.setEnabled(MainActivity.this, false);
                                    ExtApproval.syncState(MainActivity.this);
                                    hideDebugOverlay();
                                }
                                if (nearbyPanelShowing) refreshPluginUi();
                                applyExperimentalEntry();
                                applyTheme();
                                // v1.9.7 开启总开关时在 GPSHP/data 同级创建 GPSHP/BETA（含 plugins/）；关闭时保留文件不删除
                                boolean betaOk = false;
                                if (e) betaOk = BetaDir.ensureCreated(MainActivity.this);
                                Toast.makeText(MainActivity.this, e
                                        ? "实验性功能（BETA）已开启：主界面出现「实验性功能」按钮"
                                                + (betaOk ? "；已准备 GPSHP/BETA/plugins 目录" : "；未能创建 BETA 目录（请检查存储权限）")
                                        : "实验性功能（BETA）已关闭（入口已隐藏；GPSHP/BETA 目录保留未删）",
                                        Toast.LENGTH_LONG).show();
                                break;
                            }
                            default: break;
                        }
                    }
                })
                .setNegativeButton("关闭", null)
                .show();
    }

    private void showExportDialog() {
        if (loadedData.points.isEmpty()) {
            Toast.makeText(this, "暂无轨迹点可导出，请先记录或加载历史记录", Toast.LENGTH_LONG).show();
            return;
        }
        final String[] fmts = {
                "GPX（GPS 设备 / 两步路 / 户外软件）",
                "KML（Google Earth / 奥维地图）",
                "CSV（Excel / 表格分析）"
        };
        new AlertDialog.Builder(this)
                .setTitle("导出轨迹（" + loadedData.points.size() + " 个点）")
                .setItems(fmts, new DialogInterface.OnClickListener() {
                    @Override public void onClick(DialogInterface d, int which) {
                        final String fmt = which == 0 ? "GPX" : (which == 1 ? "KML" : "CSV");
                        try {
                            String path = TrackExporter.export(MainActivity.this, loadedData, fmt);
                            tvStatus.setText("已导出 " + fmt + "：" + path);
                            new AlertDialog.Builder(MainActivity.this)
                                    .setTitle(fmt + " 导出成功")
                                    .setMessage("文件：" + path
                                            + "\n目录：GPSHP/exports/\n\n可复制到电脑，或导入两步路、高德、Google Earth 等。")
                                    .setPositiveButton("知道了", null)
                                    .show();
                        } catch (Throwable t) {
                            RawLogger.error(MainActivity.this, "EXPORT_FAILED", t);
                            Toast.makeText(MainActivity.this, "导出失败：" + t.getMessage(), Toast.LENGTH_LONG).show();
                        }
                    }
                })
                .setNegativeButton("取消", null)
                .show();
    }

    private void startPrecache() {
        if (TileMapView.isPrecaching()) {
            Toast.makeText(this, "正在预缓存中，请稍候", Toast.LENGTH_SHORT).show();
            return;
        }
        int n = mapView.startPrecache(2);
        if (n < 0) {
            Toast.makeText(this, n == -1 ? "已有缓存任务进行中"
                    : "无法写入瓦片缓存目录（需存储权限）", Toast.LENGTH_LONG).show();
            return;
        }
        if (n == 0) {
            tvStatus.setText("当前区域" + TileMapView.mapModeName() + "已缓存（本地共 " + TileMapView.cachedTileCount() + " 块）");
            Toast.makeText(this, "当前区域" + TileMapView.mapModeName() + "已缓存，可直接导出带底图的活动图", Toast.LENGTH_LONG).show();
            return;
        }
        boolean countryLevel = TilePlan.isCountryLevelZoom(mapView.getZoom());
        tvStatus.setText("开始预缓存" + TileMapView.mapModeName()
                + (countryLevel ? "（当前级别）" : "（周边全部缩放级别）") + "："
                + TileMapView.precacheProgress());
        precacheHandler.removeCallbacks(precacheTick);
        precacheHandler.postDelayed(precacheTick, 800);
        Toast.makeText(this, "开始下载当前区域" + TileMapView.mapModeName()
                + (countryLevel ? "当前缩放级别" : "全部缩放级别") + "瓦片（保持地图不动）", Toast.LENGTH_SHORT).show();
    }

    private void showStorageManager() {
        final long[] logs = RawLogger.logStats(this);
        final long[] photos = PhotoStore.photoStats(this);
        final long tiles = TileMapView.tileCacheBytes();
        final int tileCount = TileMapView.cachedTileCount();
        final int keepDays = getSharedPreferences(PREF, MODE_PRIVATE).getInt("log_keep_days", 7);
        String msg = "原样日志：" + logs[0] + " 个文件 · " + fmtBytes(logs[1]) + "（自动保留 " + keepDays + " 天）\n"
                + "瓦片缓存（街道+卫星）：" + tileCount + " 块 · " + fmtBytes(tiles) + "\n"
                + "活动图：" + photos[0] + " 张 · " + fmtBytes(photos[1]) + "\n"
                + "日志目录：" + TrackStore.logLocationDescription(this) + "\n"
                + "瓦片目录：/storage/emulated/0/GPSHP/tiles/\n"
                + "活动图目录：" + PhotoStore.description(this) + "/\n";
        final String[] items = {
                "清理 " + keepDays + " 天前的原样日志",
                "清理 " + keepDays + " 天前的活动图",
                "清空全部瓦片缓存（" + tileCount + " 块）",
                "调整日志保留天数（当前 " + keepDays + " 天）"
        };
        new AlertDialog.Builder(this)
                .setTitle("存储管理")
                .setMessage(msg)
                .setItems(items, new DialogInterface.OnClickListener() {
                    @Override public void onClick(DialogInterface d, int which) {
                        if (which == 0) {
                            int n = RawLogger.cleanupOldLogs(MainActivity.this, keepDays);
                            Toast.makeText(MainActivity.this, n < 0 ? "无直接存储权限，无法清理日志（请先点存储授权）"
                                    : "已清理 " + n + " 个旧日志文件", Toast.LENGTH_LONG).show();
                        } else if (which == 1) {
                            int n = PhotoStore.cleanOldPhotos(MainActivity.this, keepDays);
                            Toast.makeText(MainActivity.this, n < 0 ? "活动图目录不可访问"
                                    : "已清理 " + n + " 张旧活动图", Toast.LENGTH_LONG).show();
                        } else if (which == 2) {
                            int n = TileMapView.clearTileCache();
                            Toast.makeText(MainActivity.this, "已清空瓦片缓存 " + n + " 块", Toast.LENGTH_LONG).show();
                        } else {
                            showLogKeepDays();
                        }
                        tvStatus.setText("存储已更新：日志 " + fmtBytes(RawLogger.logStats(MainActivity.this)[1])
                                + " · 瓦片 " + fmtBytes(TileMapView.tileCacheBytes()));
                    }
                })
                .setNegativeButton("关闭", null)
                .show();
    }

    private void showLogKeepDays() {
        final int[] days = {3, 7, 14, 30};
        String[] labels = {"3 天", "7 天（默认）", "14 天", "30 天"};
        new AlertDialog.Builder(this)
                .setTitle("原样日志保留天数")
                .setItems(labels, new DialogInterface.OnClickListener() {
                    @Override public void onClick(DialogInterface d, int which) {
                        getSharedPreferences(PREF, MODE_PRIVATE).edit()
                                .putInt("log_keep_days", days[which]).apply();
                        int n = RawLogger.cleanupOldLogs(MainActivity.this, days[which]);
                        Toast.makeText(MainActivity.this, "已设为保留 " + days[which] + " 天"
                                + (n > 0 ? "，并清理 " + n + " 个旧文件" : ""), Toast.LENGTH_LONG).show();
                    }
                })
                .setNegativeButton("取消", null)
                .show();
    }

    private boolean isBatteryWhitelisted() {
        try {
            android.os.PowerManager pm = (android.os.PowerManager) getSystemService(Context.POWER_SERVICE);
            return pm != null && pm.isIgnoringBatteryOptimizations(getPackageName());
        } catch (Throwable t) { return false; }
    }

    private void showRecordSettings() {
        final SharedPreferences sp = getSharedPreferences(PREF, MODE_PRIVATE);
        final boolean low = sp.getBoolean("low_power_on", true);
        final boolean seg = sp.getBoolean("auto_segment_day", false);
        final boolean batt = isBatteryWhitelisted();
        final boolean bg = Build.VERSION.SDK_INT < 29
                || checkSelfPermission(Manifest.permission.ACCESS_BACKGROUND_LOCATION) == PackageManager.PERMISSION_GRANTED;
        final boolean autoTile = sp.getBoolean("auto_tile_on", true);
        String[] items = {
                "息屏低功耗降频：" + (low ? "开（1 秒采样 / 传感器 1 Hz）" : "关（保持 200ms）"),
                "按天自动分段 .data：" + (seg ? "开" : "关"),
                "电池优化白名单：" + (batt ? "已加入" : "未加入（点击引导）"),
                "后台定位权限：" + (bg ? "已授予（始终允许）" : "未授予（点击引导）"),
                "定位后自动下载周边瓦片：" + (autoTile ? "开（当前底图，只补缺失块）" : "关")
        };
        new AlertDialog.Builder(this)
                .setTitle("记录设置")
                .setItems(items, new DialogInterface.OnClickListener() {
                    @Override public void onClick(DialogInterface d, int which) {
                        if (which == 0) {
                            sp.edit().putBoolean("low_power_on", !low).apply();
                            Toast.makeText(MainActivity.this, "息屏低功耗：" + (!low ? "开（下次息屏生效）" : "关"), Toast.LENGTH_SHORT).show();
                        } else if (which == 1) {
                            sp.edit().putBoolean("auto_segment_day", !seg).apply();
                            Toast.makeText(MainActivity.this, "按天自动分段：" + (!seg ? "开（跨天保存时自动切新文件）" : "关"), Toast.LENGTH_LONG).show();
                        } else if (which == 2) {
                            openBatteryWhitelist();
                        } else if (which == 3) {
                            openBackgroundLocation();
                        } else if (which == 4) {
                            sp.edit().putBoolean("auto_tile_on", !autoTile).apply();
                            Toast.makeText(MainActivity.this, "定位后自动下载周边瓦片：" + (!autoTile ? "开" : "关"), Toast.LENGTH_LONG).show();
                        }
                    }
                })
                .setNegativeButton("关闭", null)
                .show();
    }

    private void openBatteryWhitelist() {
        try {
            startActivity(new Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
                    Uri.parse("package:" + getPackageName())));
        } catch (Throwable t) {
            try { startActivity(new Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)); }
            catch (Throwable t2) {
                Toast.makeText(this, "请在系统设置 → 电池 → 应用电池优化中把 GPSHP 设为不优化", Toast.LENGTH_LONG).show();
            }
        }
    }

    private void openBackgroundLocation() {
        if (Build.VERSION.SDK_INT >= 30) {
            new AlertDialog.Builder(this)
                    .setTitle("后台定位权限（选择「始终允许」）")
                    .setMessage("Android 11 以上不能在弹窗里直接申请后台定位，请手动设置：\n\n"
                            + "系统设置 → 应用 → GPSHP → 权限 → 位置信息 → 选择「始终允许」\n\n"
                            + "这样可以避免切后台记录时被系统限制定位。")
                    .setPositiveButton("打开应用设置", new DialogInterface.OnClickListener() {
                        @Override public void onClick(DialogInterface d, int which) {
                            try {
                                startActivity(new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                                        Uri.parse("package:" + getPackageName())));
                            } catch (Throwable t) {
                                Toast.makeText(MainActivity.this, "请手动打开系统设置 → 应用 → GPSHP → 权限",
                                        Toast.LENGTH_LONG).show();
                            }
                        }
                    })
                    .setNegativeButton("取消", null)
                    .show();
        } else if (Build.VERSION.SDK_INT >= 29) {
            requestPermissions(new String[]{Manifest.permission.ACCESS_BACKGROUND_LOCATION}, REQ_BG_LOCATION);
        } else {
            Toast.makeText(this, "Android 9 及以下无需单独申请后台定位", Toast.LENGTH_SHORT).show();
        }
    }

    private void checkRecovery() {
        try {
            final java.io.File f = new java.io.File(getFilesDir(), "recovery.data");
            if (!f.exists() || f.length() == 0) return;
            java.io.FileInputStream fis = new java.io.FileInputStream(f);
            byte[] buf = new byte[(int) f.length()];
            int off = 0;
            while (off < buf.length) {
                int n = fis.read(buf, off, buf.length - off);
                if (n <= 0) break;
                off += n;
            }
            fis.close();
            final GpshpData rec = GpshpData.parse(
                    new String(buf, 0, off, java.nio.charset.StandardCharsets.UTF_8));
            if (rec.points == null || (rec.points.size() < 2 && !rec.hasJumpSession())) {
                f.delete();
                return;
            }
            String msg = "检测到上次未正常结束（崩溃或被系统杀掉）前的记录：\n\n"
                    + rec.points.size() + " 个点 · "
                    + String.format(java.util.Locale.US, "%.0f m", rec.totalDistanceMeters())
                    + (rec.hasJumpSession() ? " · 跳绳 " + rec.jumps + " 次" : "")
                    + " · " + rec.durationSeconds() + " 秒\n开始：" + rec.startTime
                    + "\n\n是否恢复并保存为 .data？";
            new AlertDialog.Builder(this)
                    .setTitle("恢复上次未保存轨迹")
                    .setMessage(msg)
                    .setCancelable(false)
                    .setPositiveButton("恢复并保存", new DialogInterface.OnClickListener() {
                        @Override public void onClick(DialogInterface d, int which) {
                            try {
                                if (rec.accountName == null || rec.accountName.isEmpty())
                                    rec.accountName = "GPSHP 用户";
                                if (rec.accountId == null) rec.accountId = "";
                                rec.lastSaveTime = GpshpData.nowString();
                                rec.status = "STOPPED";
                                String file = GpshpData.defaultFileName(System.currentTimeMillis());
                                String path = TrackStore.save(MainActivity.this, file, rec.serialize(), null);
                                loadedData = rec;
                                currentFileName = file;
                                resetLiveStats();
                                if (!rec.points.isEmpty()) mapView.setTrack(loadedData, true);
                                mapView.setAccount(loadedData.accountName, loadedData.accountId);
                                mapView.setSaveNotice("已恢复 " + file);
                                tvStatus.setText("已恢复并保存：" + path);
                                updateStats();
                                refreshTitleAccount();
                                try { f.delete(); } catch (Throwable ignored) { }
                                RawLogger.write(MainActivity.this, "EVENT",
                                        "RECOVERY_OK|file=" + file + "|points=" + rec.points.size());
                                Toast.makeText(MainActivity.this, "已恢复轨迹并保存为 " + file, Toast.LENGTH_LONG).show();
                            } catch (Throwable t) {
                                RawLogger.error(MainActivity.this, "RECOVERY_SAVE_FAILED", t);
                                Toast.makeText(MainActivity.this, "恢复失败：" + t.getMessage(), Toast.LENGTH_LONG).show();
                            }
                        }
                    })
                    .setNegativeButton("忽略并删除", new DialogInterface.OnClickListener() {
                        @Override public void onClick(DialogInterface d, int which) {
                            try { f.delete(); } catch (Throwable ignored) { }
                        }
                    })
                    .show();
        } catch (Throwable t) {
            RawLogger.error(this, "RECOVERY_CHECK_FAILED", t);
        }
    }

    // ================= v1.7.0 运动模式（跑步类为主）与 BLE 心率设备 =================

    private static double parseDouble(String s) {
        if (s == null) return 0;
        try { return Double.parseDouble(s.trim().replace(',', '.')); } catch (Exception e) { return 0; }
    }

    private static String fmtNum(float v) {
        return Math.abs(v - Math.round(v)) < 0.001f ? String.valueOf(Math.round(v)) : String.valueOf(v);
    }

    private String goalSummary(String type, float value) {
        if (Workout.GOAL_DISTANCE.equals(type) && value > 0)
            return "目标 " + String.format(java.util.Locale.US, "%.1f km", value);
        if (Workout.GOAL_TIME.equals(type) && value > 0)
            return "目标 " + String.format(java.util.Locale.US, "%.0f 分钟", value);
        if (Workout.GOAL_CALORIES.equals(type) && value > 0)
            return "目标 " + String.format(java.util.Locale.US, "%.0f kcal", value);
        if (Workout.GOAL_JUMPS.equals(type) && value > 0)
            return "目标 " + String.format(java.util.Locale.US, "%.0f 次", value);
        return "";
    }

    /** 运动模式设置对话框：类型（室外跑步 / 快走散步 / 越野跑 / 冲刺间歇 / 自由记录）、目标、体重年龄、自动暂停、语音、心率设备。 */
    private void showWorkoutSetupDialog() {
        if (tracking) {
            Toast.makeText(this, "正在记录中，请先停止记录", Toast.LENGTH_SHORT).show();
            return;
        }
        final SharedPreferences sp = getSharedPreferences(PREF, MODE_PRIVATE);
        final String curType = Workout.normalizeType(sp.getString("workout_type", Workout.FREE));

        ScrollView sv = new ScrollView(this);
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(20), dp(8), dp(20), dp(4));
        sv.addView(box);

        TextView tvTypeTitle = new TextView(this);
        tvTypeTitle.setText("运动类型（跑步类 + 跳绳；跑步/快走/冲刺为室外 GNSS 记录，跳绳室内外均可）");
        tvTypeTitle.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 13);
        tvTypeTitle.setTextColor(Color.parseColor("#616161"));
        box.addView(tvTypeTitle);

        final RadioGroup rg = new RadioGroup(this);
        rg.setOrientation(RadioGroup.VERTICAL);
        final String[] types = Workout.TYPES;
        final RadioButton[] rbs = new RadioButton[types.length];
        for (int i = 0; i < types.length; i++) {
            rbs[i] = new RadioButton(this);
            String label = Workout.label(types[i]);
            if (Workout.FREE.equals(types[i])) label += "（只记轨迹，不设目标）";
            else if (Workout.RUN.equals(types[i])) label += "（每 1 km 自动计圈 / 播报）";
            else if (Workout.WALK.equals(types[i])) label += "（每 1 km 自动计圈）";
            else if (Workout.TRAIL.equals(types[i])) label += "（越野，每 1 km 自动计圈）";
            else if (Workout.SPRINT.equals(types[i])) label += "（每 400 m 自动计圈）";
            else if (Workout.JUMP.equals(types[i])) label += "（自动计次数 / 频次，室内无 GPS 也能记）";
            rbs[i].setText(label);
            rbs[i].setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
            rg.addView(rbs[i]);
            if (types[i].equals(curType)) rbs[i].setChecked(true);
        }
        box.addView(rg);

        TextView tvGoalTitle = new TextView(this);
        tvGoalTitle.setText("目标（可全部留空；跳绳按 次数 > 时间 > 卡路里 生效，其他运动按 距离 > 时间 > 卡路里 生效）");
        tvGoalTitle.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 13);
        tvGoalTitle.setTextColor(Color.parseColor("#616161"));
        tvGoalTitle.setPadding(0, dp(8), 0, 0);
        box.addView(tvGoalTitle);

        final EditText etGoalKm = new EditText(this);
        etGoalKm.setHint("距离目标（公里，如 5）");
        etGoalKm.setInputType(android.text.InputType.TYPE_CLASS_NUMBER | android.text.InputType.TYPE_NUMBER_FLAG_DECIMAL);
        etGoalKm.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
        box.addView(etGoalKm);

        final EditText etGoalMin = new EditText(this);
        etGoalMin.setHint("时间目标（分钟，如 30）");
        etGoalMin.setInputType(android.text.InputType.TYPE_CLASS_NUMBER | android.text.InputType.TYPE_NUMBER_FLAG_DECIMAL);
        etGoalMin.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
        box.addView(etGoalMin);

        final EditText etGoalKcal = new EditText(this);
        etGoalKcal.setHint("卡路里目标（千卡，可选）");
        etGoalKcal.setInputType(android.text.InputType.TYPE_CLASS_NUMBER | android.text.InputType.TYPE_NUMBER_FLAG_DECIMAL);
        etGoalKcal.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
        box.addView(etGoalKcal);

        final EditText etGoalJumps = new EditText(this);
        etGoalJumps.setHint("次数目标（跳绳用，如 1000 次）");
        etGoalJumps.setInputType(android.text.InputType.TYPE_CLASS_NUMBER);
        etGoalJumps.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
        box.addView(etGoalJumps);

        String gt = Workout.normalizeGoal(sp.getString("goal_type", Workout.GOAL_NONE));
        float gv = sp.getFloat("goal_value", 0f);
        if (Workout.GOAL_DISTANCE.equals(gt) && gv > 0) etGoalKm.setText(fmtNum(gv));
        else if (Workout.GOAL_TIME.equals(gt) && gv > 0) etGoalMin.setText(fmtNum(gv));
        else if (Workout.GOAL_CALORIES.equals(gt) && gv > 0) etGoalKcal.setText(fmtNum(gv));
        else if (Workout.GOAL_JUMPS.equals(gt) && gv > 0) etGoalJumps.setText(fmtNum(gv));

        LinearLayout wa = new LinearLayout(this);
        wa.setOrientation(LinearLayout.HORIZONTAL);
        final EditText etWeight = new EditText(this);
        etWeight.setHint("体重 kg");
        etWeight.setInputType(android.text.InputType.TYPE_CLASS_NUMBER | android.text.InputType.TYPE_NUMBER_FLAG_DECIMAL);
        etWeight.setText(fmtNum(sp.getFloat("weight_kg", 60f)));
        etWeight.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
        etWeight.setLayoutParams(new LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f));
        wa.addView(etWeight);
        final EditText etAge = new EditText(this);
        etAge.setHint("年龄（心率区间）");
        etAge.setInputType(android.text.InputType.TYPE_CLASS_NUMBER);
        etAge.setText(String.valueOf(sp.getInt("age_years", 30)));
        etAge.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
        etAge.setLayoutParams(new LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f));
        wa.addView(etAge);
        box.addView(wa);

        final CheckBox cbAutoPause = new CheckBox(this);
        cbAutoPause.setText("自动暂停（静止约 2 秒自动停表，走起来继续）");
        cbAutoPause.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
        cbAutoPause.setChecked(sp.contains("auto_pause_on") ? sp.getBoolean("auto_pause_on", true) : true);
        box.addView(cbAutoPause);

        final CheckBox cbVoice = new CheckBox(this);
        cbVoice.setText("语音播报（每公里 / 目标完成，使用系统语音）");
        cbVoice.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
        cbVoice.setChecked(sp.getBoolean("voice_on", true));
        box.addView(cbVoice);

        final TextView tvHr = new TextView(this);
        tvHr.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 13);
        tvHr.setTextColor(Color.parseColor("#424242"));
        tvHr.setPadding(0, dp(8), 0, 0);
        updateHrBindingText(tvHr);
        box.addView(tvHr);

        LinearLayout hrRow = new LinearLayout(this);
        hrRow.setOrientation(LinearLayout.HORIZONTAL);
        hrRow.addView(miniButton("扫描手环 / 手表 / 心率带", new View.OnClickListener() {
            @Override public void onClick(View v) { openHrScanDialog(tvHr); }
        }));
        hrRow.addView(miniButton("解除绑定", new View.OnClickListener() {
            @Override public void onClick(View v) {
                boolean had = clearHrBinding(tvHr);
                Toast.makeText(MainActivity.this,
                        had ? "已解除心率设备绑定" : "当前未绑定任何设备",
                        Toast.LENGTH_SHORT).show();
            }
        }));
        box.addView(hrRow);

        LinearLayout keyRow = new LinearLayout(this);
        keyRow.setOrientation(LinearLayout.HORIZONTAL);
        keyRow.addView(miniButton("小米/华米手环密钥（老款可选）", new View.OnClickListener() {
            @Override public void onClick(View v) { showHuamiKeyDialog(); }
        }));
        box.addView(keyRow);

        TextView tvHint = new TextView(this);
        tvHint.setText("· 心率设备优先使用标准 BLE「心率广播」（心率带，或 Garmin / Polar / Coros / 华为 / 小米 / 红米等开启心率广播的手表手环）；扫描列表里带 [心率广播] 标记的优先显示，点选并确认才会绑定，开始运动后自动连接，断线自动重连。\n"
                + "· 小米手环 9 Pro：先把固件升级到 2025 年 10 月及以后版本，再在手环「设置 → 蓝牙心率广播」开启一次即可，不需要密钥；之后使用 GPSHP 不需要官方 App 常驻，也不需要联网或账号授权。开启广播后请先断开 / 强停「小米运动健康」的蓝牙连接，避免抢占。\n"
                + "· 其他小米 / 红米手环：在手环「设置 → 蓝牙心率广播」（或「小米运动健康 → 设备 → 心率广播」）开启；手环 7 / 8 / 9 / 9 Pro / 10 等新款均无需填写密钥。\n"
                + "· 老款小米手环 3–6 / 部分华米设备：绑定后点「小米/华米手环密钥」，填入 32 位 auth key（官方 App 绑定后可提取），本地离线认证后读取实时心率；密钥只存本机，不联网不上传。\n"
                + "· 没有计步传感器时步频按速度估算；卡路里按体重与运动距离/速度估算。\n"
                + "· 跳绳：手机放口袋或手持均可，用加速度计峰值估次数与频次；室内无 GPS 也能记录，停止后保存为不含轨迹点的 .data。\n"
                + "· 开始运动将开启一条新记录，不会追加到已加载的历史记录。");
        tvHint.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 12);
        tvHint.setTextColor(Color.parseColor("#757575"));
        tvHint.setPadding(0, dp(8), 0, 0);
        box.addView(tvHint);

        final AlertDialog dlg = new AlertDialog.Builder(this)
                .setTitle("运动模式")
                .setView(sv)
                .setPositiveButton("开始运动", null)
                .setNegativeButton("取消", null)
                .create();
        dlg.setOnShowListener(new DialogInterface.OnShowListener() {
            @Override public void onShow(DialogInterface d) {
                dlg.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(new View.OnClickListener() {
                    @Override public void onClick(View v) {
                        String type = Workout.FREE;
                        for (int i = 0; i < types.length; i++) if (rbs[i].isChecked()) { type = types[i]; break; }
                        String goalType = Workout.GOAL_NONE;
                        float goalValue = 0f;
                        double km = parseDouble(etGoalKm.getText().toString());
                        double min = parseDouble(etGoalMin.getText().toString());
                        double kcal = parseDouble(etGoalKcal.getText().toString());
                        double jumpsGoal = parseDouble(etGoalJumps.getText().toString());
                        if (Workout.JUMP.equals(type)) {
                            if (jumpsGoal > 0 && jumpsGoal < 100000) { goalType = Workout.GOAL_JUMPS; goalValue = (float) jumpsGoal; }
                            else if (min > 0 && min < 10000) { goalType = Workout.GOAL_TIME; goalValue = (float) min; }
                            else if (kcal > 0 && kcal < 100000) { goalType = Workout.GOAL_CALORIES; goalValue = (float) kcal; }
                        } else {
                            if (km > 0 && km < 1000) { goalType = Workout.GOAL_DISTANCE; goalValue = (float) km; }
                            else if (min > 0 && min < 10000) { goalType = Workout.GOAL_TIME; goalValue = (float) min; }
                            else if (kcal > 0 && kcal < 100000) { goalType = Workout.GOAL_CALORIES; goalValue = (float) kcal; }
                        }
                        float weight = (float) Workout.weightOrDefault(parseDouble(etWeight.getText().toString()));
                        int age = (int) parseDouble(etAge.getText().toString());
                        if (age < 10 || age > 100) age = 30;
                        boolean autoPause = cbAutoPause.isChecked();
                        boolean voice = cbVoice.isChecked();
                        sp.edit().putString("workout_type", type)
                                .putString("goal_type", goalType)
                                .putFloat("goal_value", goalValue)
                                .putFloat("weight_kg", weight)
                                .putInt("age_years", age)
                                .putBoolean("auto_pause_on", autoPause)
                                .putBoolean("voice_on", voice).apply();
                        dlg.dismiss();
                        startWorkoutSession(type, goalType, goalValue, weight, autoPause, voice);
                    }
                });
            }
        });
        dlg.show();
    }

    /** 真正开始一次新的运动：清空地图与历史点，写入运动参数并启动定位服务。 */
    private void startWorkoutSession(String type, String goalType, float goalValue,
                                     float weight, boolean autoPause, boolean voice) {
        if (tracking) return;
        ensurePermissions();
        SharedPreferences sp = getSharedPreferences(PREF, MODE_PRIVATE);
        String name = sp.getString("account_name", "GPSHP 用户");
        String id = sp.getString("account_id", "");
        loadedData = new GpshpData();
        loadedData.accountName = name;
        loadedData.accountId = id;
        loadedData.workoutType = type;
        loadedData.goalType = goalType;
        loadedData.goalValue = goalValue;
        loadedData.weightKg = weight;
        loadedData.autoPause = autoPause;
        loadedData.voiceAnnounce = voice;
        currentFileName = "";
        lastSteps = 0;
        resetLiveStats();
        stopReplay();
        mapView.clearTrack();
        mapView.setAccount(name, id);
        String goalStr = goalSummary(goalType, goalValue);
        mapView.setSaveNotice("运动：" + Workout.label(type));
        updateStats();
        refreshTitleAccount();
        startTrackingService();
        RawLogger.write(this, "EVENT", "WORKOUT_START|type=" + type + "|goal=" + goalType + ":" + goalValue
                + "|weightKg=" + weight + "|autoPause=" + autoPause + "|voice=" + voice);
        Toast.makeText(this, "开始" + Workout.label(type) + (goalStr.isEmpty() ? "" : " · " + goalStr),
                Toast.LENGTH_LONG).show();
    }

    /** 清理无效或 v1.7.0 遗留的「未命名设备」可疑绑定：没有明确绑定就绝不显示已绑定。 */
    private void sanitizeHrBinding(SharedPreferences sp) {
        if (sp == null) return;
        String addr = sp.getString("hr_device_address", "");
        String name = sp.getString("hr_device_name", "");
        if (addr == null || addr.trim().isEmpty()) {
            if (sp.contains("hr_device_address") || sp.contains("hr_device_name")) {
                sp.edit().remove("hr_device_address").remove("hr_device_name").apply();
            }
            return;
        }
        if (!sp.getBoolean("hr_binding_health_v171", false)) {
            sp.edit().putBoolean("hr_binding_health_v171", true).apply();
            boolean unnamed = name == null || name.trim().isEmpty()
                    || BleHrClient.UNNAMED_DEVICE.equals(name.trim());
            if (!BleHrClient.isValidAddress(addr) || unnamed) {
                sp.edit().remove("hr_device_address").remove("hr_device_name").apply();
                RawLogger.write(this, "EVENT", "BLE_HR_BINDING_CLEARED|reason=LEGACY_UNNAMED_OR_INVALID|addr=" + addr);
                return;
            }
        }
        if (!BleHrClient.isValidAddress(addr)) {
            sp.edit().remove("hr_device_address").remove("hr_device_name").apply();
        }
    }

    private String hrBindingSummary() {
        SharedPreferences sp = getSharedPreferences(PREF, MODE_PRIVATE);
        String addr = sp.getString("hr_device_address", "");
        String name = sp.getString("hr_device_name", "");
        if (!BleHrClient.isValidAddress(addr)) return "当前未绑定任何设备";
        if (name == null || name.trim().isEmpty() || BleHrClient.UNNAMED_DEVICE.equals(name.trim())) {
            return "已绑定未命名设备（" + addr + "）";
        }
        return "已绑定 " + name.trim() + "（" + addr + "）";
    }

    /** 解除绑定；返回之前是否确实绑定了设备，未绑定时不谎报「已解除」。 */
    private boolean clearHrBinding(TextView bindingText) {
        SharedPreferences sp = getSharedPreferences(PREF, MODE_PRIVATE);
        String addr = sp.getString("hr_device_address", "");
        boolean had = BleHrClient.isValidAddress(addr);
        sp.edit().remove("hr_device_address").remove("hr_device_name").remove("hr_auth_key").apply();
        if (bindingText != null) updateHrBindingText(bindingText);
        if (mapView != null) mapView.clearHrCompanion();
        if (had) {
            RawLogger.write(this, "EVENT", "BLE_HR_UNBOUND|address=" + addr);
            if (tracking) {
                startService(new Intent(MainActivity.this, TrackService.class)
                        .setAction(TrackService.ACTION_HR_RECONNECT));
            }
        }
        return had;
    }

    private void bindHrDevice(String addr, String name, TextView bindingText) {
        if (!BleHrClient.isValidAddress(addr)) {
            Toast.makeText(this, "设备地址无效，未绑定", Toast.LENGTH_SHORT).show();
            return;
        }
        String n = name == null ? "" : name.trim();
        SharedPreferences spBind = getSharedPreferences(PREF, MODE_PRIVATE);
        SharedPreferences.Editor edBind = spBind.edit()
                .putString("hr_device_address", addr)
                .putString("hr_device_name", n);
        if (!addr.equals(spBind.getString("hr_device_address", ""))) edBind.remove("hr_auth_key");
        edBind.apply();
        if (bindingText != null) updateHrBindingText(bindingText);
        if (mapView != null) mapView.clearHrCompanion();
        RawLogger.write(this, "EVENT", "BLE_HR_BOUND|name=" + n + "|address=" + addr);
        boolean needKeyHint = BleHrClient.isHuamiLegacyKeyName(n)
                && BleHrClient.normalizeAuthKey(spBind.getString("hr_auth_key", "")) == null;
        boolean band9ProHint = BleHrClient.isXiaomiBand9ProName(n);
        String extraHint = needKeyHint
                ? "\n如为不支持心率广播的老款，请在「更多功能 → 心率设备」或运动模式里点「小米/华米手环密钥」填入 32 位密钥"
                : (band9ProHint ? "\n小米手环 9 Pro 请先将固件升级到 2025 年 10 月及以后版本，并在手环「设置 → 蓝牙心率广播」开启；不需要密钥" : "");
        Toast.makeText(this, "已绑定 " + (n.isEmpty() || BleHrClient.UNNAMED_DEVICE.equals(n) ? addr : n)
                + "，开始运动后自动连接" + extraHint,
                Toast.LENGTH_LONG).show();
        if (tracking) {
            startService(new Intent(MainActivity.this, TrackService.class)
                    .setAction(TrackService.ACTION_HR_RECONNECT));
        }
    }

    private void updateHrBindingText(TextView tv) {
        if (tv == null) return;
        SharedPreferences sp = getSharedPreferences(PREF, MODE_PRIVATE);
        String addr = sp.getString("hr_device_address", "");
        String name = sp.getString("hr_device_name", "");
        if (!BleHrClient.isValidAddress(addr)) {
            if (!TextUtils.isEmpty(addr) || sp.contains("hr_device_name")) {
                sp.edit().remove("hr_device_address").remove("hr_device_name").apply();
            }
            tv.setText("心率设备：未绑定（当前没有绑定任何设备；可选）");
            return;
        }
        String shown = (name == null || name.trim().isEmpty())
                ? BleHrClient.UNNAMED_DEVICE : name.trim();
        boolean hasKey = BleHrClient.normalizeAuthKey(sp.getString("hr_auth_key", "")) != null;
        tv.setText("心率设备：已绑定 " + shown + "（" + addr + "）\n"
                + "如不是你的设备，请点「解除绑定」\n"
                + "小米/华米密钥：" + (hasKey ? "已设置（仅本机，用于老款手环 3–6）" : "未设置（标准心率广播设备无需密钥）"));
    }

    /** v1.8.0 小米 / 华米老款 Huami 密钥：只保存在本机，不联网、不上传、不写入日志；用于本地蓝牙认证。 */
    private void showHuamiKeyDialog() {
        final SharedPreferences sp = getSharedPreferences(PREF, MODE_PRIVATE);
        final String addr = sp.getString("hr_device_address", "");
        if (!BleHrClient.isValidAddress(addr)) {
            Toast.makeText(this, "请先扫描并绑定手环，再设置密钥", Toast.LENGTH_SHORT).show();
            return;
        }
        final EditText et = new EditText(this);
        et.setSingleLine(true);
        et.setHint("32 位十六进制 auth key");
        et.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
        et.setTypeface(android.graphics.Typeface.MONOSPACE);
        et.setInputType(android.text.InputType.TYPE_CLASS_TEXT
                | android.text.InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD);
        String cur = sp.getString("hr_auth_key", "");
        if (!TextUtils.isEmpty(cur)) et.setText(cur);
        et.setSelection(et.getText().length());
        FrameLayout wrap = new FrameLayout(this);
        wrap.setPadding(dp(18), dp(4), dp(18), 0);
        wrap.addView(et, new FrameLayout.LayoutParams(
                android.view.ViewGroup.LayoutParams.MATCH_PARENT,
                android.view.ViewGroup.LayoutParams.WRAP_CONTENT));
        new AlertDialog.Builder(this)
                .setTitle("小米/华米手环密钥（老款可选）")
                .setMessage("适用：不支持心率广播的小米手环 3–6、部分华米 / Amazfit 设备。\n"
                        + "密钥为 32 位十六进制字符（16 字节），从官方 App 绑定信息中提取。\n"
                        + "小米手环 7 / 8 / 9 / 9 Pro / 10 及红米手表等新款无需填写，请直接使用「蓝牙心率广播」。\n"
                        + "只保存在本机，不联网、不上传、不写入日志和 .data。\n"
                        + "当前设备：" + hrBindingSummary())
                .setView(wrap)
                .setPositiveButton("保存", new DialogInterface.OnClickListener() {
                    @Override public void onClick(DialogInterface d, int w) {
                        String norm = BleHrClient.normalizeAuthKey(et.getText().toString());
                        if (norm == null) {
                            Toast.makeText(MainActivity.this,
                                    "密钥格式不对：需要 32 位十六进制（0-9、a-f）", Toast.LENGTH_LONG).show();
                            return;
                        }
                        sp.edit().putString("hr_auth_key", norm).apply();
                        RawLogger.write(MainActivity.this, "EVENT", "HUAMI_KEY_SET|address=" + addr);
                        Toast.makeText(MainActivity.this, "已保存密钥（仅本机）；开始运动时本地认证", Toast.LENGTH_LONG).show();
                        reconnectHrIfTracking();
                    }
                })
                .setNeutralButton("清除密钥", new DialogInterface.OnClickListener() {
                    @Override public void onClick(DialogInterface d, int w) {
                        boolean had = BleHrClient.normalizeAuthKey(sp.getString("hr_auth_key", "")) != null;
                        sp.edit().remove("hr_auth_key").apply();
                        RawLogger.write(MainActivity.this, "EVENT", "HUAMI_KEY_CLEARED|address=" + addr);
                        Toast.makeText(MainActivity.this,
                                had ? "已清除密钥" : "当前未设置密钥", Toast.LENGTH_SHORT).show();
                        reconnectHrIfTracking();
                    }
                })
                .setNegativeButton("取消", null)
                .show();
    }

    private void reconnectHrIfTracking() {
        if (tracking) {
            startService(new Intent(MainActivity.this, TrackService.class)
                    .setAction(TrackService.ACTION_HR_RECONNECT));
        }
    }

    /** 更多功能 → 心率设备：先展示绑定状态与操作入口，避免一打开就直接进入扫描误触绑定。 */
    private void showHrDeviceDialog() {
        final TextView status = new TextView(this);
        status.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15);
        status.setPadding(dp(20), dp(12), dp(20), dp(8));
        updateHrBindingText(status);
        LinearLayout hrBox = new LinearLayout(this);
        hrBox.setOrientation(LinearLayout.VERTICAL);
        hrBox.addView(status);
        Button keyBtn = miniButton("小米/华米手环密钥（老款 3–6，可选）", new View.OnClickListener() {
            @Override public void onClick(View v) { showHuamiKeyDialog(); }
        });
        LinearLayout.LayoutParams klp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, dp(42));
        klp.setMargins(dp(12), dp(2), dp(12), dp(6));
        keyBtn.setLayoutParams(klp);
        hrBox.addView(keyBtn);
        new AlertDialog.Builder(this)
                .setTitle("心率设备（BLE 手环 / 手表 / 心率带）")
                .setView(hrBox)
                .setPositiveButton("扫描并绑定", new DialogInterface.OnClickListener() {
                    @Override public void onClick(DialogInterface d, int w) { openHrScanDialog(null); }
                })
                .setNeutralButton("解除绑定", new DialogInterface.OnClickListener() {
                    @Override public void onClick(DialogInterface d, int w) {
                        boolean had = clearHrBinding(null);
                        Toast.makeText(MainActivity.this,
                                had ? "已解除心率设备绑定" : "当前未绑定任何设备",
                                Toast.LENGTH_SHORT).show();
                    }
                })
                .setNegativeButton("关闭", null)
                .show();
    }

    /** v1.7.3 扫描列表项：区分广播包是否声明标准心率服务 0x180D，仅用于排序与提示，不作为过滤条件。 */
    private static final class HrScanItem {
        final String address;
        final String name;
        final int rssi;
        final boolean advertisesHr;
        HrScanItem(String address, String name, int rssi, boolean advertisesHr) {
            this.address = address;
            this.name = name;
            this.rssi = rssi;
            this.advertisesHr = advertisesHr;
        }
    }

    private String hrScanLine(HrScanItem item) {
        String shownName = BleHrClient.UNNAMED_DEVICE.equals(item.name)
                ? item.name + "（无广播名，请谨慎绑定）" : item.name;
        StringBuilder sb = new StringBuilder();
        sb.append(shownName).append("  [").append(item.advertisesHr ? "心率广播" : "未声明心率广播").append("]");
        sb.append("\n").append(item.address).append(" · 信号 ").append(item.rssi).append(" dBm");
        if (!item.advertisesHr && BleHrClient.isXiaomiBand9ProName(item.name)) {
            sb.append("\n小米手环 9 Pro：请将固件升级到 2025 年 10 月及以后版本，并在手环「设置 → 蓝牙心率广播」开启（不需要密钥）");
        } else if (!item.advertisesHr && BleHrClient.isXiaomiName(item.name)) {
            sb.append("\n小米 / 红米设备：请在「手环 设置 → 蓝牙心率广播」或「小米运动健康 → 设备 → 心率广播」开启");
        }
        return sb.toString();
    }

    /** 扫描附近广播标准心率服务的 BLE 设备并绑定（仅前台扫描 10 秒；点选设备后需再次确认才会绑定）。 */
    private void openHrScanDialog(final TextView bindingText) {
        if (!BleHrClient.hasPermissions(this)) {
            pendingBleScan = true;
            pendingHrBindingText = bindingText;
            requestPermissions(BleHrClient.requiredPermissions(), REQ_BLE_PERMS);
            return;
        }
        if (scanClient != null) {
            try { scanClient.stopScan(); } catch (Throwable ignored) { }
        }
        scanClient = new BleHrClient(this);
        if (!scanClient.isBluetoothEnabled()) {
            new AlertDialog.Builder(this)
                    .setTitle("蓝牙未开启")
                    .setMessage("请开启系统蓝牙后，再扫描支持「心率广播」的手环 / 手表 / 心率带。")
                    .setPositiveButton("打开蓝牙设置", new DialogInterface.OnClickListener() {
                        @Override public void onClick(DialogInterface d, int w) {
                            try { startActivity(new Intent(Settings.ACTION_BLUETOOTH_SETTINGS)); }
                            catch (Throwable t) { Toast.makeText(MainActivity.this, "请手动打开系统蓝牙", Toast.LENGTH_SHORT).show(); }
                        }
                    })
                    .setNegativeButton("取消", null)
                    .show();
            return;
        }
        final java.util.List<HrScanItem> items = new java.util.ArrayList<>();
        final ArrayAdapter<String> adapter = new ArrayAdapter<>(this,
                android.R.layout.simple_list_item_1, new java.util.ArrayList<String>());
        scanClient.setListener(new BleHrClient.Listener() {
            @Override public void onScanResult(String address, String name, int rssi, boolean advertisesHr) {
                for (HrScanItem it : items) if (it.address.equals(address)) return;
                HrScanItem item = new HrScanItem(address, name, rssi, advertisesHr);
                int pos = items.size();
                if (advertisesHr) {
                    pos = 0;
                    while (pos < items.size() && items.get(pos).advertisesHr) pos++;
                }
                items.add(pos, item);
                adapter.insert(hrScanLine(item), pos);
            }
            @Override public void onState(String state, boolean connected) {
                if (!TextUtils.isEmpty(state)) tvStatus.setText("心率设备：" + state);
            }
            @Override public void onHeartRate(int bpm) { }
            @Override public void onRssi(int rssi) { }
        });
        final AlertDialog dlg = new AlertDialog.Builder(this)
                .setTitle("扫描心率设备 · " + hrBindingSummary() + "（点选后需确认）")
                .setAdapter(adapter, new DialogInterface.OnClickListener() {
                    @Override public void onClick(DialogInterface d, int which) {
                        if (which < 0 || which >= items.size()) return;
                        final HrScanItem item = items.get(which);
                        final String addr = item.address;
                        final String name = item.name;
                        final String shownName = BleHrClient.UNNAMED_DEVICE.equals(name)
                                ? name + "（无广播名）" : name;
                        new AlertDialog.Builder(MainActivity.this)
                                .setTitle("确认绑定心率设备")
                                .setMessage("设备：" + shownName + "\n地址：" + addr
                                        + (item.advertisesHr ? "\n广播：已声明标准心率服务 0x180D"
                                                : "\n广播：未声明 0x180D（连接后仍会尝试发现心率服务）")
                                        + (!item.advertisesHr && BleHrClient.isXiaomiBand9ProName(item.name)
                                                ? "\n提示：9 Pro 需在固件 2025-10 及以后版本的手环「设置 → 蓝牙心率广播」中开启，不需要密钥"
                                                : "")
                                        + "\n\n如果不是你的手环 / 手表 / 心率带，请点「取消」，不会绑定。")
                                .setPositiveButton("绑定该设备", new DialogInterface.OnClickListener() {
                                    @Override public void onClick(DialogInterface dd, int ww) {
                                        bindHrDevice(addr, name, bindingText);
                                    }
                                })
                                .setNegativeButton("取消", null)
                                .show();
                    }
                })
                .setNegativeButton("停止扫描", null)
                .setNeutralButton("解除绑定", new DialogInterface.OnClickListener() {
                    @Override public void onClick(DialogInterface d, int which) {
                        boolean had = clearHrBinding(bindingText);
                        Toast.makeText(MainActivity.this,
                                had ? "已解除心率设备绑定" : "当前未绑定任何设备",
                                Toast.LENGTH_SHORT).show();
                    }
                })
                .create();
        scanDialog = dlg;
        dlg.setOnDismissListener(new DialogInterface.OnDismissListener() {
            @Override public void onDismiss(DialogInterface d) {
                if (scanClient != null) { try { scanClient.stopScan(); } catch (Throwable ignored) { } }
                scanDialog = null;
            }
        });
        dlg.show();
        scanClient.startScan();
        new android.os.Handler(android.os.Looper.getMainLooper()).postDelayed(new Runnable() {
            @Override public void run() {
                if (scanClient != null) { try { scanClient.stopScan(); } catch (Throwable ignored) { } }
                if (dlg.isShowing()) dlg.setTitle("扫描已停止 · " + hrBindingSummary() + "（带[心率广播]的设备优先显示；小米手环 9 Pro 请在手环「设置 → 蓝牙心率广播」开启）");
            }
        }, 10000);
    }

    private void startReplay() {
        if (loadedData.points.size() < 2) {
            Toast.makeText(this, "暂无足够轨迹点可回放，请先记录或加载历史记录", Toast.LENGTH_SHORT).show();
            return;
        }
        replayHandler.removeCallbacks(replayTick);
        replaying = true;
        replayPos = 0f;
        btnReplay.setText("停止回放");
        mapView.setReplayFraction(0f);
        replayHandler.postDelayed(replayTick, 60);
        Toast.makeText(this, "回放中，点击「停止回放」恢复完整轨迹", Toast.LENGTH_SHORT).show();
    }

    private void stopReplay() {
        replaying = false;
        replayHandler.removeCallbacks(replayTick);
        if (btnReplay != null) btnReplay.setText("回放");
        if (mapView != null) mapView.setReplayFraction(1f);
    }

    @Override protected void onDestroy() {
        sensorUiHandler.removeCallbacks(sensorUiTick);
        replayHandler.removeCallbacks(replayTick);
        precacheHandler.removeCallbacks(precacheTick);
        autoTileHandler.removeCallbacks(autoTileTick);
        gpsWatchHandler.removeCallbacksAndMessages(null);
        nearbyHandler.removeCallbacksAndMessages(null);
        debugOverlayHandler.removeCallbacksAndMessages(null);
        if (nearbyRadio != null) {
            try { nearbyRadio.stopBroadcast(); } catch (Throwable ignored) { }
            try { nearbyRadio.stopScan(); } catch (Throwable ignored) { }
        }
        if (previewSensors != null) previewSensors.stop();
        previewSensors = null;
        if (scanClient != null) {
            try { scanClient.stopScan(); } catch (Throwable ignored) { }
            scanClient = null;
        }
        RawLogger.flushNow();
        try { unregisterReceiver(receiver); } catch (Throwable ignored) { }
        try { unregisterReceiver(loadArchiveReceiver); } catch (Throwable ignored) { }
        super.onDestroy();
    }
}
