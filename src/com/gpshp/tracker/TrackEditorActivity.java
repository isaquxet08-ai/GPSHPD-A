package com.gpshp.tracker;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
import android.content.DialogInterface;
import android.content.SharedPreferences;
import android.graphics.Color;
import android.graphics.Typeface;
import android.os.Bundle;
import android.text.InputType;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import java.util.Locale;

/**
 * v1.9.13 轨迹编辑与加密：
 *  · 修剪起点 / 终点（删前 N 点 / 后 N 点）；
 *  · 加密保存为 .edata（AES-128-CBC，用户密码）；
 *  · 打开加密文件时弹窗输入密码解密；
 *  · 保存修改覆盖原 .data。
 *
 * 不做合并 / 分割（第一版优先级低，后续再加）。
 */
public class TrackEditorActivity extends Activity {
    public static final String EXTRA_FILE = "te_file";

    private String fileName;
    private GpshpData data;
    private TextView tvSummary;

    /** 判定夜间模式（供 PlaybackActivity 复用）。 */
    static boolean isNight(Context ctx) {
        SharedPreferences sp = ctx.getSharedPreferences("gpshp_state", MODE_PRIVATE);
        return sp.getBoolean("night_mode", false);
    }

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        fileName = getIntent().getStringExtra(EXTRA_FILE);
        if (fileName == null || fileName.isEmpty()) {
            Toast.makeText(this, "未指定轨迹文件", Toast.LENGTH_SHORT).show();
            finish();
            return;
        }
        String content = TrackStore.read(this, fileName);
        if (content == null) {
            Toast.makeText(this, "无法读取：" + fileName, Toast.LENGTH_SHORT).show();
            finish();
            return;
        }
        if (TrackCipher.isEncrypted(content)) {
            askPassword(content);
            return;
        }
        data = GpshpData.parse(content);
        buildUi();
    }

    private void askPassword(String encrypted) {
        final EditText et = new EditText(this);
        et.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        new AlertDialog.Builder(this)
                .setTitle("该文件已加密")
                .setMessage("请输入密码解密后编辑")
                .setView(et)
                .setPositiveButton("解密", new DialogInterface.OnClickListener() {
                    @Override public void onClick(DialogInterface d, int w) {
                        String pwd = et.getText().toString();
                        String plain = TrackCipher.decrypt(encrypted, pwd);
                        if (plain == null) {
                            Toast.makeText(TrackEditorActivity.this, "密码错误或文件损坏",
                                    Toast.LENGTH_SHORT).show();
                            finish();
                        } else {
                            data = GpshpData.parse(plain);
                            buildUi();
                        }
                    }
                })
                .setNegativeButton("取消", new DialogInterface.OnClickListener() {
                    @Override public void onClick(DialogInterface d, int w) { finish(); }
                })
                .setCancelable(false)
                .show();
    }

    private void buildUi() {
        boolean night = isNight(this);
        int bg = Color.parseColor(night ? "#1E1E1E" : "#FFFFFF");
        int fg = Color.parseColor(night ? "#FFFFFF" : "#212121");
        int sub = Color.parseColor(night ? "#BDBDBD" : "#616161");

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(bg);
        root.setPadding(24, 24, 24, 24);

        TextView title = new TextView(this);
        title.setText("轨迹编辑 · " + fileName);
        title.setTextSize(14);
        title.setTypeface(null, Typeface.BOLD);
        title.setTextColor(fg);
        root.addView(title);

        tvSummary = new TextView(this);
        tvSummary.setTextSize(12);
        tvSummary.setTextColor(sub);
        tvSummary.setLineSpacing(0, 1.3f);
        root.addView(tvSummary);
        updateSummary();

        root.addView(mkBtn("修剪起点（删前 N 点）", night, new Runnable() {
            @Override public void run() { trimDialog(true); }
        }));
        root.addView(mkBtn("修剪终点（删后 N 点）", night, new Runnable() {
            @Override public void run() { trimDialog(false); }
        }));
        root.addView(mkBtn("加密保存为 .edata", night, new Runnable() {
            @Override public void run() { encryptDialog(); }
        }));
        root.addView(mkBtn("保存修改（覆盖原文件）", night, new Runnable() {
            @Override public void run() { save(); }
        }));

        setContentView(root);
    }

    private Button mkBtn(String text, boolean night, final Runnable onClick) {
        Button b = new Button(this);
        b.setText(text);
        b.setTextSize(12);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT);
        lp.setMargins(0, 8, 0, 8);
        b.setLayoutParams(lp);
        b.setOnClickListener(new android.view.View.OnClickListener() {
            @Override public void onClick(android.view.View v) { onClick.run(); }
        });
        return b;
    }

    private void updateSummary() {
        if (data == null) return;
        StringBuilder sb = new StringBuilder();
        sb.append("点数：").append(data.points.size()).append('\n');
        sb.append("距离：").append(String.format(Locale.US, "%.2f km",
                data.totalDistanceMeters() / 1000.0)).append('\n');
        sb.append("用时：").append(data.movingSeconds()).append(" 秒\n");
        sb.append("运动类型：").append(data.workoutType).append('\n');
        if (data.avgHr() > 0) sb.append("平均心率：").append(data.avgHr()).append(" bpm\n");
        if (!data.waypoints.isEmpty()) sb.append("标记点：").append(data.waypoints.size()).append(" 个\n");
        if (!data.fields.isEmpty()) sb.append("自定义字段：").append(data.fields.size()).append(" 个\n");
        sb.append("\n标记点与自定义字段会随 .data 一起保存。");
        tvSummary.setText(sb.toString());
    }

    private void trimDialog(final boolean head) {
        final EditText et = new EditText(this);
        et.setInputType(InputType.TYPE_CLASS_NUMBER);
        new AlertDialog.Builder(this)
                .setTitle(head ? "修剪起点" : "修剪终点")
                .setMessage((head ? "删除前 N 个轨迹点" : "删除后 N 个轨迹点")
                        + "（当前 " + data.points.size() + " 点）")
                .setView(et)
                .setPositiveButton("删除", new DialogInterface.OnClickListener() {
                    @Override public void onClick(DialogInterface d, int w) {
                        try {
                            int n = Integer.parseInt(et.getText().toString().trim());
                            if (n <= 0 || n >= data.points.size()) {
                                Toast.makeText(TrackEditorActivity.this, "数量无效",
                                        Toast.LENGTH_SHORT).show();
                                return;
                            }
                            if (head) {
                                for (int i = 0; i < n; i++) data.points.remove(0);
                            } else {
                                for (int i = 0; i < n; i++)
                                    data.points.remove(data.points.size() - 1);
                            }
                            updateSummary();
                            Toast.makeText(TrackEditorActivity.this, "已删除 " + n + " 点",
                                    Toast.LENGTH_SHORT).show();
                        } catch (Exception e) {
                            Toast.makeText(TrackEditorActivity.this, "请输入数字",
                                    Toast.LENGTH_SHORT).show();
                        }
                    }
                })
                .setNegativeButton("取消", null)
                .show();
    }

    private void encryptDialog() {
        final EditText et = new EditText(this);
        et.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        new AlertDialog.Builder(this)
                .setTitle("加密保存")
                .setMessage("输入密码（≥6 位，含字母+数字）\n加密后保存为 .edata 文件")
                .setView(et)
                .setPositiveButton("加密保存", new DialogInterface.OnClickListener() {
                    @Override public void onClick(DialogInterface d, int w) {
                        String pwd = et.getText().toString();
                        if (!TrackCipher.isPasswordAcceptable(pwd)) {
                            Toast.makeText(TrackEditorActivity.this,
                                    "密码太弱（≥6 位，含字母+数字）", Toast.LENGTH_SHORT).show();
                            return;
                        }
                        String plain = data.serialize();
                        String enc = TrackCipher.encrypt(plain, pwd);
                        if (enc == null) {
                            Toast.makeText(TrackEditorActivity.this, "加密失败",
                                    Toast.LENGTH_SHORT).show();
                            return;
                        }
                        String newName;
                        if (fileName.endsWith(".data")) {
                            newName = fileName.substring(0, fileName.length() - 5) + ".edata";
                        } else {
                            newName = fileName + ".edata";
                        }
                        try {
                            TrackStore.save(TrackEditorActivity.this, newName, enc, null);
                            Toast.makeText(TrackEditorActivity.this, "已加密保存：" + newName,
                                    Toast.LENGTH_LONG).show();
                        } catch (Exception e) {
                            Toast.makeText(TrackEditorActivity.this, "保存失败：" + e.getMessage(),
                                    Toast.LENGTH_LONG).show();
                        }
                    }
                })
                .setNegativeButton("取消", null)
                .show();
    }

    private void save() {
        try {
            String content = data.serialize();
            TrackStore.save(this, fileName, content, null);
            Toast.makeText(this, "已保存：" + fileName, Toast.LENGTH_SHORT).show();
            updateSummary();
        } catch (Exception e) {
            Toast.makeText(this, "保存失败：" + e.getMessage(), Toast.LENGTH_LONG).show();
        }
    }
}
