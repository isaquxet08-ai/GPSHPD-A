package com.gpshp.tracker;

import android.annotation.SuppressLint;
import android.app.Activity;
import android.content.SharedPreferences;
import android.graphics.Color;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.util.DisplayMetrics;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

/**
 * v1.9.8 实验性功能 · JSON 受控插件（type = "control"）的受控面板。
 *
 * - 由用户加载的 JSON 插件声明，exported=false，只能由本应用在插件系统开启时启动；
 * - Dialog 风格可移动 Activity（按住标题栏拖动，位置保存在 gpshp_state 的 control_win_x / control_win_y）；
 * - JSON 里声明申请的能力（caps：status / control）与动作（actions：pause / resume / lap / stop）；
 * - 打开前必须由用户逐项授权（JsonGrantDialog）；授权绑定插件 JSON 内容指纹，内容变化即失效；
 * - 每次点击动作都重新校验：插件系统开启、插件仍已安装且启用、动作在声明范围内、授权覆盖 control 能力；
 *   校验通过后走 {@link PluginControl#exec}（与 Binder 网关同一套执行逻辑，只能控制已开始的记录，不能 start）；
 * - 插件系统关闭 / 插件停用 / 被移除 / 内容被替换时，窗口在下次刷新或 onResume 时立即结束。
 */
public class ControlPanelActivity extends Activity {
    public static final String EXTRA_TITLE = "control_title";
    public static final String EXTRA_REFRESH_MS = "control_refresh_ms";
    public static final String EXTRA_PLUGIN_ID = "control_plugin_id";

    private static final String PREF = "gpshp_state";
    private static final String KEY_WIN_X = "control_win_x";
    private static final String KEY_WIN_Y = "control_win_y";

    private final Handler handler = new Handler(Looper.getMainLooper());
    private TextView tvTitle, tvStatus, tvAuth;
    private LinearLayout actionRow;
    private Button btnGrant;
    private JsonPlugin.Plugin current;
    private String pluginId = "";
    private String pluginTitle = "受控面板";
    private String actionsSignature = "";
    private int refreshMs = JsonPlugin.DEFAULT_REFRESH_MS;

    private final Runnable tick = new Runnable() {
        @Override public void run() {
            if (isFinishing() || isDestroyed()) return;
            if (!refreshNow()) return;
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
        JsonPlugin.Plugin p = JsonPlugin.findInstalled(this, pluginId);
        if (p == null || !p.isControl() || !JsonPlugin.isEnabled(this, pluginId)) {
            finish();
            return;
        }
        current = p;
        setupWindow();
        buildUi();
        handler.removeCallbacks(tick);
        handler.post(tick);
    }

    private void readExtras(android.content.Intent it) {
        if (it == null) return;
        String id = it.getStringExtra(EXTRA_PLUGIN_ID);
        if (id != null) pluginId = id.trim();
        String t = it.getStringExtra(EXTRA_TITLE);
        if (t != null && !t.trim().isEmpty()) pluginTitle = t.trim();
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
        int h = Math.min(dp(500), (int) (dm.heightPixels * 0.74f));
        SharedPreferences sp = getSharedPreferences(PREF, MODE_PRIVATE);
        int x = sp.getInt(KEY_WIN_X, dp(12));
        int y = sp.getInt(KEY_WIN_Y, dp(96));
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
        header.addView(handle);
        tvTitle = label(pluginTitle + " · 受控 BETA", 13, Color.WHITE, true);
        tvTitle.setSingleLine(true);
        tvTitle.setEllipsize(android.text.TextUtils.TruncateAt.END);
        header.addView(tvTitle, new LinearLayout.LayoutParams(0,
                LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        TextView close = label("×", 20, Color.parseColor("#FFCDD2"), false);
        close.setPadding(dp(12), 0, dp(6), dp(2));
        close.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { finish(); }
        });
        header.addView(close);
        attachDrag(header);
        root.addView(header, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));

        ScrollView sv = new ScrollView(this);
        sv.setFillViewport(false);
        tvStatus = new TextView(this);
        tvStatus.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11);
        tvStatus.setTypeface(android.graphics.Typeface.MONOSPACE);
        tvStatus.setTextColor(Color.parseColor("#E0F2F1"));
        tvStatus.setLineSpacing(dp(1), 1.08f);
        tvStatus.setPadding(dp(10), dp(2), dp(10), dp(8));
        tvStatus.setTextIsSelectable(true);
        sv.addView(tvStatus, new ScrollView.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));
        root.addView(sv, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f));

        // 授权状态 + 授权管理
        LinearLayout authRow = new LinearLayout(this);
        authRow.setOrientation(LinearLayout.HORIZONTAL);
        authRow.setGravity(Gravity.CENTER_VERTICAL);
        authRow.setPadding(dp(10), dp(4), dp(8), dp(2));
        tvAuth = label("授权：—", 11, Color.parseColor("#FFE082"), false);
        authRow.addView(tvAuth, new LinearLayout.LayoutParams(0,
                LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        btnGrant = new Button(this);
        btnGrant.setText("授权管理");
        btnGrant.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11);
        btnGrant.setPadding(dp(10), 0, dp(10), 0);
        btnGrant.setMinHeight(0);
        btnGrant.setMinimumHeight(0);
        btnGrant.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                if (current == null) return;
                JsonGrantDialog.show(ControlPanelActivity.this, current, new JsonGrantDialog.Callback() {
                    @Override public void onGranted() { refreshNow(); }
                });
            }
        });
        authRow.addView(btnGrant);
        root.addView(authRow);

        // 动作按钮行（按插件 actions 动态生成）
        actionRow = new LinearLayout(this);
        actionRow.setOrientation(LinearLayout.HORIZONTAL);
        actionRow.setPadding(dp(8), dp(2), dp(8), dp(8));
        root.addView(actionRow, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));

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

    /** 刷新一次；返回 false 表示窗口已因门禁失效而结束。 */
    private boolean refreshNow() {
        if (isFinishing() || isDestroyed()) return false;
        if (!PluginTrust.isSystemEnabled(this)) {
            Toast.makeText(this, "插件系统已关闭，受控面板停止运行", Toast.LENGTH_SHORT).show();
            finish();
            return false;
        }
        JsonPlugin.Plugin p = JsonPlugin.findInstalled(this, pluginId);
        if (p == null || !p.isControl() || !JsonPlugin.isEnabled(this, pluginId)) {
            Toast.makeText(this, "「" + pluginTitle + "」已停用或已移除，窗口已关闭",
                    Toast.LENGTH_SHORT).show();
            finish();
            return false;
        }
        current = p;
        JsonPlugin.Grant g = JsonPlugin.grantFor(this, pluginId);
        boolean granted = JsonPlugin.grantUsable(g, p);
        int gcaps = granted ? g.caps : 0;

        StringBuilder sb = new StringBuilder();
        sb.append("【插件】").append(p.name).append(" v").append(p.version)
                .append(" · 指纹 ").append(PluginTrust.shortSig(JsonPlugin.fingerprint(p)));
        if ((p.requestCaps & PluginApi.CAP_STATUS) != 0) {
            sb.append("\n\n【状态摘要】\n");
            if ((gcaps & PluginApi.CAP_STATUS) != 0) {
                sb.append(PluginControl.statusSummary());
            } else {
                sb.append("未授予「读取记录状态摘要」能力");
            }
        }
        if (p.fields.length > 0) {
            sb.append("\n\n【字段】\n").append(JsonPlugin.format(p, buildSnapshot()));
        }
        sb.append("\n\n【声明】能力：").append(JsonPlugin.capsSummary(p.requestCaps))
                .append(" · 动作：").append(JsonPlugin.actionsSummary(p.actions));
        tvStatus.setText(sb.toString());

        if (granted) {
            tvAuth.setText("授权：已授权（" + JsonPlugin.capsSummary(gcaps) + "）");
            tvAuth.setTextColor(Color.parseColor("#A5D6A7"));
        } else if (g != null) {
            tvAuth.setText("授权：已失效（插件内容已变化，请重新授权）");
            tvAuth.setTextColor(Color.parseColor("#FFAB91"));
        } else {
            tvAuth.setText("授权：未授权（点击「授权管理」逐项授权）");
            tvAuth.setTextColor(Color.parseColor("#FFE082"));
        }
        btnGrant.setText(granted || g != null ? "授权管理 / 撤销" : "授权…");

        rebuildActionButtons(p, granted && (gcaps & PluginApi.CAP_CONTROL) != 0);
        return true;
    }

    /** 按插件 actions 生成按钮；只有已授予 control 能力且插件声明了该动作时才可点击。 */
    private void rebuildActionButtons(final JsonPlugin.Plugin p, final boolean controlGranted) {
        StringBuilder sig = new StringBuilder();
        for (String a : p.actions) sig.append(a).append(',');
        sig.append(controlGranted ? '1' : '0');
        String s = sig.toString();
        if (s.equals(actionsSignature)) return;
        actionsSignature = s;
        actionRow.removeAllViews();
        if (p.actions.length == 0) {
            TextView none = label("本插件未声明控制动作（只读状态面板）", 11,
                    Color.parseColor("#B0BEC5"), false);
            actionRow.addView(none);
            return;
        }
        for (final String a : p.actions) {
            Button b = new Button(this);
            String lb = JsonPlugin.actionLabel(a);
            b.setText(controlGranted ? (lb.isEmpty() ? a : lb) : (lb.isEmpty() ? a : lb) + "（未授权）");
            b.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
            b.setEnabled(controlGranted);
            b.setMinHeight(0);
            b.setMinimumHeight(0);
            b.setPadding(dp(8), 0, dp(8), 0);
            if (PluginApi.CMD_STOP.equals(a) && controlGranted) {
                b.setTextColor(Color.parseColor("#FFCDD2"));
            }
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0,
                    LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
            lp.setMargins(dp(2), 0, dp(2), 0);
            b.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) { handleAction(a); }
            });
            actionRow.addView(b, lp);
        }
    }

    /** 点击动作按钮：每次都重新做完整门禁校验，再走与网关相同的执行入口。 */
    private void handleAction(String cmd) {
        if (!PluginTrust.isSystemEnabled(this)) {
            Toast.makeText(this, "插件系统已关闭", Toast.LENGTH_SHORT).show();
            finish();
            return;
        }
        JsonPlugin.Plugin p = JsonPlugin.findInstalled(this, pluginId);
        if (p == null || !p.isControl() || !JsonPlugin.isEnabled(this, pluginId)) {
            Toast.makeText(this, "插件已停用或已移除", Toast.LENGTH_SHORT).show();
            finish();
            return;
        }
        if (!PluginControl.actionDeclared(p, cmd)) {
            Toast.makeText(this, "该插件未声明此动作", Toast.LENGTH_SHORT).show();
            refreshNow();
            return;
        }
        JsonPlugin.Grant g = JsonPlugin.grantFor(this, pluginId);
        if (!JsonPlugin.grantCovers(g, p, PluginApi.CAP_CONTROL)) {
            Toast.makeText(this, "未授予「控制已开始的记录」能力", Toast.LENGTH_LONG).show();
            refreshNow();
            return;
        }
        int[] r = PluginControl.exec(this, cmd);
        boolean ok = r[0] == PluginApi.RESULT_OK;
        RawLogger.write(this, "EVENT", "JSON_PLUGIN_CONTROL|id=" + pluginId + "|cmd=" + cmd
                + "|result=" + (ok ? "ok" : ("err=" + r[0] + "/" + r[1])));
        if (ok) {
            String lb = JsonPlugin.actionLabel(cmd);
            Toast.makeText(this, "已执行：" + (lb.isEmpty() ? cmd : lb), Toast.LENGTH_SHORT).show();
        } else {
            Toast.makeText(this, PluginControl.reasonMessage(r[1]), Toast.LENGTH_LONG).show();
        }
        refreshNow();
    }

    private JsonPlugin.Snapshot buildSnapshot() {
        JsonPlugin.Snapshot s = new JsonPlugin.Snapshot();
        s.timeMs = System.currentTimeMillis();
        s.hasFix = TrackService.sHasFix;
        s.lat = TrackService.sLat;
        s.lon = TrackService.sLon;
        if (!s.hasFix) {
            try {
                SharedPreferences sp = getSharedPreferences(PREF, MODE_PRIVATE);
                double lat = parseDouble(sp.getString("last_fix_lat", ""));
                double lon = parseDouble(sp.getString("last_fix_lon", ""));
                if (TileMapView.isValidGeo(lat, lon)) {
                    s.hasFix = true;
                    s.lat = lat;
                    s.lon = lon;
                }
            } catch (Throwable ignored) { }
        }
        s.accuracy = TrackService.sAcc;
        s.speed = TrackService.sSpeed;
        s.bearing = TrackService.sBearing;
        s.gpsSats = TrackService.sGpsSats;
        s.beidouSats = TrackService.sBeidouSats;
        s.hr = TrackService.sHr;
        s.avgHr = TrackService.sAvgHr;
        s.tracking = TrackService.sRunning;
        s.paused = TrackService.sPaused;
        s.points = TrackService.sPoints;
        s.distM = TrackService.sDistM;
        s.pluginSystemOn = PluginTrust.isSystemEnabled(this);
        s.pluginGrants = PluginTrust.count(this);
        s.nearbyBroadcasting = MainActivity.sNearbyBroadcasting;
        s.nearbyPeers = MainActivity.sNearbyPeers;
        try {
            s.nearbyRadiusM = NearbyRadio.nearestRadius(getSharedPreferences(PREF, MODE_PRIVATE)
                    .getInt("nearby_radius_m", NearbyRadio.DEFAULT_RADIUS_M));
        } catch (Throwable ignored) { }
        return s;
    }

    private static double parseDouble(String v) {
        if (v == null) return Double.NaN;
        try {
            return Double.parseDouble(v.trim());
        } catch (Throwable t) {
            return Double.NaN;
        }
    }

    @Override protected void onResume() {
        super.onResume();
        if (!PluginTrust.isSystemEnabled(this)) {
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
        handler.removeCallbacks(tick);
        super.onDestroy();
    }
}
