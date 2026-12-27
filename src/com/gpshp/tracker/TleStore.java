package com.gpshp.tracker;

import android.content.Context;
import android.content.SharedPreferences;
import android.net.Uri;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

/**
 * v1.9.16 BETA · CelesTrak 免费 TLE 获取与本地缓存。
 *
 * CelesTrak GP 数据免费、无需 key、约每 2 小时更新；按其使用政策，
 * 本实现强制 6 小时节流并缓存到 GPSHP/BETA/tle/sats.tle，不频繁请求。
 * 也支持手动导入 .tle 文件，完全离线运行。
 */
public final class TleStore {
    private TleStore() {}

    public static final String PREF = "gpshp_state";
    public static final String KEY_LAST_FETCH = "tle_last_fetch_ms";
    public static final String KEY_CACHE = "tle_cache_text";
    public static final long FETCH_INTERVAL_MS = 6L * 3600L * 1000L;
    public static final int MAX_TLE_BYTES = 256 * 1024;

    public static final String[] GROUPS = {
            "gps-ops", "beidou", "galileo", "glo-ops", "stations", "visual"
    };

    public static String groupLabel(String g) {
        if ("gps-ops".equals(g)) return "GPS";
        if ("beidou".equals(g)) return "北斗";
        if ("galileo".equals(g)) return "Galileo";
        if ("glo-ops".equals(g)) return "GLONASS";
        if ("stations".equals(g)) return "空间站";
        if ("visual".equals(g)) return "目视亮星";
        return g;
    }

    private static File localFile(Context ctx) {
        File root = new File(android.os.Environment.getExternalStorageDirectory(),
                TrackStore.ROOT_DIR + File.separator + BetaDir.BETA + File.separator + "tle");
        return new File(root, "sats.tle");
    }

    public static long lastFetchMs(Context ctx) {
        if (ctx == null) return 0;
        return ctx.getSharedPreferences(PREF, Context.MODE_PRIVATE).getLong(KEY_LAST_FETCH, 0);
    }

    public static String load(Context ctx) {
        if (ctx == null) return "";
        try {
            if (TrackStore.hasDirectAccess(ctx)) {
                File f = localFile(ctx);
                if (f.isFile()) {
                    String t = readSmall(f);
                    if (t != null && t.length() > 0) return t;
                }
            }
        } catch (Throwable ignored) { }
        try {
            return ctx.getSharedPreferences(PREF, Context.MODE_PRIVATE).getString(KEY_CACHE, "");
        } catch (Throwable ignored) { }
        return "";
    }

    public static boolean save(Context ctx, String text) {
        if (ctx == null || text == null) return false;
        if (text.length() > MAX_TLE_BYTES) return false;
        boolean ok = false;
        try {
            if (TrackStore.hasDirectAccess(ctx)) {
                File f = localFile(ctx);
                File dir = f.getParentFile();
                if (dir != null && (dir.isDirectory() || dir.mkdirs())) {
                    FileOutputStream fos = new FileOutputStream(f, false);
                    try {
                        fos.write(text.getBytes(StandardCharsets.UTF_8));
                        fos.flush();
                        ok = true;
                    } finally {
                        fos.close();
                    }
                }
            }
        } catch (Throwable ignored) { }
        try {
            SharedPreferences sp = ctx.getSharedPreferences(PREF, Context.MODE_PRIVATE);
            sp.edit().putString(KEY_CACHE, text).apply();
            ok = true;
        } catch (Throwable ignored) { }
        return ok;
    }

    /** 从用户选择的 .tle / .txt 文件导入（SAF / MediaStore，不联网）。 */
    public static String importUri(Context ctx, Uri uri) {
        if (ctx == null || uri == null) return null;
        InputStream in = null;
        try {
            in = ctx.getContentResolver().openInputStream(uri);
            if (in == null) return null;
            BufferedReader br = new BufferedReader(new InputStreamReader(in, StandardCharsets.UTF_8));
            StringBuilder sb = new StringBuilder();
            String line;
            while ((line = br.readLine()) != null) {
                sb.append(line).append('\n');
                if (sb.length() > MAX_TLE_BYTES) return null;
            }
            String text = sb.toString();
            if (Sgp4.parseText(text).isEmpty()) return null;
            save(ctx, text);
            return text;
        } catch (Throwable t) {
            return null;
        } finally {
            if (in != null) try { in.close(); } catch (Throwable ignored) { }
        }
    }

    /** 从 CelesTrak 免费拉取指定分组；返回合并后的 TLE 文本，失败返回 null。 */
    public static String fetch(String[] groups) {
        StringBuilder all = new StringBuilder();
        int ok = 0;
        for (int i = 0; i < groups.length; i++) {
            String g = groups[i];
            String url = "https://celestrak.org/NORAD/elements/gp.php?GROUP=" + g + "&FORMAT=tle";
            String part = httpGet(url);
            if (part != null && part.length() > 0) {
                all.append("# GROUP ").append(g).append('\n').append(part);
                if (!part.endsWith("\n")) all.append('\n');
                ok++;
            }
            if (i + 1 < groups.length) {
                try { Thread.sleep(300); } catch (InterruptedException e) { return null; }
            }
        }
        return ok > 0 && Sgp4.parseText(all.toString()).size() > 0 ? all.toString() : null;
    }

    private static String httpGet(String urlStr) {
        HttpURLConnection conn = null;
        try {
            conn = (HttpURLConnection) new URL(urlStr).openConnection();
            conn.setRequestMethod("GET");
            conn.setConnectTimeout(6000);
            conn.setReadTimeout(8000);
            conn.setDoInput(true);
            if (conn.getResponseCode() != 200) return null;
            InputStream in = conn.getInputStream();
            BufferedReader br = new BufferedReader(new InputStreamReader(in, StandardCharsets.UTF_8));
            StringBuilder sb = new StringBuilder();
            String line;
            while ((line = br.readLine()) != null) {
                sb.append(line).append('\n');
                if (sb.length() > MAX_TLE_BYTES / 2) break;
            }
            br.close();
            return sb.toString();
        } catch (Throwable t) {
            return null;
        } finally {
            if (conn != null) try { conn.disconnect(); } catch (Throwable ignored) { }
        }
    }

    private static String readSmall(File f) throws IOException {
        FileInputStream fis = new FileInputStream(f);
        try {
            BufferedReader br = new BufferedReader(new InputStreamReader(fis, StandardCharsets.UTF_8));
            StringBuilder sb = new StringBuilder();
            String line;
            while ((line = br.readLine()) != null) {
                sb.append(line).append('\n');
                if (sb.length() > MAX_TLE_BYTES) return null;
            }
            return sb.toString();
        } finally {
            fis.close();
        }
    }

    public static List<Sgp4.Sat> cachedSats(Context ctx) {
        return Sgp4.parseText(load(ctx));
    }
}
