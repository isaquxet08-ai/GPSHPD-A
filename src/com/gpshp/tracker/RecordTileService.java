package com.gpshp.tracker;

import android.annotation.TargetApi;
import android.os.Build;
import android.service.quicksettings.Tile;
import android.service.quicksettings.TileService;

/**
 * v1.9.16 · 快捷设置磁贴：下拉通知栏一键开始 / 暂停 / 继续记录。
 * Android 7.0 (API 24) 原生 API，零第三方库、零新权限、不占主界面。
 */
@TargetApi(24)
public class RecordTileService extends TileService {
    @Override public void onTileAdded() { refresh(); }
    @Override public void onStartListening() { refresh(); }
    @Override public void onClick() {
        AutoActionReceiver.toggle(this);
        refresh();
    }

    private void refresh() {
        try {
            Tile t = getQsTile();
            if (t == null) return;
            boolean running = TrackService.sRunning;
            boolean paused = TrackService.sPaused;
            t.setState(running && !paused ? Tile.STATE_ACTIVE : Tile.STATE_INACTIVE);
            t.setLabel(!running ? "开始记录" : (paused ? "记录已暂停" : "暂停记录"));
            t.setContentDescription(!running ? "GPSHP 开始记录轨迹"
                    : (paused ? "GPSHP 继续记录轨迹" : "GPSHP 暂停记录轨迹"));
            if (Build.VERSION.SDK_INT >= 26) {
                t.setSubtitle(running ? formatDistance(TrackService.sDistM) : "GPSHP 轨迹");
            }
            t.updateTile();
        } catch (Throwable ignored) { }
    }

    private static String formatDistance(long m) {
        return m >= 1000 ? String.format(java.util.Locale.US, "%.2f km", m / 1000.0) : (m + " m");
    }
}
