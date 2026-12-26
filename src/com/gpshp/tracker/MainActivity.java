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
import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.Typeface;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Environment;
import android.provider.Settings;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowInsets;
import android.widget.Button;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.io.ByteArrayOutputStream;
import java.util.List;

public class MainActivity extends Activity {
    private static final String PREF = "gpshp_state";
    private static final int MATCH_PARENT = ViewGroup.LayoutParams.MATCH_PARENT;
    private static final int WRAP_CONTENT = ViewGroup.LayoutParams.WRAP_CONTENT;
    private static final int REQ_PERMISSIONS = 101;
    private static final int REQ_SAF_TREE = 102;
    private static final int REQ_BG_LOCATION = 103;

    private TileMapView mapView;
    private Button btnRecord, btnSave, btnContinue, btnPause, btnReplay, btnMapMode;
    private TextView tvStats, tvStatus, tvTitleAccount;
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
                int gps = intent.getIntExtra("gps", 0);
                int bei = intent.getIntExtra("beidou", 0);
                String provider = intent.getStringExtra("provider");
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
                loadedData.points.add(p);
                loadedData.steps = lastSteps;
                loadedData.stepSource = lastStepSource == null ? "ESTIMATED" : lastStepSource;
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
                            if (!parsed.points.isEmpty()) {
                                loadedData = parsed;
                                // 仍在记录时跟随当前点；已停止时自动缩放显示整条红线
                                mapView.setTrack(loadedData, !tracking);
                            }
                        }
                    } catch (Throwable ignored) { }
                    loadedData.lastSaveTime = GpshpData.nowString();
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
                loadedData = new GpshpData();
                SharedPreferences sp = getSharedPreferences(PREF, MODE_PRIVATE);
                loadedData.accountName = sp.getString("account_name", "GPSHP 用户");
                loadedData.accountId = sp.getString("account_id", "");
                currentFileName = "";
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
                if (intent.hasExtra("paused")) {
                    paused = intent.getBooleanExtra("paused", paused);
                    updatePauseButton();
                }
            }
        }
    };

    @Override protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        RawLogger.init(this);
        SharedPreferences sp = getSharedPreferences(PREF, MODE_PRIVATE);
        loadedData.accountName = sp.getString("account_name", "GPSHP 用户");
        loadedData.accountId = sp.getString("account_id", "");

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(Color.parseColor("#F5F5F5"));
        if (Build.VERSION.SDK_INT >= 35) {
            try { getWindow().setDecorFitsSystemWindows(false); } catch (Throwable ignored) { }
        }
        root.setOnApplyWindowInsetsListener(new View.OnApplyWindowInsetsListener() {
            @Override public WindowInsets onApplyWindowInsets(View v, WindowInsets insets) {
                v.setPadding(insets.getSystemWindowInsetLeft(), insets.getSystemWindowInsetTop(),
                        insets.getSystemWindowInsetRight(), insets.getSystemWindowInsetBottom());
                return insets;
            }
        });
        setContentView(root);

        // 顶部标题栏
        LinearLayout header = new LinearLayout(this);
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
        panel.setOrientation(LinearLayout.VERTICAL);
        panel.setPadding(dp(10), dp(8), dp(10), dp(10));
        panel.addView(row(new Button[]{
                btnRecord = button("开始记录", true),
                btnSave = button("保存/下载 .data", false)
        }, new float[]{1.3f, 1f}));
        panel.addView(row(new Button[]{
                button("历史记录", false),
                btnContinue = button("继续当天记录", false),
                button("红线活动图 PNG", false)
        }, new float[]{1f, 1.1f, 1.2f}));
        panel.addView(row(new Button[]{
                button("账户设置", false),
                button("定位权限", false),
                button("存储授权", false)
        }, new float[]{1f, 1f, 1f}));
        panel.addView(row(new Button[]{
                button("原样日志", false),
                button("定位诊断", false),
                button("传感器", false)
        }, new float[]{1f, 1f, 1f}));
        btnPause = button("暂停记录", false);
        Button btnMore = button("更多功能", false);
        btnReplay = button("回放", false);
        panel.addView(row(new Button[]{
                btnPause, btnMore, btnReplay
        }, new float[]{1f, 1f, 1f}));
        root.addView(panel, new LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT));

        btnRecord.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                if (tracking) {
                    stopService(new Intent(MainActivity.this, TrackService.class)
                            .setAction(TrackService.ACTION_STOP));
                    setTracking(false);
                } else {
                    ensurePermissions();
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
        // 其他按钮在 row() 中统一设置监听器（按文字区分）
        setActions(panel);

        IntentFilter filter = new IntentFilter();
        filter.addAction(TrackService.ACTION_LOCATION);
        filter.addAction(TrackService.ACTION_SAVED);
        filter.addAction(TrackService.ACTION_STATUS);
        filter.addAction(TrackService.ACTION_SENSOR_INFO);
        filter.addAction(TrackService.ACTION_COMPASS);
        filter.addAction(TrackService.ACTION_SEGMENT);
        registerReceiver(receiver, filter);
        tracking = isServiceRunning();
        setTracking(tracking);
        updateStats();
        refreshTitleAccount();
        RawLogger.write(this, "EVENT", "ACTIVITY_CREATE|serviceRunning=" + tracking
                + "|logFile=" + TrackStore.logLocationDescription(this) + RawLogger.fileName());
        updatePauseButton();
        if (!tracking) checkRecovery();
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
        return r;
    }

    private Button button(String text, boolean primary) {
        Button b = new Button(this);
        b.setText(text);
        b.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 13);
        b.setAllCaps(false);
        b.setBackgroundColor(Color.parseColor(primary ? "#E53935" : "#FFFFFF"));
        b.setTextColor(Color.parseColor(primary ? "#FFFFFF" : "#424242"));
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
        lastAutoTileMs = now;
        lastTileZoom = z;
        lastTileLat = lat;
        lastTileLon = lon;
        if (n > 0) {
            RawLogger.write(this, "EVENT", "AUTO_TILE_PREFETCH|mode=" + TileMapView.mapModeName()
                    + "|z=" + z + "|count=" + n);
            tvStatus.setText("已自动下载周边" + TileMapView.mapModeName() + "瓦片 " + n
                    + " 块（当前 Z" + z + "，缩放 / 移动后自动补齐）");
        } else if (n == -2) {
            tvStatus.setText("瓦片缓存目录不可写：请先点「存储授权」");
        }
    }

    private void setTracking(boolean on) {
        tracking = on;
        btnRecord.setText(on ? "停止记录" : "开始记录");
        btnRecord.setBackgroundColor(Color.parseColor(on ? "#424242" : "#E53935"));
        btnContinue.setVisibility(on || currentFileName.isEmpty() ? View.GONE : View.VISIBLE);
        if (!on) {
            paused = false;
            stopReplay();
        }
        updatePauseButton();
    }

    private void updatePauseButton() {
        if (btnPause == null) return;
        btnPause.setText(paused ? "继续记录" : "暂停记录");
        btnPause.setTextColor(Color.parseColor(paused ? "#E53935" : "#424242"));
    }

    private boolean isServiceRunning() {
        ActivityManager am = (ActivityManager) getSystemService(ACTIVITY_SERVICE);
        if (am == null) return false;
        for (ActivityManager.RunningServiceInfo info : am.getRunningServices(64)) {
            if (TrackService.class.getName().equals(info.service.getClassName())) return true;
        }
        return false;
    }

    private void startTrackingService() {
        Intent i = new Intent(this, TrackService.class).setAction(TrackService.ACTION_START);
        if (loadedData.points.size() > 0 && !currentFileName.isEmpty()) {
            i.putExtra(TrackService.EXTRA_POINTS, loadedData.serialize());
            i.putExtra(TrackService.EXTRA_FILE, currentFileName);
        }
        startService(i);
        setTracking(true);
    }

    private void saveLoadedData() {
        if (loadedData.points.isEmpty()) {
            Toast.makeText(this, "暂无轨迹点，请先开始记录或加载历史记录", Toast.LENGTH_SHORT).show();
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
            Toast.makeText(this, "暂无轨迹点可导出活动图，请先开始记录或加载历史记录", Toast.LENGTH_LONG).show();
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
                                            if (!PhotoStore.shareLast(MainActivity.this)) {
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
        double dist = loadedData.totalDistanceMeters();
        long dur = loadedData.durationSeconds();
        String d = dist >= 1000 ? String.format(java.util.Locale.US, "%.2f km", dist / 1000)
                : String.format(java.util.Locale.US, "%.0f m", dist);
        double alt = loadedData.hasAltitudeData() ? loadedData.points.get(loadedData.points.size() - 1).alt : lastAlt;
        double gain = loadedData.hasAltitudeData() ? loadedData.altitudeGainMeters() : lastElevGain;
        int steps = loadedData.steps > 0 ? loadedData.steps : lastSteps;
        String src = "BAROMETER".equals(lastAltSource) ? "气压" : "GNSS";
        String ss = loadedData.steps > 0 ? loadedData.stepSource
                : (lastStepSource == null ? "" : lastStepSource);
        String stepSrc = ("SENSOR".equals(ss) || "STEP_COUNTER".equals(ss)
                || "STEP_DETECTOR".equals(ss)) ? "传感器" : "估算";
        tvStats.setText(String.format(java.util.Locale.US,
                "距离 %s   ·   用时 %02d:%02d:%02d   ·   轨迹点 %d\n"
                + "GPS %d / 北斗 %d   ·   海拔 %.1f m (%s)   ·   爬升 +%.1f m   ·   步数 %d(%s)",
                d, dur / 3600, (dur % 3600) / 60, dur % 60,
                loadedData.points.size(), mapView.gpsCount(), mapView.beidouCount(),
                alt, src, gain, steps, stepSrc));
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
        new AlertDialog.Builder(this)
                .setTitle("GPSHP 账户信息")
                .setMessage("账户信息会写入 .data 文件，并在保存后显示于右上角")
                .setView(box)
                .setPositiveButton("保存", new DialogInterface.OnClickListener() {
                    @Override public void onClick(DialogInterface d, int which) {
                        loadedData.accountName = etName.getText().toString().trim();
                        if (loadedData.accountName.isEmpty()) loadedData.accountName = "GPSHP 用户";
                        loadedData.accountId = etId.getText().toString().trim();
                        getSharedPreferences(PREF, MODE_PRIVATE).edit()
                                .putString("account_name", loadedData.accountName)
                                .putString("account_id", loadedData.accountId).apply();
                        refreshTitleAccount();
                        mapView.setSaveNotice("账户：" + loadedData.accountName);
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
            CharSequence[] items = new CharSequence[entries.size()];
            java.text.SimpleDateFormat fmt = new java.text.SimpleDateFormat("MM-dd HH:mm", java.util.Locale.US);
            for (int i = 0; i < entries.size(); i++) {
                TrackStore.Summary e = entries.get(i);
                items[i] = e.name + "\n  " + fmt.format(new java.util.Date(e.modified))
                        + " · " + String.format(java.util.Locale.US, "%.1f KB", e.size / 1024.0);
            }
            new AlertDialog.Builder(this)
                    .setTitle("加载保存记录（点击加载后可继续记录）")
                    .setItems(items, new DialogInterface.OnClickListener() {
                        @Override public void onClick(DialogInterface dialog, int which) {
                            try {
                                TrackStore.Summary e = entries.get(which);
                                String content = TrackStore.read(MainActivity.this, e.name);
                                if (content == null) {
                                    Toast.makeText(MainActivity.this, "读取失败：" + e.name, Toast.LENGTH_LONG).show();
                                    return;
                                }
                                loadedData = GpshpData.parse(content);
                                currentFileName = e.name;
                                // 加载历史后自动居中并缩放到整条轨迹，避免红线在视野外看不到
                                mapView.setTrack(loadedData, true);
                                mapView.setAccount(loadedData.accountName, loadedData.accountId);
                                mapView.setSaveNotice("已加载 " + e.name);
                                tvStatus.setText("文件：" + e.source + "/" + e.name);
                                updateStats();
                                refreshTitleAccount();
                                setTracking(tracking);
                                RawLogger.write(MainActivity.this, "EVENT", "HISTORY_LOAD_OK|file=" + e.name
                                        + "|points=" + loadedData.points.size());
                                Toast.makeText(MainActivity.this, "加载完成，如果当天还在走动，点击「继续当天记录」即可接着记录", Toast.LENGTH_LONG).show();
                            } catch (Throwable t) {
                                RawLogger.error(MainActivity.this, "HISTORY_LOAD_FAILED", t);
                                Toast.makeText(MainActivity.this, "加载失败：" + t.getMessage(), Toast.LENGTH_LONG).show();
                            }
                        }
                    })
                    .setNegativeButton("关闭", null)
                    .show();
        } catch (Throwable t) {
            RawLogger.error(this, "HISTORY_LIST_FAILED", t);
            Toast.makeText(this, "读取历史记录失败：" + t.getMessage(), Toast.LENGTH_LONG).show();
        }
    }

    private void showPermissionGuide() {
        new AlertDialog.Builder(this)
                .setTitle("免费定位权限（GPS / 北斗）")
                .setMessage("本应用使用系统免费 GPS / 北斗 / 网络定位，不收取费用。\n" +
                        "1. 请允许「仅使用期间允许」精确位置；需要在后台持续记录时可选择「始终允许」。\n" +
                        "2. 北斗与 GPS 由手机 GNSS 芯片联合接收，应用会显示参与定位的卫星数量。")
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

    private void showRawLog() {
        String crash = RawLogger.readCrash(this);
        String recent = RawLogger.readRecent(this, 6000);
        String head = (crash != null && crash.length() > 0)
                ? "===== 崩溃堆栈 " + RawLogger.crashFileName() + " =====\n" + crash + "\n===== 原样日志 =====\n" : "";
        final String log = head + (recent == null
                ? "暂无原样日志。启动记录后会自动写入原始 Location / NMEA / 卫星状态。\n" : recent);
        final String path = TrackStore.logLocationDescription(this) + RawLogger.fileName();
        ScrollView sv = new ScrollView(this);
        TextView tv = new TextView(this);
        tv.setText(log);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 10);
        tv.setTypeface(Typeface.MONOSPACE);
        tv.setTextIsSelectable(true);
        tv.setPadding(dp(12), dp(8), dp(12), dp(8));
        sv.addView(tv);
        AlertDialog.Builder b = new AlertDialog.Builder(this)
                .setTitle("原样定位日志（未做任何修改）\n" + path)
                .setView(sv)
                .setPositiveButton("关闭", null);
        if (recent != null && recent.length() > 0) {
            b.setNegativeButton("复制日志", new DialogInterface.OnClickListener() {
                @Override public void onClick(DialogInterface d, int which) {
                    android.content.ClipboardManager cm = (android.content.ClipboardManager)
                            getSystemService(Context.CLIPBOARD_SERVICE);
                    if (cm != null) cm.setPrimaryClip(android.content.ClipData.newPlainText("GPSHP 原样日志", log));
                    Toast.makeText(MainActivity.this, "已复制，可直接粘贴发给排查", Toast.LENGTH_SHORT).show();
                }
            });
            b.setNeutralButton("分享日志", new DialogInterface.OnClickListener() {
                @Override public void onClick(DialogInterface d, int which) {
                    Intent share = new Intent(Intent.ACTION_SEND);
                    share.setType("text/plain");
                    share.putExtra(Intent.EXTRA_SUBJECT, "GPSHP 原样日志 " + RawLogger.fileName());
                    share.putExtra(Intent.EXTRA_TEXT, log);
                    startActivity(Intent.createChooser(share, "分享原样日志"));
                }
            });
        }
        b.show();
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
                + "4. 无气压计硬件的机型，海拔自动使用 GPS/北斗（误差约 5–15 m）；"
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
                + "· 若本机没有气压计硬件，海拔自动走 GPS/北斗（误差约 5–15 m）。\n";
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
        // Android 10+ 计步传感器必需；否则 STEP_COUNTER / STEP_DETECTOR 会被系统拒绝注册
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
        }
    }

    @Override protected void onResume() {
        super.onResume();
        tvStatus.setText("存储位置：" + TrackStore.locationDescription(this));
        tracking = isServiceRunning();
        setTracking(tracking);
        ensurePermissions();
        autoTileHandler.removeCallbacks(autoTileTick);
        autoTileHandler.postDelayed(autoTileTick, 900);
    }

    @Override protected void onStop() {
        autoTileHandler.removeCallbacks(autoTileTick);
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
        final String[] items = {
                "导出轨迹（GPX / KML / CSV）",
                "预缓存" + TileMapView.mapModeName() + "瓦片（当前视图）",
                "存储管理（日志 / 瓦片 / 活动图）",
                "记录设置（低功耗 / 自动分段 / 权限引导）",
                (mapView.isSpeedColorMode() ? "速度着色：已开启（点击关闭）" : "速度着色：已关闭（点击开启）"),
                "切换底图：街道地图 / 卫星影像（当前：" + TileMapView.mapModeName() + "）"
        };
        new AlertDialog.Builder(this)
                .setTitle("更多功能")
                .setItems(items, new DialogInterface.OnClickListener() {
                    @Override public void onClick(DialogInterface d, int which) {
                        if (which == 0) showExportDialog();
                        else if (which == 1) startPrecache();
                        else if (which == 2) showStorageManager();
                        else if (which == 3) showRecordSettings();
                        else if (which == 4) {
                            boolean on = !mapView.isSpeedColorMode();
                            mapView.setSpeedColorMode(on);
                            Toast.makeText(MainActivity.this, on
                                    ? "速度着色：蓝=慢 · 绿=步行 · 橙=快 · 红=很快"
                                    : "已恢复红线轨迹", Toast.LENGTH_LONG).show();
                        } else if (which == 5) {
                            toggleMapMode();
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
        tvStatus.setText("开始预缓存" + TileMapView.mapModeName() + "：" + TileMapView.precacheProgress());
        precacheHandler.removeCallbacks(precacheTick);
        precacheHandler.postDelayed(precacheTick, 800);
        Toast.makeText(this, "开始下载当前区域" + TileMapView.mapModeName() + "瓦片（保持地图不动）", Toast.LENGTH_SHORT).show();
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
            if (rec.points == null || rec.points.size() < 2) {
                f.delete();
                return;
            }
            String msg = "检测到上次未正常结束（崩溃或被系统杀掉）前的轨迹：\n\n"
                    + rec.points.size() + " 个点 · "
                    + String.format(java.util.Locale.US, "%.0f m", rec.totalDistanceMeters())
                    + " · " + rec.durationSeconds() + " 秒\n开始：" + rec.startTime
                    + "\n\n是否恢复到地图并保存为 .data？";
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
                                mapView.setTrack(loadedData, true);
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
        if (previewSensors != null) previewSensors.stop();
        previewSensors = null;
        RawLogger.flushNow();
        try { unregisterReceiver(receiver); } catch (Throwable ignored) { }
        super.onDestroy();
    }
}
