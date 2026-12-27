package com.gpshp.tracker;

import android.content.Context;
import android.content.Intent;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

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
    /** v1.9.14 BETA 目录当前工作目录（相对 betaRoot，根为 ""）。 */
    private String betaCwd = "";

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

    // ===================== v1.9.14 BETA 目录文件系统 =====================

    @Override
    public String betaCwd() {
        if (!alive) return "";
        return betaCwd;
    }

    @Override
    public boolean betaCd(String relPath) {
        if (!alive || ctx == null) return false;
        if (!TrackStore.hasDirectAccess(ctx)) return false;
        List<String> segs = resolveSegments(relPath);
        if (segs == null) return false; // 越界
        File target = fileUnderBeta(segs);
        if (target == null || !target.isDirectory()) return false;
        betaCwd = joinSegs(segs);
        return true;
    }

    @Override
    public String betaLs(String relPath) {
        if (!alive || ctx == null) return null;
        if (!TrackStore.hasDirectAccess(ctx)) return "错误：非直接存储模式，文件系统不可用\n";
        List<String> segs = resolveSegments(relPath);
        if (segs == null) return "错误：路径越界（不允许访问 BETA 目录之外）\n";
        File dir = fileUnderBeta(segs);
        if (dir == null || !dir.isDirectory()) return "错误：不是目录\n";
        File[] files = dir.listFiles();
        if (files == null) return "";
        List<File> sorted = new ArrayList<>(Arrays.asList(files));
        Collections.sort(sorted, new java.util.Comparator<File>() {
            @Override public int compare(File a, File b) {
                int d = Boolean.compare(b.isDirectory(), a.isDirectory());
                return d != 0 ? d : a.getName().compareToIgnoreCase(b.getName());
            }
        });
        StringBuilder sb = new StringBuilder();
        for (File f : sorted) {
            sb.append(f.getName()).append(f.isDirectory() ? "/" : "").append('\n');
        }
        return sb.toString();
    }

    @Override
    public String betaCat(String relPath) {
        if (!alive || ctx == null) return null;
        if (!TrackStore.hasDirectAccess(ctx)) return null;
        List<String> segs = resolveSegments(relPath);
        if (segs == null) return null;
        File f = fileUnderBeta(segs);
        if (f == null || !f.isFile()) return null;
        if (f.length() > JsonPlugin.MAX_BYTES) return "错误：文件过大（上限 " + (JsonPlugin.MAX_BYTES / 1024) + " KB）\n";
        try {
            FileInputStream fis = new FileInputStream(f);
            try {
                byte[] buf = new byte[(int) f.length()];
                int total = 0, n;
                while (total < buf.length && (n = fis.read(buf, total, buf.length - total)) > 0) {
                    total += n;
                }
                return new String(buf, 0, total, java.nio.charset.StandardCharsets.UTF_8);
            } finally {
                fis.close();
            }
        } catch (IOException e) {
            return "错误：读取失败 - " + e.getMessage() + "\n";
        }
    }

    @Override
    public boolean betaWrite(String relPath, String content) {
        if (!alive || ctx == null) return false;
        if (!TrackStore.hasDirectAccess(ctx)) return false;
        if (content == null) content = "";
        if (content.length() > JsonPlugin.MAX_BYTES) return false;
        List<String> segs = resolveSegments(relPath);
        if (segs == null || segs.isEmpty()) return false; // 不允许写 BETA 根本身
        File f = fileUnderBeta(segs);
        if (f == null) return false;
        File parent = f.getParentFile();
        if (parent != null && !parent.exists() && !parent.mkdirs()) return false;
        try {
            FileOutputStream fos = new FileOutputStream(f, false);
            try {
                fos.write(content.getBytes(java.nio.charset.StandardCharsets.UTF_8));
                fos.flush();
                return true;
            } finally {
                fos.close();
            }
        } catch (IOException e) {
            RawLogger.error(ctx, "EXT_BETA_WRITE", e);
            return false;
        }
    }

    @Override
    public boolean betaMkdir(String relPath) {
        if (!alive || ctx == null) return false;
        if (!TrackStore.hasDirectAccess(ctx)) return false;
        List<String> segs = resolveSegments(relPath);
        if (segs == null || segs.isEmpty()) return false;
        File f = fileUnderBeta(segs);
        if (f == null) return false;
        return f.exists() ? f.isDirectory() : f.mkdirs();
    }

    @Override
    public boolean betaRm(String relPath) {
        if (!alive || ctx == null) return false;
        if (!TrackStore.hasDirectAccess(ctx)) return false;
        List<String> segs = resolveSegments(relPath);
        if (segs == null || segs.isEmpty()) return false; // 不允许删 BETA 根
        File f = fileUnderBeta(segs);
        if (f == null || !f.exists()) return false;
        return f.delete();
    }

    // ===================== v1.9.15 dl 私有命令：加载存档 =====================

    @Override
    public boolean loadArchive(String name) {
        if (!alive || ctx == null) return false;
        if (!validArchiveName(name)) return false;
        try {
            ctx.getSharedPreferences("gpshp_state", Context.MODE_PRIVATE)
                    .edit()
                    .putString("pending_load_archive", name)
                    .apply();
            ctx.sendBroadcast(new Intent(MainActivity.ACTION_LOAD_ARCHIVE)
                    .setPackage(ctx.getPackageName()));
            return true;
        } catch (Throwable t) {
            RawLogger.error(ctx, "EXT_LOAD_ARCHIVE", t);
            return false;
        }
    }

    /** 纯文件名校验（不含路径分隔符、不含 ..、不超过 128 字符、须为 .data/.edata）。 */
    static boolean validArchiveName(String name) {
        if (name == null) return false;
        String n = name.trim();
        if (n.length() < 6 || n.length() > 128) return false;
        if (n.indexOf('/') >= 0 || n.indexOf('\\') >= 0 || n.contains("..")) return false;
        for (int i = 0; i < n.length(); i++) {
            char c = n.charAt(i);
            boolean ok = (c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z')
                    || (c >= '0' && c <= '9') || c == '_' || c == '-' || c == '.';
            if (!ok) return false;
        }
        String low = n.toLowerCase(java.util.Locale.US);
        return low.endsWith(".data") || low.endsWith(".edata");
    }

    // ---- 路径解析（纯逻辑，可单测） ----

    /**
     * 把 relPath 相对当前 cwd 解析成规范化的路径段列表。
     * · 拆分 / ，遇 "." 跳过，遇 ".." 弹栈；
     * · 若 ".." 导致栈空（越界 BETA 根），返回 null；
     * · relPath 为 null 或 "" 时返回当前 cwd 的段。
     */
    List<String> resolveSegments(String relPath) {
        List<String> base = splitPath(betaCwd);
        List<String> add = splitPath(relPath);
        List<String> out = new ArrayList<>(base);
        for (String s : add) {
            if (s.isEmpty() || s.equals(".")) continue;
            if (s.equals("..")) {
                if (out.isEmpty()) return null; // 越界
                out.remove(out.size() - 1);
            } else {
                out.add(s);
            }
        }
        return out;
    }

    private static List<String> splitPath(String p) {
        List<String> out = new ArrayList<>();
        if (p == null) return out;
        for (String s : p.split("[/\\\\]")) {
            if (!s.isEmpty()) out.add(s);
        }
        return out;
    }

    private static String joinSegs(List<String> segs) {
        if (segs == null || segs.isEmpty()) return "";
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < segs.size(); i++) {
            if (i > 0) sb.append('/');
            sb.append(segs.get(i));
        }
        return sb.toString();
    }

    /** 规范化段 → File，并做 canonical 越界校验。失败返回 null。 */
    private File fileUnderBeta(List<String> segs) {
        File root = BetaDir.betaRoot();
        File f = segs.isEmpty() ? root : new File(root, joinSegs(segs));
        try {
            String rootCanon = root.getCanonicalPath();
            String fCanon = f.getCanonicalPath();
            if (!fCanon.equals(rootCanon) && !fCanon.startsWith(rootCanon + File.separator)) {
                return null;
            }
        } catch (IOException e) {
            return null;
        }
        return f;
    }

    /** 标记 host 失效（onUnload 后调），后续所有方法返回默认值。 */
    void invalidate() {
        alive = false;
    }

    String regId() { return regId; }
    String regName() { return regName; }
    String regVersion() { return regVersion; }
}
