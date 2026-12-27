package com.gpshp.tracker;

import android.content.Context;
import android.content.Intent;

/**
 * v1.9.13 {@link GpshpHost} 门面实现：把宿主能力接入 TrackService 真实后端。
 *
 * 设计：
 *  · 读状态直接读 {@link TrackService} 的静态快照字段（sRunning/sPaused/sPoints/sDistM/sHr），
 *    与 {@link PluginControl#statusData()} 同源，不需 TrackService 实例引用；
 *  · 调已有动作（pause/resume/lap/stop）复用 {@link PluginControl#exec}，通过 Intent 触发 TrackService；
 *  · 写标记（markWaypoint）/写字段（setField）通过 Intent（ACTION_MARK/ACTION_FIELD）异步触发 TrackService，
 *    返回 true 表示请求已发送（不保证同步写入完成，插件不应依赖立即可见）；
 *  · 持有 Context 仅用于 startService，不把 Context 暴露给插件代码（门面原则）；
 *  · onUnload 后所有方法返回默认值（host 失效）。
 */
class GpshpHostImpl implements GpshpHost {
    private final Context ctx;
    private boolean alive = true;
    private String regId;
    private String regName;
    private String regVersion;

    GpshpHostImpl(Context ctx) {
        this.ctx = ctx == null ? null : ctx.getApplicationContext();
    }

    @Override
    public boolean register(String id, String name, String version) {
        if (!alive || ctx == null) return false;
        if (!JsonPlugin.isValidId(id)) return false;
        if (name == null || name.length() > 24) return false;
        if (version == null || version.length() > 16) return false;
        this.regId = id;
        this.regName = name;
        this.regVersion = version;
        RawLogger.write(ctx, "EVENT", "EXT_REGISTER|id=" + id + "|name=" + name + "|ver=" + version);
        return true;
    }

    @Override
    public String statusSummary() {
        if (!alive) return "";
        return PluginControl.statusSummary();
    }

    @Override
    public boolean isTracking() {
        return alive && TrackService.sRunning;
    }

    @Override
    public boolean isPaused() {
        return alive && TrackService.sPaused;
    }

    @Override
    public int pointCount() {
        return alive ? TrackService.sPoints : 0;
    }

    @Override
    public double distanceMeters() {
        return alive ? TrackService.sDistM : -1;
    }

    @Override
    public int heartRate() {
        return alive ? TrackService.sHr : 0;
    }

    @Override
    public boolean execAction(String action) {
        if (!alive || ctx == null) return false;
        int[] r = PluginControl.exec(ctx, action);
        return r.length > 0 && r[0] == PluginApi.RESULT_OK;
    }

    @Override
    public boolean markWaypoint(String tag, String note) {
        if (!alive || ctx == null) return false;
        if (!TrackService.sRunning) return false;
        String t = tag == null ? "" : tag.trim();
        String n = note == null ? "" : note.trim();
        if (t.length() > 32) t = t.substring(0, 32);
        if (n.length() > 128) n = n.substring(0, 128);
        try {
            Intent i = new Intent(ctx, TrackService.class)
                    .setAction(TrackService.ACTION_MARK)
                    .putExtra(TrackService.EXTRA_TAG, t)
                    .putExtra(TrackService.EXTRA_NOTE, n);
            ctx.startService(i);
            return true;
        } catch (Throwable t2) {
            RawLogger.error(ctx, "EXT_MARK", t2);
            return false;
        }
    }

    @Override
    public boolean setField(String key, String value) {
        if (!alive || ctx == null) return false;
        if (!TrackService.sRunning) return false;
        if (!JsonPlugin.isValidId(key)) return false;
        String v = value == null ? "" : value.trim();
        if (v.length() > 128) v = v.substring(0, 128);
        try {
            Intent i = new Intent(ctx, TrackService.class)
                    .setAction(TrackService.ACTION_FIELD)
                    .putExtra(TrackService.EXTRA_KEY, key)
                    .putExtra(TrackService.EXTRA_VALUE, v);
            ctx.startService(i);
            return true;
        } catch (Throwable t) {
            RawLogger.error(ctx, "EXT_FIELD", t);
            return false;
        }
    }

    /** 标记 host 失效（onUnload 后调），后续所有方法返回默认值。 */
    void invalidate() {
        alive = false;
    }

    String regId() { return regId; }
    String regName() { return regName; }
    String regVersion() { return regVersion; }
}
