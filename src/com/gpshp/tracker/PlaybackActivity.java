package com.gpshp.tracker;

import android.app.Activity;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.os.Bundle;
import android.os.Handler;
import android.view.Gravity;
import android.view.View;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

/**
 * v1.9.13 轨迹回放：读取 .data 文件，用 Canvas 画轨迹动画逐点回放。
 *
 * 设计：
 *  · 自定义 View 画经纬度投影轨迹（不依赖 TileMapView，保持独立轻量）；
 *  · Handler postDelayed 推进当前点索引，速度可选 1x/2x/4x/8x；
 *  · 已走过的轨迹用蓝色线，当前点用红色圆高亮，未走过的用灰色虚线；
 *  · 无轨迹点（室内跳绳）时显示提示，不画。
 */
public class PlaybackActivity extends Activity {
    public static final String EXTRA_FILE = "pb_file";

    private GpshpData data;
    private TrackCanvasView canvasView;
    private TextView tvInfo;
    private int currentIdx = 0;
    private boolean playing = false;
    private int speed = 1;
    private final Handler handler = new Handler();

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        String file = getIntent().getStringExtra(EXTRA_FILE);
        if (file == null || file.isEmpty()) {
            Toast.makeText(this, "未指定轨迹文件", Toast.LENGTH_SHORT).show();
            finish();
            return;
        }
        String content = TrackStore.read(this, file);
        if (content == null) {
            Toast.makeText(this, "无法读取：" + file, Toast.LENGTH_SHORT).show();
            finish();
            return;
        }
        if (TrackCipher.isEncrypted(content)) {
            askPassword(file, content);
            return;
        }
        buildFromPlain(file, content);
    }

    /** v1.9.15 加密存档回放：输密码解密后走正常回放流程。 */
    private void askPassword(final String file, final String encrypted) {
        final android.widget.EditText et = new android.widget.EditText(this);
        et.setInputType(android.text.InputType.TYPE_CLASS_TEXT
                | android.text.InputType.TYPE_TEXT_VARIATION_PASSWORD);
        et.setHint("存档密码");
        new android.app.AlertDialog.Builder(this)
                .setTitle("加密存档 · " + file)
                .setMessage("请输入密码解密后回放")
                .setView(et)
                .setPositiveButton("解密", new android.content.DialogInterface.OnClickListener() {
                    @Override public void onClick(android.content.DialogInterface d, int w) {
                        String plain = TrackCipher.decrypt(encrypted, et.getText().toString());
                        if (plain == null) {
                            Toast.makeText(PlaybackActivity.this, "密码错误或文件损坏", Toast.LENGTH_LONG).show();
                            finish();
                        } else {
                            buildFromPlain(file, plain);
                        }
                    }
                })
                .setNegativeButton("取消", new android.content.DialogInterface.OnClickListener() {
                    @Override public void onClick(android.content.DialogInterface d, int w) { finish(); }
                })
                .setCancelable(false)
                .show();
    }

    private void buildFromPlain(String file, String plain) {
        data = GpshpData.parse(plain);
        if (data.points.isEmpty()) {
            Toast.makeText(this, "该记录无轨迹点（可能为室内跳绳）", Toast.LENGTH_LONG).show();
            finish();
            return;
        }

        boolean night = TrackEditorActivity.isNight(this);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(Color.parseColor(night ? "#1E1E1E" : "#FFFFFF"));
        root.setPadding(24, 24, 24, 24);

        TextView title = new TextView(this);
        title.setText("轨迹回放 · " + file);
        title.setTextSize(14);
        title.setTypeface(null, android.graphics.Typeface.BOLD);
        title.setTextColor(Color.parseColor(night ? "#FFFFFF" : "#212121"));
        root.addView(title);

        canvasView = new TrackCanvasView(this, data, night);
        LinearLayout.LayoutParams cvLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f);
        root.addView(canvasView, cvLp);

        tvInfo = new TextView(this);
        tvInfo.setTextSize(12);
        tvInfo.setTextColor(Color.parseColor(night ? "#BDBDBD" : "#616161"));
        tvInfo.setGravity(Gravity.CENTER);
        root.addView(tvInfo);

        LinearLayout btnRow = new LinearLayout(this);
        btnRow.setOrientation(LinearLayout.HORIZONTAL);
        btnRow.setGravity(Gravity.CENTER);
        Button btnPlay = mkBtn("播放", night);
        btnPlay.setOnClickListener(v -> togglePlay());
        Button btnSpeed = mkBtn("速度 1x", night);
        btnSpeed.setOnClickListener(v -> {
            speed = speed >= 8 ? 1 : speed * 2;
            btnSpeed.setText("速度 " + speed + "x");
        });
        Button btnReset = mkBtn("重置", night);
        btnReset.setOnClickListener(v -> {
            playing = false;
            handler.removeCallbacks(tick);
            currentIdx = 0;
            canvasView.setCurrent(0);
            updateInfo();
            btnPlay.setText("播放");
        });
        btnRow.addView(btnPlay);
        btnRow.addView(btnSpeed);
        btnRow.addView(btnReset);
        root.addView(btnRow);

        setContentView(root);
        updateInfo();
    }

    private Button mkBtn(String text, boolean night) {
        Button b = new Button(this);
        b.setText(text);
        b.setTextSize(12);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0,
                LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
        lp.setMargins(8, 8, 8, 8);
        b.setLayoutParams(lp);
        return b;
    }

    private void togglePlay() {
        if (currentIdx >= data.points.size() - 1) currentIdx = 0;
        playing = !playing;
        if (playing) handler.post(tick);
        else handler.removeCallbacks(tick);
        updateInfo();
    }

    private final Runnable tick = new Runnable() {
        @Override public void run() {
            if (!playing) return;
            currentIdx += speed;
            if (currentIdx >= data.points.size()) {
                currentIdx = data.points.size() - 1;
                playing = false;
            }
            canvasView.setCurrent(currentIdx);
            updateInfo();
            if (playing) handler.postDelayed(this, 80);
        }
    };

    private void updateInfo() {
        if (data.points.isEmpty()) return;
        TrackPoint p = data.points.get(currentIdx);
        long total = data.points.size();
        String pct = total > 0 ? (int) (currentIdx * 100.0 / total) + "%" : "0%";
        String speed = p.speed > 0 ? String.format(java.util.Locale.US, "%.1f m/s", p.speed) : "—";
        String hr = p.hr > 0 ? p.hr + " bpm" : "—";
        tvInfo.setText(String.format(java.util.Locale.US,
                "点 %d / %d（%s）· 海拔 %.0f m · 速度 %s · 心率 %s",
                currentIdx + 1, total, pct, p.alt, speed, hr));
    }

    @Override
    protected void onStop() {
        super.onStop();
        playing = false;
        handler.removeCallbacks(tick);
    }

    /** 画轨迹的自定义 View。 */
    private static class TrackCanvasView extends View {
        private final GpshpData data;
        private final Paint paintLine = new Paint();
        private final Paint paintPlayed = new Paint();
        private final Paint paintCurrent = new Paint();
        private final Paint paintGray = new Paint();
        private int current = 0;
        private double minLat, maxLat, minLon, maxLon;
        private boolean night;

        TrackCanvasView(Context c, GpshpData d, boolean night) {
            super(c);
            this.data = d;
            this.night = night;
            paintPlayed.setColor(Color.parseColor("#1976D2"));
            paintPlayed.setStyle(Paint.Style.STROKE);
            paintPlayed.setStrokeWidth(4f);
            paintPlayed.setAntiAlias(true);
            paintGray.setColor(Color.parseColor(night ? "#424242" : "#BDBDBD"));
            paintGray.setStyle(Paint.Style.STROKE);
            paintGray.setStrokeWidth(2f);
            paintCurrent.setColor(Color.parseColor("#D32F2F"));
            paintCurrent.setStyle(Paint.Style.FILL);
            paintCurrent.setAntiAlias(true);
            computeBounds();
        }

        private void computeBounds() {
            if (data.points.isEmpty()) return;
            minLat = maxLat = data.points.get(0).lat;
            minLon = maxLon = data.points.get(0).lon;
            for (TrackPoint p : data.points) {
                if (p.lat < minLat) minLat = p.lat;
                if (p.lat > maxLat) maxLat = p.lat;
                if (p.lon < minLon) minLon = p.lon;
                if (p.lon > maxLon) maxLon = p.lon;
            }
            double pad = 0.0001;
            minLat -= pad; maxLat += pad; minLon -= pad; maxLon += pad;
        }

        void setCurrent(int idx) {
            current = idx;
            invalidate();
        }

        @Override
        protected void onDraw(Canvas canvas) {
            int w = getWidth(), h = getHeight();
            if (w <= 0 || h <= 0 || data.points.isEmpty()) return;
            canvas.drawColor(Color.parseColor(night ? "#1E1E1E" : "#FAFAFA"));
            float sx = (float) (w / (maxLon - minLon));
            float sy = (float) (h / (maxLat - minLat));
            float s = Math.min(sx, sy);
            float ox = (w - (float) ((maxLon - minLon) * s)) / 2f;
            float oy = (h - (float) ((maxLat - minLat) * s)) / 2f;

            // 未走过的灰色线
            if (current + 1 < data.points.size()) {
                paintGray.setPathEffect(new android.graphics.DashPathEffect(new float[]{8, 6}, 0));
                for (int i = current; i < data.points.size() - 1; i++) {
                    TrackPoint a = data.points.get(i), b2 = data.points.get(i + 1);
                    canvas.drawLine(
                            (float) ((a.lon - minLon) * s) + ox,
                            h - ((float) ((a.lat - minLat) * s) + oy),
                            (float) ((b2.lon - minLon) * s) + ox,
                            h - ((float) ((b2.lat - minLat) * s) + oy),
                            paintGray);
                }
            }
            // 已走过的蓝色线
            for (int i = 0; i < current && i < data.points.size() - 1; i++) {
                TrackPoint a = data.points.get(i), b2 = data.points.get(i + 1);
                canvas.drawLine(
                        (float) ((a.lon - minLon) * s) + ox,
                        h - ((float) ((a.lat - minLat) * s) + oy),
                        (float) ((b2.lon - minLon) * s) + ox,
                        h - ((float) ((b2.lat - minLat) * s) + oy),
                        paintPlayed);
            }
            // 当前点红色圆
            if (current < data.points.size()) {
                TrackPoint p = data.points.get(current);
                float cx = (float) ((p.lon - minLon) * s) + ox;
                float cy = h - ((float) ((p.lat - minLat) * s) + oy);
                canvas.drawCircle(cx, cy, 8f, paintCurrent);
            }
        }
    }
}
