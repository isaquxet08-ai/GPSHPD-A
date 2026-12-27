package com.gpshp.tracker;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
import android.content.DialogInterface;
import android.content.Intent;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Path;
import android.location.GnssStatus;
import android.location.Location;
import android.location.LocationListener;
import android.location.LocationManager;
import android.location.OnNmeaMessageListener;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.hardware.Sensor;
import android.hardware.SensorEvent;
import android.hardware.SensorEventListener;
import android.hardware.SensorManager;
import android.text.InputType;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;

/**
 * v1.9.16 BETA · 360° 卫星雷达图（绿点 + 卫星信息）。
 *
 * 中心为天顶（90°），外圈为地平（0°），正北朝上，顺时针 0–360°。
 * v1.9.17：观测点用手机实时经纬度（GPS/网络持续更新），头顶筛选用手机
 * 当前指向（加速度计 + 磁力计求出的方位与仰角）作圆锥视场，雷达图画准星。
 * 三源同屏叠加：
 *  · 本机 GNSS / NMEA：真实射频接收到的卫星（绿点，白边 = 参与定位）；
 *  · 本地 TLE + SGP4：此刻头顶理论可见的全部卫星（空心青点）；
 *  · Web SDR 节点 API：节点上报的卫星（绿色三角）或节点 GPS 跟踪数。
 *
 * 全部内容由用户手动开启 BETA 后进入，默认关闭，不上传本机位置与轨迹。
 */
public class SkyActivity extends Activity {
    private static final int SRC_GNSS = 0, SRC_TLE = 1, SRC_SDR = 2;
    private static final int REQ_IMPORT_TLE = 9101;

    private final Handler handler = new Handler(Looper.getMainLooper());
    private final NmeaSky.Fix nmeaFix = new NmeaSky.Fix();
    private volatile List<Dot> gnssDots = new ArrayList<>();
    private volatile List<Dot> tleDots = new ArrayList<>();
    private volatile List<Dot> sdrDots = new ArrayList<>();
    private volatile String sdrStatus = "";
    private volatile String sdrError = "";
    private volatile boolean showGnss = true, showTle = true, showSdr = true;

    private List<Sgp4.Sat> tleSats = new ArrayList<>();
    private double obsLat = 0, obsLon = 0, obsAltKm = 0;
    private boolean hasObs = false;
    private boolean liveLoc = false;      // 观测点来自手机实时定位
    private long lastLocMs = 0;
    private String locSource = "";

    // v1.9.17 手机姿态（实时仰角 + 方位）
    private SensorManager sensorMgr;
    private SensorEventListener sensorCb;
    private final float[] acc = new float[3], mag = new float[3];
    private final float[] rot = new float[9];
    private volatile PhoneAttitude.Aim phoneAim;
    private long lastAimDrawMs = 0;
    private int aimAxis = PhoneAttitude.AXIS_TOP;
    private int coneDeg = 30;

    private TextView tvHead, tvSub, tvNote;
    private RadarView radar;
    private LocationManager lm;
    private LocationListener locCb;
    private GnssStatus.Callback gnssCb;
    private OnNmeaMessageListener nmeaCb;

    /** 雷达图上的一个绿点/标记。 */
    static final class Dot {
        final float az, el, snr;
        final String label;
        final int constellation, source;
        final boolean used;
        final double rangeKm;
        float px, py;

        Dot(String label, int constellation, float az, float el, float snr,
            boolean used, int source, double rangeKm) {
            this.label = label;
            this.constellation = constellation;
            this.az = az;
            this.el = el;
            this.snr = snr;
            this.used = used;
            this.source = source;
            this.rangeKm = rangeKm;
        }
    }

    @Override protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        boolean night = true;
        try {
            night = getSharedPreferences("gpshp_state", MODE_PRIVATE).getBoolean("night_mode", true);
        } catch (Throwable ignored) { }
        final int bg = night ? Color.parseColor("#0B1410") : Color.parseColor("#F4F8F5");
        final int fg = night ? Color.parseColor("#E6F2E9") : Color.parseColor("#1B3324");
        final int dim = night ? Color.parseColor("#9DB5A4") : Color.parseColor("#5B7263");

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(bg);
        root.setPadding(dp(10), dp(8), dp(10), dp(8));

        tvHead = new TextView(this);
        tvHead.setText("360° 卫星雷达 · 正在采集");
        tvHead.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 15);
        tvHead.setTypeface(null, android.graphics.Typeface.BOLD);
        tvHead.setTextColor(fg);
        root.addView(tvHead);

        tvSub = new TextView(this);
        tvSub.setText("中心 = 天顶 90°，外圈 = 地平 0°，正北朝上；手机实时经纬度 + 仰角指向，点绿点看卫星信息");
        tvSub.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 10);
        tvSub.setTextColor(dim);
        root.addView(tvSub);

        radar = new RadarView(this, night);
        LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f);
        root.addView(radar, rlp);

        tvNote = new TextView(this);
        tvNote.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 10);
        tvNote.setTextColor(dim);
        tvNote.setMinHeight(dp(32));
        root.addView(tvNote);

        // 操作行（自动换行）
        LinearLayout bar = new LinearLayout(this);
        bar.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout row1 = new LinearLayout(this);
        row1.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout row2 = new LinearLayout(this);
        row2.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout row3 = new LinearLayout(this);
        row3.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        col.addView(row1);
        col.addView(row2);
        col.addView(row3);
        bar.addView(col, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        final Button btnSrc = miniBtn("源：实测+TLE+SDR", night);
        btnSrc.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                toggleSources(btnSrc);
            }
        });
        row1.addView(btnSrc, btnParams());

        Button btnTle = miniBtn("刷新 TLE", night);
        btnTle.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { refreshTle(); }
        });
        row1.addView(btnTle, btnParams());

        Button btnImport = miniBtn("导入 .tle", night);
        btnImport.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                try {
                    Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT);
                    i.addCategory(Intent.CATEGORY_OPENABLE);
                    i.setType("*/*");
                    startActivityForResult(i, REQ_IMPORT_TLE);
                } catch (Throwable t) {
                    Toast.makeText(SkyActivity.this, "无法打开文件选择器", Toast.LENGTH_SHORT).show();
                }
            }
        });
        row1.addView(btnImport, btnParams());

        Button btnNode = miniBtn("Web SDR 节点", night);
        btnNode.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { configureNode(); }
        });
        row2.addView(btnNode, btnParams());

        Button btnList = miniBtn("头顶清单", night);
        btnList.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { showOverheadList(); }
        });
        row2.addView(btnList, btnParams());

        final Button btnAim = miniBtn("瞄准：手机顶部", night);
        btnAim.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                aimAxis = (aimAxis == PhoneAttitude.AXIS_TOP)
                        ? PhoneAttitude.AXIS_SCREEN : PhoneAttitude.AXIS_TOP;
                btnAim.setText(aimAxis == PhoneAttitude.AXIS_TOP
                        ? "瞄准：手机顶部" : "瞄准：屏幕正面");
                phoneAim = null;
                updateHeader();
                radar.invalidate();
            }
        });
        row3.addView(btnAim, btnParams());

        final Button btnCone = miniBtn("视场：±30°", night);
        btnCone.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                coneDeg = coneDeg == 15 ? 30 : (coneDeg == 30 ? 45 : 15);
                btnCone.setText("视场：±" + coneDeg + "°");
                updateHeader();
                radar.invalidate();
            }
        });
        row3.addView(btnCone, btnParams());

        Button btnLoc = miniBtn("重定位", night);
        btnLoc.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                startLiveLocation();
                if (hasObs) {
                    Toast.makeText(SkyActivity.this,
                            String.format(java.util.Locale.US, "当前观测点 %.4f, %.4f（%s）",
                                    obsLat, obsLon, locSource), Toast.LENGTH_SHORT).show();
                } else {
                    Toast.makeText(SkyActivity.this, "尚未定位，可先开 GPS 或手动输入坐标",
                            Toast.LENGTH_SHORT).show();
                }
            }
        });
        row3.addView(btnLoc, btnParams());

        root.addView(bar);
        setContentView(root);

        loadObserver();
        tleSats = TleStore.cachedSats(this);
        startGnss();
        startLiveLocation();
        startAttitude();
        tick.run();
        handler.postDelayed(sdrTick, 1500);
        if (!SdrNode.loadEndpoint(this).isEmpty()) handler.postDelayed(sdrTick, 600);
    }

    private LinearLayout.LayoutParams btnParams() {
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(0, dp(34), 1f);
        p.setMargins(dp(2), dp(3), dp(2), dp(3));
        return p;
    }

    private Button miniBtn(String text, boolean night) {
        Button b = new Button(this);
        b.setText(text);
        b.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11);
        b.setPadding(dp(2), 0, dp(2), 0);
        b.setAllCaps(false);
        b.setTextColor(Color.parseColor(night ? "#D7F2DE" : "#1B3324"));
        b.setBackgroundColor(Color.parseColor(night ? "#1B3A29" : "#DCEBDF"));
        return b;
    }

    private int dp(int v) {
        return (int) dpF(v);
    }

    private float dpF(float v) {
        return TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP,
                v, getResources().getDisplayMetrics());
    }

    private void setObserver(double lat, double lon, double altKm, boolean live, String src) {
        if (!TileMapView.isValidGeo(lat, lon)) return;
        obsLat = lat;
        obsLon = lon;
        obsAltKm = altKm;
        hasObs = true;
        liveLoc = live;
        locSource = src;
        lastLocMs = System.currentTimeMillis();
    }

    private void loadObserver() {
        try {
            if (TrackService.sHasFix && TileMapView.isValidGeo(TrackService.sLat, TrackService.sLon)) {
                setObserver(TrackService.sLat, TrackService.sLon, TrackService.sAlt / 1000.0,
                        true, "记录定位");
            }
        } catch (Throwable ignored) { }
        if (!hasObs) {
            try {
                lm = (LocationManager) getSystemService(Context.LOCATION_SERVICE);
                Location loc = lm == null ? null : lm.getLastKnownLocation(LocationManager.GPS_PROVIDER);
                String src = "GPS 缓存";
                if (loc == null && lm != null) {
                    loc = lm.getLastKnownLocation(LocationManager.NETWORK_PROVIDER);
                    src = "网络定位";
                }
                if (loc != null) {
                    setObserver(loc.getLatitude(), loc.getLongitude(), loc.getAltitude() / 1000.0,
                            true, src);
                }
            } catch (Throwable ignored) { }
        }
        if (!hasObs) {
            askObserverCoords();
        }
    }

    /** 持续请求本机实时定位，让 TLE 头顶计算始终跟随用户当前经纬度。 */
    @SuppressWarnings("deprecation")
    private void startLiveLocation() {
        try {
            if (lm == null) lm = (LocationManager) getSystemService(Context.LOCATION_SERVICE);
            if (lm == null) return;
            if (locCb == null) {
                locCb = new LocationListener() {
                    @Override public void onLocationChanged(Location loc) {
                        if (loc == null) return;
                        setObserver(loc.getLatitude(), loc.getLongitude(),
                                loc.hasAltitude() ? loc.getAltitude() / 1000.0 : 0,
                                true, "GPS 实时");
                        computeTle();
                        updateHeader();
                        radar.invalidate();
                    }
                    @Override public void onStatusChanged(String provider, int status, android.os.Bundle extras) { }
                    @Override public void onProviderEnabled(String provider) { }
                    @Override public void onProviderDisabled(String provider) { }
                };
            }
            try {
                lm.requestLocationUpdates(LocationManager.GPS_PROVIDER, 1500L, 2f, locCb);
            } catch (Throwable ignored) { }
            try {
                lm.requestLocationUpdates(LocationManager.NETWORK_PROVIDER, 5000L, 10f, locCb);
            } catch (Throwable ignored) { }
        } catch (SecurityException e) {
            Toast.makeText(this, "未授权定位权限，头顶卫星将使用手动坐标", Toast.LENGTH_SHORT).show();
        } catch (Throwable t) {
            RawLogger.error(this, "SKY_LOC_START", t);
        }
    }

    private void stopLiveLocation() {
        try {
            if (lm != null && locCb != null) lm.removeUpdates(locCb);
        } catch (Throwable ignored) { }
    }

    /** 加速度计 + 磁力计融合，实时求手机指向的方位角与仰角。 */
    private void startAttitude() {
        try {
            sensorMgr = (SensorManager) getSystemService(Context.SENSOR_SERVICE);
            if (sensorMgr == null) return;
            final Sensor a = sensorMgr.getDefaultSensor(Sensor.TYPE_ACCELEROMETER);
            final Sensor m = sensorMgr.getDefaultSensor(Sensor.TYPE_MAGNETIC_FIELD);
            if (a == null || m == null) return;
            sensorCb = new SensorEventListener() {
                @Override public void onSensorChanged(SensorEvent e) {
                    if (e == null || e.values == null || e.values.length < 3) return;
                    if (e.sensor.getType() == Sensor.TYPE_ACCELEROMETER) {
                        System.arraycopy(e.values, 0, acc, 0, 3);
                    } else if (e.sensor.getType() == Sensor.TYPE_MAGNETIC_FIELD) {
                        System.arraycopy(e.values, 0, mag, 0, 3);
                    } else return;
                    try {
                        if (SensorManager.getRotationMatrix(rot, null, acc, mag)) {
                            PhoneAttitude.Aim aim = PhoneAttitude.fromRotationMatrix(rot, aimAxis);
                            if (aim != null) {
                                phoneAim = aim;
                                long now = System.currentTimeMillis();
                                if (now - lastAimDrawMs > 120) {
                                    lastAimDrawMs = now;
                                    radar.invalidate();
                                }
                            }
                        }
                    } catch (Throwable ignored) { }
                }
                @Override public void onAccuracyChanged(Sensor s, int accuracy) { }
            };
            sensorMgr.registerListener(sensorCb, a, SensorManager.SENSOR_DELAY_UI);
            sensorMgr.registerListener(sensorCb, m, SensorManager.SENSOR_DELAY_UI);
        } catch (Throwable t) {
            RawLogger.error(this, "SKY_SENSOR_START", t);
        }
    }

    private void stopAttitude() {
        try {
            if (sensorMgr != null && sensorCb != null) sensorMgr.unregisterListener(sensorCb);
        } catch (Throwable ignored) { }
    }

    private void askObserverCoords() {
        final EditText lat = new EditText(this);
        lat.setHint("纬度，如 31.2304");
        lat.setInputType(InputType.TYPE_CLASS_NUMBER | InputType.TYPE_NUMBER_FLAG_DECIMAL
                | InputType.TYPE_NUMBER_FLAG_SIGNED);
        final EditText lon = new EditText(this);
        lon.setHint("经度，如 121.4737");
        lon.setInputType(InputType.TYPE_CLASS_NUMBER | InputType.TYPE_NUMBER_FLAG_DECIMAL
                | InputType.TYPE_NUMBER_FLAG_SIGNED);
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(16), dp(8), dp(16), dp(4));
        box.addView(lat);
        box.addView(lon);
        new AlertDialog.Builder(this)
                .setTitle("观测者坐标（用于计算头顶卫星）")
                .setMessage("尚未获得本机定位。可先开始一次记录，或在此手动输入经纬度。")
                .setView(box)
                .setPositiveButton("确定", new DialogInterface.OnClickListener() {
                    @Override public void onClick(DialogInterface d, int w) {
                        try {
                            double a = Double.parseDouble(lat.getText().toString().trim());
                            double o = Double.parseDouble(lon.getText().toString().trim());
                            if (TileMapView.isValidGeo(a, o)) {
                                setObserver(a, o, 0, false, "手动坐标");
                                updateHeader();
                            } else Toast.makeText(SkyActivity.this, "坐标不合法", Toast.LENGTH_SHORT).show();
                        } catch (Throwable t) {
                            Toast.makeText(SkyActivity.this, "请输入数字坐标", Toast.LENGTH_SHORT).show();
                        }
                    }
                })
                .setNegativeButton("稍后", null)
                .show();
    }

    @SuppressWarnings("deprecation")
    private void startGnss() {
        try {
            lm = (LocationManager) getSystemService(Context.LOCATION_SERVICE);
            if (lm == null) return;
            gnssCb = new GnssStatus.Callback() {
                @Override public void onSatelliteStatusChanged(GnssStatus status) {
                    if (status == null) return;
                    List<Dot> list = new ArrayList<>();
                    int used = 0;
                    for (int i = 0; i < status.getSatelliteCount(); i++) {
                        float el = status.getElevationDegrees(i);
                        if (el < 0) continue;
                        boolean inUse = status.usedInFix(i);
                        if (inUse) used++;
                        int svid = status.getSvid(i);
                        int c = NmeaSky.constellationFromAndroid(status.getConstellationType(i));
                        if (c == NmeaSky.CONST_UNKNOWN) c = NmeaSky.constellationOfPrn(svid);
                        String name = NmeaSky.constellationName(c) + " " + svid;
                        list.add(new Dot(name, c, status.getAzimuthDegrees(i), el,
                                status.getCn0DbHz(i), inUse, SRC_GNSS, 0));
                    }
                    gnssDots = list;
                    try {
                        if (TrackService.sHasFix) {
                            setObserver(TrackService.sLat, TrackService.sLon,
                                    TrackService.sAlt / 1000.0, true, "记录定位");
                        }
                    } catch (Throwable ignored) { }
                }
            };
            lm.registerGnssStatusCallback(gnssCb, handler);
            nmeaCb = new OnNmeaMessageListener() {
                @Override public void onNmeaMessage(String message, long timestamp) {
                    if (nmeaFix.sats.size() > 160) nmeaFix.clearSats();
                    NmeaSky.feed(message, nmeaFix);
                }
            };
            if (Build.VERSION.SDK_INT >= 30) lm.addNmeaListener(nmeaCb, handler);
            else lm.addNmeaListener(nmeaCb);
        } catch (Throwable t) {
            RawLogger.error(this, "SKY_GNSS_START", t);
        }
    }

    private void stopGnss() {
        try {
            if (lm != null && gnssCb != null) lm.unregisterGnssStatusCallback(gnssCb);
            if (lm != null && nmeaCb != null) {
                if (Build.VERSION.SDK_INT >= 30) lm.removeNmeaListener(nmeaCb);
                else lm.removeNmeaListener(nmeaCb);
            }
        } catch (Throwable ignored) { }
    }

    private final Runnable tick = new Runnable() {
        @Override public void run() {
            computeTle();
            updateHeader();
            radar.invalidate();
            handler.removeCallbacks(this);
            handler.postDelayed(this, 2000);
        }
    };

    private final Runnable sdrTick = new Runnable() {
        @Override public void run() {
            String ep = SdrNode.loadEndpoint(SkyActivity.this);
            if (!ep.isEmpty()) {
                final String url = ep;
                new Thread(new Runnable() {
                    @Override public void run() {
                        final SdrNode.Result res = SdrNode.query(url);
                        handler.post(new Runnable() {
                            @Override public void run() {
                                List<Dot> list = new ArrayList<>();
                                for (int i = 0; i < res.sats.size(); i++) {
                                    NmeaSky.Sat s = res.sats.get(i);
                                    if (s.elev < 0) continue;
                                    list.add(new Dot(s.id, s.constellation, s.azim, s.elev,
                                            s.snr, true, SRC_SDR, 0));
                                }
                                sdrDots = list;
                                sdrStatus = res.status;
                                sdrError = res.error;
                                updateHeader();
                                radar.invalidate();
                            }
                        });
                    }
                }, "gpshp-websdr").start();
            }
            handler.removeCallbacks(this);
            handler.postDelayed(this, 10000);
        }
    };

    private void computeTle() {
        if (!hasObs || tleSats.isEmpty()) { tleDots = new ArrayList<>(); return; }
        long now = System.currentTimeMillis();
        List<Dot> list = new ArrayList<>();
        for (int i = 0; i < tleSats.size(); i++) {
            Sgp4.Sat s = tleSats.get(i);
            Sgp4.Look lk = Sgp4.look(s, now, obsLat, obsLon, obsAltKm);
            if (lk == null || lk.el < 0) continue;
            int c = Sgp4.constellationOf(s.name);
            list.add(new Dot(s.name, c, lk.az, lk.el, -1f, false, SRC_TLE, lk.rangeKm));
        }
        tleDots = list;
    }

    private void updateHeader() {
        int g = gnssDots.size(), gu = 0;
        for (int i = 0; i < g; i++) if (gnssDots.get(i).used) gu++;
        String dop = nmeaFix.hdop > 0 ? " · HDOP " + String.format(java.util.Locale.US, "%.1f", nmeaFix.hdop) : "";
        tvHead.setText("360° 卫星雷达 · 实测 " + g + "（锁定 " + gu + "）· 头顶 " + tleDots.size()
                + " · SDR " + sdrDots.size() + dop);
        StringBuilder sb = new StringBuilder();
        if (hasObs) sb.append(String.format(java.util.Locale.US, "观测点 %.4f, %.4f（%s）",
                obsLat, obsLon, locSource));
        else sb.append("未设定观测点");
        if (phoneAim != null) {
            sb.append(String.format(java.util.Locale.US,
                    "\n手机指向 方位 %.0f° · 仰角 %.0f°（%s，视场 ±%d°）",
                    phoneAim.az, phoneAim.el,
                    aimAxis == PhoneAttitude.AXIS_TOP ? "手机顶部" : "屏幕正面", coneDeg));
        } else {
            sb.append("\n手机姿态：等待传感器（抬起手机指向天空）");
        }
        sb.append(" · 绿点=实测锁定 / 青圈=TLE推算 / 绿三角=Web SDR");
        if (!sdrStatus.isEmpty()) sb.append("\n").append(sdrStatus);
        else if (!sdrError.isEmpty()) sb.append("\nWeb SDR：").append(sdrError);
        tvNote.setText(sb.toString());
    }

    private void toggleSources(Button btn) {
        // 循环切换三种常用组合
        if (showGnss && showTle && showSdr) {
            showSdr = false; btn.setText("源：实测+TLE");
        } else if (showGnss && showTle) {
            showTle = false; btn.setText("源：仅实测");
        } else if (showGnss) {
            showGnss = false; showTle = true; btn.setText("源：仅 TLE");
        } else {
            showGnss = true; showTle = true; showSdr = !SdrNode.loadEndpoint(this).isEmpty();
            btn.setText(showSdr ? "源：实测+TLE+SDR" : "源：实测+TLE");
        }
        updateHeader();
        radar.invalidate();
    }

    private void refreshTle() {
        long last = TleStore.lastFetchMs(this);
        long hours = last > 0 ? (System.currentTimeMillis() - last) / 3600000L : 999;
        Runnable doFetch = new Runnable() {
            @Override public void run() {
                final String text = TleStore.fetch(TleStore.GROUPS);
                handler.post(new Runnable() {
                    @Override public void run() {
                        if (text == null) {
                            Toast.makeText(SkyActivity.this, "CelesTrak 拉取失败，可稍后重试或手动导入 .tle",
                                    Toast.LENGTH_LONG).show();
                            return;
                        }
                        TleStore.save(SkyActivity.this, text);
                        getSharedPreferences("gpshp_state", MODE_PRIVATE)
                                .edit().putLong(TleStore.KEY_LAST_FETCH, System.currentTimeMillis()).apply();
                        tleSats = Sgp4.parseText(text);
                        computeTle();
                        updateHeader();
                        radar.invalidate();
                        Toast.makeText(SkyActivity.this, "已更新 " + tleSats.size() + " 颗 TLE 轨道根数",
                                Toast.LENGTH_SHORT).show();
                    }
                });
            }
        };
        if (hours < 6) {
            new AlertDialog.Builder(this)
                    .setTitle("TLE 已缓存")
                    .setMessage("距上次更新约 " + hours + " 小时。CelesTrak 每 2 小时更新，建议 6 小时后再拉取。仍要现在强制更新？")
                    .setPositiveButton("强制刷新", new DialogInterface.OnClickListener() {
                        @Override public void onClick(DialogInterface d, int w) {
                            Toast.makeText(SkyActivity.this, "正在从 CelesTrak 拉取…", Toast.LENGTH_SHORT).show();
                            new Thread(doFetch, "gpshp-tle").start();
                        }
                    })
                    .setNegativeButton("取消", null)
                    .show();
        } else {
            Toast.makeText(this, "正在从 CelesTrak 拉取…", Toast.LENGTH_SHORT).show();
            new Thread(doFetch, "gpshp-tle").start();
        }
    }

    private void configureNode() {
        final EditText et = new EditText(this);
        et.setText(SdrNode.loadEndpoint(this));
        et.setHint("http://host:8073/status 或自建 API URL / host:port");
        et.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI);
        new AlertDialog.Builder(this)
                .setTitle("Web SDR 前端 API")
                .setMessage("支持 KiwiSDR /status（显示节点 GPS 跟踪数），或自建前端返回 " +
                        "{\"satellites\":[{\"name\":\"GPS PRN21\",\"az\":210,\"el\":45,\"snr\":38}]}，或每行 NAME AZ EL [SNR]。\n" +
                        "留空即关闭节点；本机坐标与轨迹不会上传。")
                .setView(et)
                .setPositiveButton("保存并连接", new DialogInterface.OnClickListener() {
                    @Override public void onClick(DialogInterface d, int w) {
                        String ep = et.getText().toString().trim();
                        SdrNode.saveEndpoint(SkyActivity.this, ep);
                        showSdr = !ep.isEmpty();
                        if (showSdr) {
                            handler.removeCallbacks(sdrTick);
                            handler.postDelayed(sdrTick, 100);
                        } else {
                            sdrDots = new ArrayList<>();
                            sdrStatus = "";
                            sdrError = "";
                        }
                        updateHeader();
                        radar.invalidate();
                    }
                })
                .setNegativeButton("取消", null)
                .show();
    }

    /** 手机抬起（指向仰角 ≥15°）时按手机指向圆锥视场筛选，否则退回全天顶 ≥10°。 */
    private boolean usingAim() {
        return phoneAim != null && phoneAim.el >= 15f;
    }

    private List<Dot> overheadCandidates() {
        computeTle();
        final boolean useAim = usingAim();
        final PhoneAttitude.Aim ref = phoneAim;
        List<Dot> list = new ArrayList<>();
        for (int i = 0; i < tleDots.size(); i++) {
            Dot d = tleDots.get(i);
            if (d.el < 0) continue;
            if (useAim) {
                if (PhoneAttitude.inCone(ref, d.az, d.el, coneDeg)) list.add(d);
            } else if (d.el >= 10f) {
                list.add(d);
            }
        }
        Collections.sort(list, new Comparator<Dot>() {
            @Override public int compare(Dot a, Dot b) {
                if (useAim && ref != null) {
                    return Float.compare(
                            PhoneAttitude.angleBetween(ref.az, ref.el, a.az, a.el),
                            PhoneAttitude.angleBetween(ref.az, ref.el, b.az, b.el));
                }
                return Float.compare(b.el, a.el);
            }
        });
        return list;
    }

    private void showOverheadList() {
        final List<Dot> list = overheadCandidates();
        final boolean useAim = usingAim();
        if (list.isEmpty()) {
            Toast.makeText(this, "当前" + (useAim ? "手机指向视场" : "头顶 10° 以上")
                    + "暂无卫星；可扩大视场或先点「刷新 TLE」", Toast.LENGTH_LONG).show();
            return;
        }
        int max = Math.min(40, list.size());
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(10), dp(6), dp(10), dp(6));
        for (int i = 0; i < max; i++) {
            Dot d = list.get(i);
            TextView tv = new TextView(this);
            String line = (i + 1) + ". " + d.label + "\n   方位 " + Math.round(d.az) + "° · 仰角 "
                    + Math.round(d.el) + "° · 距离 " + Math.round(d.rangeKm) + " km";
            if (useAim && phoneAim != null) {
                line += " · 偏离指向 "
                        + Math.round(PhoneAttitude.angleBetween(phoneAim.az, phoneAim.el, d.az, d.el)) + "°";
            }
            tv.setText(line);
            tv.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 11);
            tv.setTextColor(Color.parseColor("#1B3324"));
            tv.setPadding(0, dp(4), 0, dp(4));
            box.addView(tv);
        }
        ScrollView sv = new ScrollView(this);
        sv.addView(box);
        String title = useAim && phoneAim != null
                ? String.format(java.util.Locale.US, "手机指向 ±%d°（方位 %.0f° / 仰角 %.0f°）· %d 颗",
                        coneDeg, phoneAim.az, phoneAim.el, list.size())
                : "头顶卫星（仰角 ≥10°）· 共 " + list.size() + " 颗";
        new AlertDialog.Builder(this)
                .setTitle(title)
                .setView(sv)
                .setPositiveButton("关闭", null)
                .show();
    }

    @Override protected void onActivityResult(int req, int res, Intent data) {
        super.onActivityResult(req, res, data);
        if (req == REQ_IMPORT_TLE && res == RESULT_OK && data != null && data.getData() != null) {
            Uri uri = data.getData();
            String text = TleStore.importUri(this, uri);
            if (text == null) Toast.makeText(this, "导入失败：不是有效的 TLE 文件", Toast.LENGTH_LONG).show();
            else {
                tleSats = Sgp4.parseText(text);
                computeTle();
                updateHeader();
                radar.invalidate();
                Toast.makeText(this, "已导入 " + tleSats.size() + " 颗卫星（完全离线）",
                        Toast.LENGTH_SHORT).show();
            }
        }
    }

    @Override protected void onDestroy() {
        handler.removeCallbacksAndMessages(null);
        stopGnss();
        stopLiveLocation();
        stopAttitude();
        super.onDestroy();
    }

    /** 360° 极坐标雷达 Canvas：中心天顶，外圈地平，正北朝上。 */
    private final class RadarView extends View {
        final boolean night;
        final Paint pLine, pGrid, pText, pGnss, pGnssUsed, pTle, pTleHit, pSdr, pAim, pAimCone;

        RadarView(Context c, boolean night) {
            super(c);
            this.night = night;
            pLine = new Paint(Paint.ANTI_ALIAS_FLAG);
            pLine.setStyle(Paint.Style.STROKE);
            pLine.setStrokeWidth(dp(1));
            pLine.setColor(Color.parseColor(night ? "#2A4B38" : "#B8D2BF"));
            pGrid = new Paint(Paint.ANTI_ALIAS_FLAG);
            pGrid.setStyle(Paint.Style.STROKE);
            pGrid.setStrokeWidth(dp(1));
            pGrid.setColor(Color.parseColor(night ? "#1D3728" : "#D0E2D5"));
            pText = new Paint(Paint.ANTI_ALIAS_FLAG);
            pText.setTextAlign(Paint.Align.CENTER);
            pText.setTextSize(dp(11));
            pText.setColor(Color.parseColor(night ? "#8EB59A" : "#4B6B55"));
            pGnss = new Paint(Paint.ANTI_ALIAS_FLAG);
            pGnss.setColor(Color.parseColor("#76C88C"));
            pGnss.setStyle(Paint.Style.FILL);
            pGnssUsed = new Paint(Paint.ANTI_ALIAS_FLAG);
            pGnssUsed.setColor(Color.parseColor("#2EE66B"));
            pGnssUsed.setStyle(Paint.Style.FILL);
            pGnssUsed.setStrokeWidth(dpF(1.2f));
            pGnssUsed.setStyle(Paint.Style.FILL_AND_STROKE);
            pTle = new Paint(Paint.ANTI_ALIAS_FLAG);
            pTle.setStyle(Paint.Style.STROKE);
            pTle.setStrokeWidth(dpF(1.4f));
            pTle.setColor(Color.parseColor("#26C6DA"));
            pTleHit = new Paint(Paint.ANTI_ALIAS_FLAG);
            pTleHit.setStyle(Paint.Style.STROKE);
            pTleHit.setStrokeWidth(dpF(2.4f));
            pTleHit.setColor(Color.parseColor("#7CFFEE"));
            pSdr = new Paint(Paint.ANTI_ALIAS_FLAG);
            pSdr.setStyle(Paint.Style.FILL);
            pSdr.setColor(Color.parseColor("#B2FF59"));
            pAim = new Paint(Paint.ANTI_ALIAS_FLAG);
            pAim.setStyle(Paint.Style.STROKE);
            pAim.setStrokeWidth(dpF(1.6f));
            pAim.setColor(Color.parseColor("#FFD54F"));
            pAimCone = new Paint(Paint.ANTI_ALIAS_FLAG);
            pAimCone.setStyle(Paint.Style.STROKE);
            pAimCone.setStrokeWidth(dpF(1f));
            pAimCone.setColor(Color.parseColor(night ? "#6B5C2E" : "#C7B268"));
        }

        @Override protected void onDraw(Canvas c) {
            super.onDraw(c);
            int w = getWidth(), h = getHeight();
            if (w < 40 || h < 40) return;
            float cx = w / 2f, cy = h / 2f;
            float R = Math.min(w, h) / 2f - dp(24);
            if (R < 20) return;

            // 同心仰角圈
            for (int el = 0; el <= 60; el += 30) {
                float r = R * (90f - el) / 90f;
                c.drawCircle(cx, cy, r, el == 0 ? pLine : pGrid);
            }
            // 方位辐射线
            for (int az = 0; az < 360; az += 30) {
                double rad = az * Math.PI / 180.0;
                c.drawLine(cx, cy, (float) (cx + R * Math.sin(rad)),
                        (float) (cy - R * Math.cos(rad)), pGrid);
            }
            // 方位标注
            c.drawText("N", cx, cy - R - dp(6), pText);
            c.drawText("S", cx, cy + R + dp(14), pText);
            c.drawText("E", cx + R + dp(11), cy + dp(4), pText);
            c.drawText("W", cx - R - dp(11), cy + dp(4), pText);
            c.drawText("60°", cx + R / 3f + dp(10), cy - dp(3), pText);
            c.drawText("30°", cx + R * 2f / 3f + dp(10), cy - dp(3), pText);

            // v1.9.17 手机指向准星 + 视场圈（方位/仰角来自姿态传感器）
            PhoneAttitude.Aim aim = phoneAim;
            if (aim != null && aim.el >= 0) {
                float ar = R * (90f - Math.min(90f, aim.el)) / 90f;
                double arad = aim.az * Math.PI / 180.0;
                float ax = cx + (float) (ar * Math.sin(arad));
                float ay = cy - (float) (ar * Math.cos(arad));
                c.drawCircle(ax, ay, R * coneDeg / 90f, pAimCone);
                c.drawLine(ax - dp(9), ay, ax + dp(9), ay, pAim);
                c.drawLine(ax, ay - dp(9), ax, ay + dp(9), pAim);
                c.drawCircle(ax, ay, dpF(3.5f), pAim);
            }

            List<Dot> dots = new ArrayList<>();
            if (showGnss) dots.addAll(gnssDots);
            if (showTle) dots.addAll(tleDots);
            if (showSdr) dots.addAll(sdrDots);
            // 先画 TLE 空心圈，再画实测/SDR 绿点，保证绿点在上层
            for (int i = 0; i < dots.size(); i++) {
                Dot d = dots.get(i);
                if (d.source != SRC_TLE || d.el < 0) continue;
                float r = R * (90f - Math.min(90f, d.el)) / 90f;
                double rad = d.az * Math.PI / 180.0;
                d.px = cx + (float) (r * Math.sin(rad));
                d.py = cy - (float) (r * Math.cos(rad));
                boolean hit = usingAim() && PhoneAttitude.inCone(aim, d.az, d.el, coneDeg);
                c.drawCircle(d.px, d.py, dpF(4.5f), hit ? pTleHit : pTle);
            }
            for (int i = 0; i < dots.size(); i++) {
                Dot d = dots.get(i);
                if (d.source == SRC_TLE || d.el < 0) continue;
                float r = R * (90f - Math.min(90f, d.el)) / 90f;
                double rad = d.az * Math.PI / 180.0;
                d.px = cx + (float) (r * Math.sin(rad));
                d.py = cy - (float) (r * Math.cos(rad));
                if (d.source == SRC_SDR) {
                    Path tri = new Path();
                    tri.moveTo(d.px, d.py - dp(6));
                    tri.lineTo(d.px + dpF(5.5f), d.py + dpF(4.5f));
                    tri.lineTo(d.px - dpF(5.5f), d.py + dpF(4.5f));
                    tri.close();
                    c.drawPath(tri, pSdr);
                } else {
                    float rad2 = d.used ? dpF(6f) : dpF(4f);
                    c.drawCircle(d.px, d.py, rad2, d.used ? pGnssUsed : pGnss);
                    if (d.used) {
                        Paint edge = new Paint(Paint.ANTI_ALIAS_FLAG);
                        edge.setStyle(Paint.Style.STROKE);
                        edge.setStrokeWidth(dp(1));
                        edge.setColor(Color.WHITE);
                        c.drawCircle(d.px, d.py, rad2, edge);
                    }
                }
            }
        }

        @Override public boolean onTouchEvent(MotionEvent ev) {
            if (ev.getAction() != MotionEvent.ACTION_UP) return true;
            List<Dot> all = new ArrayList<>();
            if (showGnss) all.addAll(gnssDots);
            if (showTle) all.addAll(tleDots);
            if (showSdr) all.addAll(sdrDots);
            Dot best = null;
            float bestD = dp(26);
            for (int i = 0; i < all.size(); i++) {
                Dot d = all.get(i);
                float dist = (float) Math.hypot(d.px - ev.getX(), d.py - ev.getY());
                if (dist < bestD) { bestD = dist; best = d; }
            }
            if (best == null) return true;
            String src = best.source == SRC_GNSS ? "本机 GNSS / NMEA"
                    : (best.source == SRC_TLE ? "TLE + SGP4 推算" : "Web SDR 节点");
            String info = "卫星：" + best.label + "\n来源：" + src
                    + "\n星座：" + NmeaSky.constellationName(best.constellation)
                    + "\n方位：" + String.format(java.util.Locale.US, "%.1f°", best.az)
                    + " · 仰角：" + String.format(java.util.Locale.US, "%.1f°", best.el)
                    + (best.snr > 0 ? "\n信噪比：" + String.format(java.util.Locale.US, "%.1f dB", best.snr) : "")
                    + (best.rangeKm > 0 ? "\n斜距：" + Math.round(best.rangeKm) + " km" : "")
                    + (best.source == SRC_GNSS ? "\n参与定位：" + (best.used ? "是" : "否") : "");
            new AlertDialog.Builder(SkyActivity.this)
                    .setTitle("卫星信息")
                    .setMessage(info)
                    .setPositiveButton("关闭", null)
                    .show();
            return true;
        }
    }
}
