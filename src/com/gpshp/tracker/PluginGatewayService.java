package com.gpshp.tracker;

import android.app.Service;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.os.Binder;
import android.os.IBinder;
import android.os.Parcel;
import android.os.RemoteException;

/**
 * v1.9.3 实验性功能「插件系统（BETA）」网关服务。
 *
 * 双层门禁：
 *  1) 组件层：Manifest 声明 android:enabled="false"；只有插件系统开启时才 setComponentEnabledSetting(ENABLED)，
 *     关闭即 DISABLED，其他应用无法解析 / 绑定本服务；
 *  2) 调用层：onBind 与每次 onTransact 都重新检查「实验性功能总开关 + 插件系统开关 + 调用方包名 / 签名 / 能力位」，
 *     关闭瞬间即让已持有 Binder 的插件后续调用全部被拒。
 *
 * 能力（v1）：状态摘要（无坐标、无轨迹文件、无历史记录读取）+ 控制已开始的记录（暂停 / 继续 / 计圈 / 停止并保存）。
 * 插件不能启动新记录，不能读取坐标或轨迹文件；不动态加载任何外部代码。
 */
public class PluginGatewayService extends Service {

    /** 按当前开关同步网关组件启用状态（禁用后其他应用无法绑定）。 */
    public static void setComponentEnabled(Context ctx, boolean enabled) {
        if (ctx == null) return;
        try {
            PackageManager pm = ctx.getPackageManager();
            pm.setComponentEnabledSetting(
                    new ComponentName(ctx, PluginGatewayService.class),
                    enabled ? PackageManager.COMPONENT_ENABLED_STATE_ENABLED
                            : PackageManager.COMPONENT_ENABLED_STATE_DISABLED,
                    PackageManager.DONT_KILL_APP);
        } catch (Throwable t) {
            RawLogger.error(ctx, "PLUGIN_COMPONENT", t);
        }
    }

    @Override public IBinder onBind(Intent intent) {
        if (!PluginTrust.isSystemEnabled(this)) {
            RawLogger.write(this, "EVENT", "PLUGIN_BIND|rejected=system_off");
            return null;
        }
        try {
            int uid = Binder.getCallingUid();
            String pkg = PluginTrust.callerPackage(this, uid);
            String sig = pkg == null ? "" : PluginTrust.signingSha256(this, pkg);
            PluginTrust.Grant g = pkg == null ? null : PluginTrust.grantFor(this, pkg);
            if (!PluginTrust.grantUsable(g, sig)) {
                RawLogger.write(this, "EVENT", "PLUGIN_BIND|rejected=not_authorized|pkg="
                        + (pkg == null ? "?" : pkg));
                return null;
            }
            RawLogger.write(this, "EVENT", "PLUGIN_BIND|pkg=" + pkg + "|caps=" + g.caps);
        } catch (Throwable t) {
            RawLogger.error(this, "PLUGIN_BIND_CHECK", t);
            return null;
        }
        return binder;
    }

    @Override public boolean onUnbind(Intent intent) {
        RawLogger.write(this, "EVENT", "PLUGIN_UNBIND");
        return false;
    }

    private static void writeResult(Parcel reply, int status, String message, String data) {
        reply.writeInt(status);
        reply.writeString(message == null ? "" : message);
        reply.writeString(data == null ? "" : data);
    }

    private final IBinder binder = new Binder() {
        @Override protected boolean onTransact(int code, Parcel data, Parcel reply, int flags)
                throws RemoteException {
            if (code != PluginApi.TX_HANDSHAKE && code != PluginApi.TX_REQUEST) {
                return super.onTransact(code, data, reply, flags);
            }
            data.enforceInterface(PluginApi.GATEWAY_DESCRIPTOR);
            final PluginGatewayService svc = PluginGatewayService.this;
            boolean enabled = PluginTrust.isSystemEnabled(svc);
            int uid = Binder.getCallingUid();
            String pkg = PluginTrust.callerPackage(svc, uid);
            String sig = pkg == null ? "" : PluginTrust.signingSha256(svc, pkg);
            PluginTrust.Grant g = pkg == null ? null : PluginTrust.grantFor(svc, pkg);

            if (code == PluginApi.TX_HANDSHAKE) {
                reply.writeNoException();
                if (!enabled) {
                    reply.writeInt(PluginApi.RESULT_DISABLED);
                    reply.writeInt(0);
                    reply.writeInt(0);
                    reply.writeString("插件系统已关闭");
                    return true;
                }
                if (!PluginTrust.grantUsable(g, sig)) {
                    reply.writeInt(PluginApi.RESULT_DENIED);
                    reply.writeInt(0);
                    reply.writeInt(0);
                    reply.writeString(pkg == null ? "无法识别调用方" : "插件未授权或签名已变更，请在 GPSHP 中重新授权");
                    RawLogger.write(svc, "EVENT", "PLUGIN_CALL|pkg=" + (pkg == null ? "?" : pkg)
                            + "|cmd=handshake|result=denied");
                    return true;
                }
                reply.writeInt(PluginApi.RESULT_OK);
                reply.writeInt(PluginApi.API_VERSION);
                reply.writeInt(g.caps);
                reply.writeString("ok");
                RawLogger.write(svc, "EVENT", "PLUGIN_CALL|pkg=" + pkg + "|cmd=handshake|result=ok");
                return true;
            }

            // TX_REQUEST
            String cmd = null;
            try { cmd = data.readString(); } catch (Throwable ignored) { }
            reply.writeNoException();
            if (!enabled) {
                writeResult(reply, PluginApi.RESULT_DISABLED, "插件系统已关闭", "");
                log(pkg, cmd, "disabled");
                return true;
            }
            if (!PluginTrust.grantUsable(g, sig)) {
                writeResult(reply, PluginApi.RESULT_DENIED,
                        pkg == null ? "无法识别调用方" : "插件未授权或签名已变更，请在 GPSHP 中重新授权", "");
                log(pkg, cmd, "denied");
                return true;
            }
            if (cmd == null || !PluginApi.isValidCommand(cmd)) {
                writeResult(reply, PluginApi.RESULT_UNSUPPORTED, "不支持的命令", "");
                log(pkg, cmd, "unsupported");
                return true;
            }
            int need = PluginApi.requiredCap(cmd);
            if (!PluginTrust.grantCovers(g, sig, need)) {
                writeResult(reply, PluginApi.RESULT_DENIED,
                        "未授予该能力：" + PluginApi.capsSummary(need), "");
                log(pkg, cmd, "cap_denied");
                return true;
            }
            try {
                int status;
                String msg;
                String outData = "";
                if (PluginApi.CMD_STATUS.equals(cmd)) {
                    status = PluginApi.RESULT_OK;
                    msg = "ok";
                    outData = statusLines();
                } else {
                    int[] r = control(cmd);
                    status = r[0];
                    msg = resultMessage(r[1]);
                }
                writeResult(reply, status, msg, outData);
                log(pkg, cmd, status == PluginApi.RESULT_OK ? "ok" : ("err=" + status));
            } catch (Throwable t) {
                RawLogger.error(svc, "PLUGIN_CALL_HANDLE", t);
                writeResult(reply, PluginApi.RESULT_ERROR, "处理失败", "");
                log(pkg, cmd, "exception");
            }
            return true;
        }
    };

    private void log(String pkg, String cmd, String result) {
        RawLogger.write(this, "EVENT", "PLUGIN_CALL|pkg=" + (pkg == null ? "?" : pkg)
                + "|cmd=" + (cmd == null ? "?" : cmd) + "|result=" + result);
    }

    private static String resultMessage(int code) {
        switch (code) {
            case 0: return "ok";
            case 1: return "当前未在记录，插件只能控制已开始的记录";
            case 2: return "已处于暂停状态";
            case 3: return "未处于暂停状态";
            case 4: return "暂停中不能计圈";
            case 5: return "未授予定位权限，无法记录";
            default: return "失败";
        }
    }

    /** 状态摘要（不含坐标、不含轨迹文件内容）。 */
    private String statusLines() {
        StringBuilder sb = new StringBuilder();
        sb.append("running=").append(TrackService.sRunning ? 1 : 0).append('\n');
        sb.append("paused=").append(TrackService.sPaused ? 1 : 0).append('\n');
        sb.append("workout=").append(TrackService.sWorkoutType == null ? "" : TrackService.sWorkoutType).append('\n');
        sb.append("elapsed_s=").append(TrackService.sMovingS).append('\n');
        sb.append("distance_m=").append(TrackService.sDistM).append('\n');
        sb.append("points=").append(TrackService.sPoints).append('\n');
        sb.append("hr_bpm=").append(TrackService.sHr).append('\n');
        sb.append("avg_hr_bpm=").append(TrackService.sAvgHr).append('\n');
        sb.append("kcal=").append(Math.round(TrackService.sKcal)).append('\n');
        sb.append("api=").append(PluginApi.API_VERSION);
        return sb.toString();
    }

    /** 控制已开始的记录，返回 [结果码, 原因码]。 */
    private int[] control(String cmd) {
        if (!TrackService.sRunning) return new int[]{PluginApi.RESULT_ERROR, 1};
        String action;
        if (PluginApi.CMD_PAUSE.equals(cmd)) {
            if (TrackService.sPaused) return new int[]{PluginApi.RESULT_OK, 0};
            action = TrackService.ACTION_PAUSE;
        } else if (PluginApi.CMD_RESUME.equals(cmd)) {
            if (!TrackService.sPaused) return new int[]{PluginApi.RESULT_ERROR, 3};
            action = TrackService.ACTION_RESUME;
        } else if (PluginApi.CMD_STOP.equals(cmd)) {
            action = TrackService.ACTION_STOP;
        } else if (PluginApi.CMD_LAP.equals(cmd)) {
            if (TrackService.sPaused) return new int[]{PluginApi.RESULT_ERROR, 4};
            action = TrackService.ACTION_LAP;
        } else {
            return new int[]{PluginApi.RESULT_UNSUPPORTED, 0};
        }
        try {
            startService(new Intent(this, TrackService.class).setAction(action));
            return new int[]{PluginApi.RESULT_OK, 0};
        } catch (Throwable t) {
            RawLogger.error(this, "PLUGIN_CONTROL", t);
            return new int[]{PluginApi.RESULT_ERROR, 6};
        }
    }
}
