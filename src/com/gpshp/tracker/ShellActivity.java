package com.gpshp.tracker;

import android.app.Activity;
import android.content.Intent;
import android.graphics.Color;
import android.graphics.Typeface;
import android.os.Bundle;
import android.text.Editable;
import android.text.SpannableStringBuilder;
import android.text.Spannable;
import android.text.TextWatcher;
import android.text.style.ForegroundColorSpan;
import android.text.style.StyleSpan;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.inputmethod.EditorInfo;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.io.File;
import java.util.ArrayList;
import java.util.List;

/**
 * v1.9.14 扩展插件终端窗口。
 *
 * 设计：
 *  · 由扩展插件详情「打开终端」启动，传入 .dex 路径与插件 id；
 *  · onCreate 时 ExtLoader.load 加载 DEX，拿 IGpshpExtension 实例 + GpshpHostImpl 门面；
 *  · 终端式 UI：顶部标题栏 + 中间滚动输出（MONOSPACE 黑底绿字）+ 底部输入框 + 提示符；
 *  · 用户输入命令 → 拆 cmd + args → ext.onCommand(cmd, args) → 追加输出；
 *  · 特殊命令：clear 清屏、exit 关闭、history 显示历史；
 *  · 上下键浏览历史命令；
 *  · onDestroy 调 ExtLoader.unload 释放插件。
 *
 * 门禁：打开前必须 5 层开关全开 + 逐插件授权 + 指纹一致（由 ExtLoader.load 校验）。
 */
public class ShellActivity extends Activity {
    public static final String EXTRA_DEX_PATH = "shell_dex_path";
    public static final String EXTRA_PLUGIN_ID = "shell_plugin_id";
    public static final String EXTRA_PLUGIN_NAME = "shell_plugin_name";

    private static final int MAX_OUTPUT_CHARS = 64 * 1024;

    private TextView tvOutput;
    private ScrollView svOutput;
    private EditText etInput;
    private TextView tvTitle;

    private GpshpHostImpl host;
    private IGpshpExtension ext;
    private String pluginId = "";
    private String pluginName = "终端";
    private String dexPath = "";

    private final List<String> history = new ArrayList<>();
    private int historyIdx = 0;
    private final SpannableStringBuilder output = new SpannableStringBuilder();

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        if (!ExtApproval.isSystemReady(this)) {
            Toast.makeText(this, "扩展功能未启用（需 5 层开关全开）", Toast.LENGTH_LONG).show();
            finish();
            return;
        }
        readExtras();
        if (!loadExtension()) {
            finish();
            return;
        }
        buildUi();
        printBanner();
    }

    private void readExtras() {
        Intent it = getIntent();
        if (it == null) return;
        dexPath = it.getStringExtra(EXTRA_DEX_PATH);
        if (dexPath == null) dexPath = "";
        String id = it.getStringExtra(EXTRA_PLUGIN_ID);
        if (id != null) pluginId = id.trim();
        String n = it.getStringExtra(EXTRA_PLUGIN_NAME);
        if (n != null && !n.trim().isEmpty()) pluginName = n.trim();
    }

    private boolean loadExtension() {
        if (dexPath.isEmpty()) {
            toast("未指定 .dex 路径");
            return false;
        }
        File f = new File(dexPath);
        if (!f.isFile()) {
            toast(".dex 文件不存在：" + dexPath);
            return false;
        }
        host = new GpshpHostImpl(this);
        ExtLoader.Result r = ExtLoader.load(this, f, host);
        if (!r.ok()) {
            toast(r.error != null ? r.error : "加载失败");
            return false;
        }
        ext = r.extension;
        return true;
    }

    private int dp(float v) {
        return Math.round(TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v,
                getResources().getDisplayMetrics()));
    }

    private void buildUi() {
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(Color.parseColor("#0D0D0D"));

        // 标题栏
        LinearLayout header = new LinearLayout(this);
        header.setOrientation(LinearLayout.HORIZONTAL);
        header.setGravity(Gravity.CENTER_VERTICAL);
        header.setBackgroundColor(Color.parseColor("#1A1A1A"));
        header.setPadding(dp(12), dp(8), dp(8), dp(8));
        TextView dot = makeText("●", 11, Color.parseColor("#4CAF50"), false);
        dot.setPadding(0, 0, dp(8), 0);
        header.addView(dot);
        tvTitle = makeText(pluginName + " · BETA 终端", 13, Color.parseColor("#E0E0E0"), true);
        tvTitle.setSingleLine(true);
        header.addView(tvTitle, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        TextView close = makeText("×", 20, Color.parseColor("#FFCDD2"), false);
        close.setPadding(dp(12), 0, dp(4), dp(2));
        close.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { finish(); }
        });
        header.addView(close);
        root.addView(header, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));

        // 输出区
        svOutput = new ScrollView(this);
        svOutput.setFillViewport(true);
        svOutput.setBackgroundColor(Color.parseColor("#0D0D0D"));
        tvOutput = new TextView(this);
        tvOutput.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        tvOutput.setTypeface(Typeface.MONOSPACE);
        tvOutput.setTextColor(Color.parseColor("#4CAF50"));
        tvOutput.setLineSpacing(dp(1), 1.05f);
        tvOutput.setPadding(dp(10), dp(6), dp(10), dp(6));
        tvOutput.setTextIsSelectable(true);
        svOutput.addView(tvOutput, new ScrollView.LayoutParams(
                ScrollView.LayoutParams.MATCH_PARENT, ScrollView.LayoutParams.WRAP_CONTENT));
        root.addView(svOutput, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f));

        // 输入行
        LinearLayout inputRow = new LinearLayout(this);
        inputRow.setOrientation(LinearLayout.HORIZONTAL);
        inputRow.setGravity(Gravity.CENTER_VERTICAL);
        inputRow.setBackgroundColor(Color.parseColor("#1A1A1A"));
        inputRow.setPadding(dp(10), dp(6), dp(10), dp(6));
        final TextView tvPrompt = makeText(promptText(), 12, Color.parseColor("#8BC34A"), true);
        tvPrompt.setTypeface(Typeface.MONOSPACE);
        inputRow.addView(tvPrompt);
        etInput = new EditText(this);
        etInput.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        etInput.setTypeface(Typeface.MONOSPACE);
        etInput.setTextColor(Color.parseColor("#E0E0E0"));
        etInput.setHintTextColor(Color.parseColor("#555555"));
        etInput.setHint("输入命令，回车执行");
        etInput.setBackgroundColor(Color.TRANSPARENT);
        etInput.setImeOptions(EditorInfo.IME_ACTION_SEND);
        etInput.setSingleLine(true);
        etInput.setOnEditorActionListener(new TextView.OnEditorActionListener() {
            @Override public boolean onEditorAction(TextView v, int actionId, KeyEvent event) {
                if (actionId == EditorInfo.IME_ACTION_SEND
                        || (event != null && event.getKeyCode() == KeyEvent.KEYCODE_ENTER
                        && event.getAction() == KeyEvent.ACTION_DOWN)) {
                    String cmd = etInput.getText().toString();
                    etInput.setText("");
                    runCommand(cmd);
                    tvPrompt.setText(promptText());
                    return true;
                }
                return false;
            }
        });
        etInput.setOnKeyListener(new View.OnKeyListener() {
            @Override public boolean onKey(View v, int keyCode, KeyEvent event) {
                if (event.getAction() == KeyEvent.ACTION_DOWN) {
                    if (keyCode == KeyEvent.KEYCODE_DPAD_UP) {
                        navigateHistory(-1);
                        return true;
                    } else if (keyCode == KeyEvent.KEYCODE_DPAD_DOWN) {
                        navigateHistory(1);
                        return true;
                    }
                }
                return false;
            }
        });
        inputRow.addView(etInput, new LinearLayout.LayoutParams(0,
                LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        root.addView(inputRow, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));

        setContentView(root);
    }

    private TextView makeText(String text, float sp, int color, boolean bold) {
        TextView v = new TextView(this);
        v.setText(text);
        v.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp);
        v.setTextColor(color);
        if (bold) v.setTypeface(null, Typeface.BOLD);
        return v;
    }

    private String promptText() {
        String cwd = host != null ? host.betaCwd() : "";
        return "gpshp:" + (cwd.isEmpty() ? "~" : cwd) + "$ ";
    }

    private void printBanner() {
        appendOutput("GPSHP BETA 终端 v1.9.14\n", Color.parseColor("#8BC34A"), true);
        appendOutput("插件：" + pluginName + "（" + pluginId + "）\n", Color.parseColor("#B0BEC5"), false);
        appendOutput("输入 help 查看可用命令；exit 退出；clear 清屏。\n\n", Color.parseColor("#B0BEC5"), false);
    }

    /** 执行一条用户输入的命令。 */
    private void runCommand(String raw) {
        if (raw == null) return;
        String line = raw.trim();
        // 回显命令
        appendOutput(promptText() + line + "\n", Color.parseColor("#8BC34A"), false);
        if (line.isEmpty()) return;
        history.add(line);
        historyIdx = history.size();

        // 拆 cmd + args（简单空格分割，不处理引号）
        String[] parts = line.split("\\s+");
        String cmd = parts[0];
        String[] args = new String[parts.length - 1];
        System.arraycopy(parts, 1, args, 0, args.length);

        // 宿主侧特殊命令
        if ("exit".equals(cmd) || "quit".equals(cmd)) {
            finish();
            return;
        }
        if ("clear".equals(cmd)) {
            output.clear();
            tvOutput.setText("");
            return;
        }
        if ("history".equals(cmd)) {
            StringBuilder sb = new StringBuilder();
            for (int i = 0; i < history.size(); i++) {
                sb.append("  ").append(i + 1).append("  ").append(history.get(i)).append('\n');
            }
            appendOutput(sb.toString(), Color.parseColor("#90CAF9"), false);
            return;
        }

        // 转发给插件
        String result = null;
        try {
            result = ext.onCommand(cmd, args);
        } catch (Throwable t) {
            appendOutput("异常：" + t.getClass().getSimpleName() + ": " + t.getMessage() + "\n",
                    Color.parseColor("#FF5252"), false);
            return;
        }
        if (result == null) {
            appendOutput(cmd + ": command not found\n", Color.parseColor("#FF5252"), false);
        } else if (!result.isEmpty()) {
            // 确保以换行结尾
            String out = result.endsWith("\n") ? result : result + "\n";
            appendOutput(out, Color.parseColor("#4CAF50"), false);
        }
    }

    /** 追加输出，自动滚动到底部，超长截断。 */
    private void appendOutput(String text, int color, boolean bold) {
        int start = output.length();
        output.append(text);
        int end = output.length();
        output.setSpan(new ForegroundColorSpan(color), start, end, Spannable.SPAN_EXCLUSIVE_EXCLUSIVE);
        if (bold) {
            output.setSpan(new StyleSpan(Typeface.BOLD), start, end, Spannable.SPAN_EXCLUSIVE_EXCLUSIVE);
        }
        // 超长截断（保留尾部）
        if (output.length() > MAX_OUTPUT_CHARS) {
            int drop = output.length() - MAX_OUTPUT_CHARS;
            output.delete(0, drop);
        }
        tvOutput.setText(output);
        svOutput.post(new Runnable() {
            @Override public void run() {
                svOutput.fullScroll(View.FOCUS_DOWN);
            }
        });
    }

    private void navigateHistory(int delta) {
        if (history.isEmpty()) return;
        historyIdx = Math.max(0, Math.min(history.size(), historyIdx + delta));
        if (historyIdx < history.size()) {
            etInput.setText(history.get(historyIdx));
            etInput.setSelection(etInput.getText().length());
        } else {
            etInput.setText("");
        }
    }

    private void toast(String msg) {
        Toast.makeText(this, msg, Toast.LENGTH_LONG).show();
    }

    @Override
    protected void onDestroy() {
        if (host != null) host.invalidate();
        if (ext != null && pluginId != null) {
            ExtLoader.unload(this, pluginId, ext);
        }
        ext = null;
        host = null;
        super.onDestroy();
    }
}
