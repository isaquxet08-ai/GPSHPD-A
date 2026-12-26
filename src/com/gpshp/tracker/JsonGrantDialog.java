package com.gpshp.tracker;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.DialogInterface;
import android.widget.Toast;

import java.util.ArrayList;
import java.util.List;

/**
 * v1.9.8 JSON 受控插件（type = control）的授权弹窗。
 *
 * 与第三方插件 App 的授权同样的信用规则：
 *  · 只能授予插件在 JSON 里申请的能力（status / control），不能超范围；
 *  · 默认只勾选只读的 status，control（暂停 / 继续 / 计圈 / 停止）必须用户手动勾选；
 *  · 授权记录绑定插件 JSON 内容指纹：内容被修改 / 重新加载后自动失效，需要重新确认；
 *  · 插件系统或实验性功能总开关关闭时，授权保留但完全不可用。
 */
public final class JsonGrantDialog {
    private JsonGrantDialog() {}

    public interface Callback {
        void onGranted();
    }

    public static void show(final Activity act, final JsonPlugin.Plugin p, final Callback after) {
        if (act == null || act.isFinishing() || p == null) return;
        final List<String> keys = new ArrayList<>();
        final List<Integer> bits = new ArrayList<>();
        for (String k : JsonPlugin.CAP_KEYS) {
            int b = JsonPlugin.capBit(k);
            if ((p.requestCaps & b) != 0) {
                keys.add(k);
                bits.add(b);
            }
        }
        if (keys.isEmpty()) {
            Toast.makeText(act, "「" + p.name + "」没有申请任何受控能力", Toast.LENGTH_SHORT).show();
            return;
        }
        JsonPlugin.Grant old = JsonPlugin.grantFor(act, p.id);
        final boolean usable = PluginTrust.isSystemEnabled(act) && JsonPlugin.grantUsable(old, p);
        final boolean[] checked = new boolean[keys.size()];
        for (int i = 0; i < keys.size(); i++) {
            if (usable) checked[i] = (old.caps & bits.get(i)) != 0;
            else checked[i] = bits.get(i) == PluginApi.CAP_STATUS;   // 最小化：默认只勾只读状态
        }
        String[] labels = new String[keys.size()];
        for (int i = 0; i < keys.size(); i++) {
            labels[i] = JsonPlugin.capLabel(keys.get(i)) + "（" + keys.get(i) + "）";
        }
        String fp = JsonPlugin.fingerprint(p);
        StringBuilder msg = new StringBuilder();
        msg.append("插件：").append(p.name).append("（id：").append(p.id).append("）\n")
                .append("类型：control 受控面板（声明式 JSON，不加载代码）\n")
                .append("内容指纹（SHA-256 前 16 位）：").append(PluginTrust.shortSig(fp)).append('\n')
                .append("申请能力：").append(JsonPlugin.capsSummary(p.requestCaps)).append('\n')
                .append("可执行动作：").append(JsonPlugin.actionsSummary(p.actions)).append("\n\n")
                .append("· 只读状态摘要不含坐标与轨迹文件；控制只能作用于已开始的记录（不能启动新记录）；\n")
                .append("· 授权绑定此插件 JSON 内容指纹，内容被修改或重新加载后自动失效；\n")
                .append("· 插件系统 / 实验性功能关闭时，授权全部不可用；可随时在受控面板里撤销。");
        if (!usable && old != null) {
            msg.append("\n\n原授权已失效（插件内容已变化），请重新确认。");
        }
        AlertDialog.Builder b = new AlertDialog.Builder(act)
                .setTitle("受控插件授权")
                .setMessage(msg.toString())
                .setMultiChoiceItems(labels, checked, new DialogInterface.OnMultiChoiceClickListener() {
                    @Override public void onClick(DialogInterface d, int which, boolean isChecked) {
                        checked[which] = isChecked;
                    }
                })
                .setPositiveButton("保存授权", new DialogInterface.OnClickListener() {
                    @Override public void onClick(DialogInterface d, int which) {
                        int mask = 0;
                        for (int i = 0; i < bits.size(); i++) {
                            if (checked[i]) mask |= bits.get(i);
                        }
                        if (mask == 0) {
                            JsonPlugin.revokeControl(act, p.id);
                            Toast.makeText(act, "未勾选任何能力：不授权", Toast.LENGTH_SHORT).show();
                            return;
                        }
                        if (JsonPlugin.authorizeControl(act, p, mask)) {
                            RawLogger.write(act, "EVENT", "JSON_PLUGIN_GRANT_UI|id=" + p.id + "|caps=" + mask);
                            Toast.makeText(act, "已授权「" + p.name + "」：" + JsonPlugin.capsSummary(mask),
                                    Toast.LENGTH_LONG).show();
                            if (after != null) after.onGranted();
                        } else {
                            Toast.makeText(act, "授权失败：插件系统未开启或插件未加载",
                                    Toast.LENGTH_LONG).show();
                        }
                    }
                })
                .setNegativeButton("取消", null);
        if (old != null) {
            b.setNeutralButton("撤销授权", new DialogInterface.OnClickListener() {
                @Override public void onClick(DialogInterface d, int which) {
                    JsonPlugin.revokeControl(act, p.id);
                    Toast.makeText(act, "已撤销「" + p.name + "」的授权", Toast.LENGTH_SHORT).show();
                    if (after != null) after.onGranted();
                }
            });
        }
        b.show();
    }
}
