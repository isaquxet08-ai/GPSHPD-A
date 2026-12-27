package com.gpshp.tracker;

import android.content.ContentResolver;
import android.content.ContentValues;
import android.content.ContentUris;
import android.content.Context;
import android.database.Cursor;
import android.net.Uri;
import android.os.Build;
import android.os.Environment;
import android.provider.DocumentsContract;
import android.provider.MediaStore;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;

/**
 * v1.9.7 实验性功能（BETA）外置目录。
 *
 * 目录位置与 GPSHP/data 同级：
 *   GPSHP/BETA/            实验性功能相关文件根目录（总开关开启时创建；关闭后保留但不写入）
 *   GPSHP/BETA/plugins/    JSON 插件文件目录（放入 .json 后在「JSON 插件」列表里发现并加载）
 *
 * 与轨迹数据一致，按设备情况走三条通道：
 *   1) 直接存储：/sdcard/GPSHP/BETA/...（Android 7–10 有存储权限 / Android 11+ 有「所有文件访问」）；
 *   2) SAF：已授权 GPSHP 目录时，通过 DocumentsContract 逐级创建 BETA / plugins；
 *   3) MediaStore：Android 11+ 无上述权限时写到 Download/GPSHP/BETA/...（媒体存储）。
 * 这里只写文本说明与示例 JSON，不写代码、不写可执行文件，也不会删除用户放入的文件。
 */
public final class BetaDir {
    private BetaDir() {}

    public static final String BETA = "BETA";
    public static final String PLUGINS = "plugins";
    /** 相对 GPSHP 的插件目录。 */
    public static final String PLUGIN_REL = BETA + "/" + PLUGINS;
    public static final String README = "README.txt";
    public static final String EXAMPLE_FILE = "example_overlay.json";
    /** v1.9.8 受控面板示例（type = control，caps / actions 受控声明）。 */
    public static final String EXAMPLE_CONTROL_FILE = "example_control.json";
    /** 列表最多返回的插件文件数。 */
    public static final int MAX_FILES = 20;
    public static final int MAX_BYTES = JsonPlugin.MAX_BYTES;

    /** 从 BETA/plugins 读到的插件文件。 */
    public static final class Entry {
        public final String name;
        public final String content;
        public final String source;

        Entry(String name, String content, String source) {
            this.name = name;
            this.content = content;
            this.source = source;
        }
    }

    // ===================== 纯逻辑（可单测） =====================

    /** BETA 根目录说明。 */
    public static String betaReadme() {
        return "GPSHP 实验性功能（BETA）目录\n"
                + "================================\n"
                + "本目录与 GPSHP/data 同级，仅在「更多功能 → 实验性功能（BETA）」总开关开启时创建；\n"
                + "关闭总开关后本目录与其中的文件会保留，但应用不再写入。\n"
                + "\n"
                + "plugins/ —— JSON 声明式插件文件目录：\n"
                + "  · 把 .json 文件放进 plugins/（首部必须是 {，gpshp_plugin = 1）；\n"
                + "  · 打开 GPSHP → 实验性功能 → 插件系统 →「JSON 插件」，\n"
                + "    列表里会出现「BETA/plugins 发现」项，点击即可加载；\n"
                + "  · JSON 插件不加载代码、不申请新权限，只能显示宿主提供的字段、打开内置调试窗口，\n"
                + "    或用 type = control 声明受控面板（读取状态摘要 / 暂停 / 继续 / 计圈 / 停止，需逐项授权）；\n"
                + "  · 示例见 plugins/example_overlay.json 与 plugins/example_control.json，可复制修改后使用。\n";
    }

    /** plugins 目录说明（也放在 plugins/README.txt）。 */
    public static String pluginsReadme() {
        return "plugins/ —— JSON 声明式插件目录（BETA）\n"
                + "================================\n"
                + "1. 新建或复制一个 .json 文件放在本文件夹，首部（第一个非空字符）必须是 {。\n"
                + "2. 文件示例见 example_overlay.json（type = overlay，白名单字段）\n"
                + "   与 example_control.json（type = control，受控面板：caps 申请能力、actions 允许动作）。\n"
                + "3. 在 GPSHP 里进入「更多功能 → 实验性功能（BETA）→ 插件系统 → JSON 插件」，\n"
                + "   列表会列出本文件夹里的插件文件，点击即可加载。\n"
                + "4. 校验失败、或 id 与内置 debug_tool 冲突时不会加载；最多额外加载 8 个。\n"
                + "5. control 类型打开前需在应用内逐项授权（status / control），授权绑定 JSON 内容指纹，\n"
                + "   内容修改后自动失效；只能读取不含坐标的状态摘要、只能控制已开始的记录。\n"
                + "6. 这里只放声明式 JSON 插件，不加载代码、脚本或可执行文件。\n";
    }

    /** 示例 overlay 插件（可直接被 JsonPlugin.parse 通过）。 */
    public static String exampleOverlayJson() {
        return "{\n"
                + "  \"gpshp_plugin\": 1,\n"
                + "  \"id\": \"beta_example\",\n"
                + "  \"name\": \"BETA 示例\",\n"
                + "  \"version\": \"1.0\",\n"
                + "  \"type\": \"overlay\",\n"
                + "  \"overlay\": {\n"
                + "    \"title\": \"示例调试信息\",\n"
                + "    \"refresh_ms\": 1000,\n"
                + "    \"fields\": [\"time\", \"position\", \"accuracy\", \"satellites\", \"record\", \"distance\"]\n"
                + "  }\n"
                + "}\n";
    }

    /** v1.9.8 示例受控面板插件（type = control，可直接被 JsonPlugin.parse 通过）。 */
    public static String exampleControlJson() {
        return "{\n"
                + "  \"gpshp_plugin\": 1,\n"
                + "  \"id\": \"beta_control\",\n"
                + "  \"name\": \"BETA 受控示例\",\n"
                + "  \"version\": \"1.0\",\n"
                + "  \"type\": \"control\",\n"
                + "  \"control\": {\n"
                + "    \"title\": \"受控面板示例\",\n"
                + "    \"refresh_ms\": 1000,\n"
                + "    \"caps\": [\"status\", \"control\"],\n"
                + "    \"actions\": [\"pause\", \"resume\", \"lap\", \"stop\"],\n"
                + "    \"fields\": [\"record\", \"points\", \"distance\", \"hr\"]\n"
                + "  }\n"
                + "}\n";
    }

    /** 是否是可当作插件读取的 .json 文件名（不带路径、不以点开头）。 */
    public static boolean isJsonFileName(String name) {
        if (name == null) return false;
        String n = name.trim();
        if (n.length() <= 5) return false;
        if (n.indexOf('/') >= 0 || n.indexOf('\\') >= 0 || n.startsWith(".")) return false;
        return n.toLowerCase(Locale.US).endsWith(".json");
    }

    // ===================== 路径 =====================

    public static File betaRoot() {
        return new File(Environment.getExternalStorageDirectory(),
                TrackStore.ROOT_DIR + File.separator + BETA);
    }

    public static File pluginsDir() {
        return new File(betaRoot(), PLUGINS);
    }

    /** v1.9.13 规则文件子目录：BETA/plugins/rules/。 */
    public static final String RULES_SUB = "rules";
    public static File rulesDir() {
        return new File(pluginsDir(), RULES_SUB);
    }

    /** v1.9.13 列出 BETA/plugins/rules/ 下的 .json 规则文件名（仅直接存储模式；SAF/MediaStore 返回空）。 */
    public static java.util.List<String> listRuleFiles(Context ctx) {
        java.util.List<String> out = new java.util.ArrayList<>();
        if (ctx == null || !TrackStore.hasDirectAccess(ctx)) return out;
        try {
            File dir = rulesDir();
            if (!dir.exists()) return out;
            File[] files = dir.listFiles();
            if (files == null) return out;
            for (File f : files) {
                if (f.isFile() && f.getName().toLowerCase().endsWith(".json")) {
                    out.add(f.getName());
                }
            }
        } catch (Throwable ignored) { }
        return out;
    }

    /** v1.9.13 读取 BETA/plugins/rules/<name> 规则文件内容（三通道）。 */
    public static String readRuleFile(Context ctx, String name) {
        if (ctx == null || name == null) return null;
        return TrackStore.readLog(ctx, PLUGIN_REL + "/" + RULES_SUB, name);
    }

    /** 给界面展示的插件目录位置（纯描述，不触发 I/O）。 */
    public static String locationDescription(Context ctx) {
        if (ctx == null) return "";
        if (TrackStore.hasDirectAccess(ctx)) return pluginsDir().getAbsolutePath();
        if (TrackStore.hasSaf(ctx)) return "公共存储 /" + TrackStore.ROOT_DIR + "/" + PLUGIN_REL + "/（已授权目录）";
        if (Build.VERSION.SDK_INT >= 29) {
            return "公共存储 /Download/" + TrackStore.ROOT_DIR + "/" + PLUGIN_REL + "/（媒体存储）";
        }
        return pluginsDir().getAbsolutePath();
    }

    // ===================== 创建 =====================

    /**
     * 实验性功能总开关开启时调用：确保 GPSHP/BETA/ 与 GPSHP/BETA/plugins/ 存在，
     * 并补上说明文件与示例插件（已存在则不覆盖）；总开关关闭时直接返回 false。
     */
    public static boolean ensureCreated(Context ctx) {
        if (ctx == null || !Experimental.masterEnabled(ctx)) return false;
        try {
            if (TrackStore.hasDirectAccess(ctx)) {
                ensureDirect();
                return true;
            }
        } catch (Throwable t) {
            RawLogger.error(ctx, "BETA_DIR", t);
        }
        try {
            if (TrackStore.hasSaf(ctx)) {
                ensureSaf(ctx);
                return true;
            }
        } catch (Throwable t) {
            RawLogger.error(ctx, "BETA_DIR", t);
        }
        if (Build.VERSION.SDK_INT >= 29) {
            try {
                ensureMediaStore(ctx);
                return true;
            } catch (Throwable t) {
                RawLogger.error(ctx, "BETA_DIR", t);
            }
        }
        return false;
    }

    // ---- 直接存储 ----

    private static void ensureDirect() throws IOException {
        File root = betaRoot();
        File dir = pluginsDir();
        boolean fresh = !dir.exists();
        if (!root.exists() && !root.mkdirs() && !root.isDirectory()) {
            throw new IOException("无法创建 " + root);
        }
        if (!dir.exists() && !dir.mkdirs() && !dir.isDirectory()) {
            throw new IOException("无法创建 " + dir);
        }
        writeDirectIfAbsent(new File(root, README), betaReadme());
        writeDirectIfAbsent(new File(dir, README), pluginsReadme());
        if (fresh) writeDirectIfAbsent(new File(dir, EXAMPLE_FILE), exampleOverlayJson());
        writeDirectIfAbsent(new File(dir, EXAMPLE_CONTROL_FILE), exampleControlJson());
    }

    private static void writeDirectIfAbsent(File f, String content) throws IOException {
        if (f.exists()) return;
        FileOutputStream fos = new FileOutputStream(f, false);
        try {
            fos.write(content.getBytes(StandardCharsets.UTF_8));
            fos.flush();
        } finally {
            fos.close();
        }
    }

    private static String readFile(File f) throws IOException {
        FileInputStream fis = new FileInputStream(f);
        try {
            return readStream(fis, MAX_BYTES);
        } finally {
            fis.close();
        }
    }

    // ---- SAF ----

    private static Uri safTreeDoc(Uri tree, Uri doc) {
        try {
            return DocumentsContract.buildDocumentUriUsingTree(tree, DocumentsContract.getDocumentId(doc));
        } catch (Throwable t) {
            return doc;
        }
    }

    /** 在 SAF 目录下找直接子项（文件或文件夹）；找不到返回 null。 */
    private static Uri safChild(Context ctx, Uri dir, String name) throws IOException {
        Uri tree = StorageBackends.getSafTree(ctx);
        if (tree == null || dir == null) return null;
        String parentId = DocumentsContract.getDocumentId(dir);
        Uri children = DocumentsContract.buildChildDocumentsUriUsingTree(tree, parentId);
        ContentResolver cr = ctx.getContentResolver();
        try (Cursor c = cr.query(children, new String[]{
                DocumentsContract.Document.COLUMN_DOCUMENT_ID,
                DocumentsContract.Document.COLUMN_DISPLAY_NAME}, null, null, null)) {
            if (c != null) {
                while (c.moveToNext()) {
                    if (name.equals(c.getString(1))) {
                        return DocumentsContract.buildDocumentUriUsingTree(tree, c.getString(0));
                    }
                }
            }
        }
        return null;
    }

    private static Uri ensureSafChild(Context ctx, Uri tree, Uri parent, String name, boolean dir)
            throws IOException {
        Uri found = safChild(ctx, parent, name);
        if (found != null) return found;
        ContentResolver cr = ctx.getContentResolver();
        String mime = dir ? DocumentsContract.Document.MIME_TYPE_DIR : "text/plain";
        Uri created = DocumentsContract.createDocument(cr, parent, mime, name);
        if (created == null) {
            found = safChild(ctx, parent, name);
            if (found != null) return found;
            throw new IOException("无法创建 " + name);
        }
        return safTreeDoc(tree, created);
    }

    private static void ensureSaf(Context ctx) throws IOException {
        Uri tree = StorageBackends.getSafTree(ctx);
        if (tree == null) throw new IOException("未授权 SAF 目录");
        Uri root = DocumentsContract.buildDocumentUriUsingTree(tree,
                DocumentsContract.getTreeDocumentId(tree));
        Uri beta = safChild(ctx, root, BETA);
        boolean fresh = beta == null;
        if (beta == null) beta = ensureSafChild(ctx, tree, root, BETA, true);
        Uri dir = safChild(ctx, beta, PLUGINS);
        if (dir == null) {
            fresh = true;
            dir = ensureSafChild(ctx, tree, beta, PLUGINS, true);
        }
        writeSafIfAbsent(ctx, dir, README, pluginsReadme());
        if (fresh) writeSafIfAbsent(ctx, dir, EXAMPLE_FILE, exampleOverlayJson());
        writeSafIfAbsent(ctx, dir, EXAMPLE_CONTROL_FILE, exampleControlJson());
        writeSafIfAbsent(ctx, root, README, betaReadme());
    }

    private static void writeSafIfAbsent(Context ctx, Uri dir, String name, String content) throws IOException {
        if (safChild(ctx, dir, name) != null) return;
        ContentResolver cr = ctx.getContentResolver();
        Uri target = DocumentsContract.createDocument(cr, dir, "text/plain", name);
        if (target == null) {
            target = safChild(ctx, dir, name);
            if (target == null) throw new IOException("无法写入 " + name);
        }
        OutputStream os = cr.openOutputStream(target, "wt");
        if (os == null) throw new IOException("openOutputStream 返回 null");
        try {
            os.write(content.getBytes(StandardCharsets.UTF_8));
            os.flush();
        } finally {
            os.close();
        }
    }

    // ---- MediaStore ----

    private static String mediaBetaRel() {
        return Environment.DIRECTORY_DOWNLOADS + "/" + TrackStore.ROOT_DIR + "/" + BETA;
    }

    private static String mediaPluginsRel() {
        return mediaBetaRel() + "/" + PLUGINS;
    }

    private static Uri findMediaDoc(Context ctx, String rel, String name) {
        ContentResolver cr = ctx.getContentResolver();
        try (Cursor c = cr.query(MediaStore.Downloads.EXTERNAL_CONTENT_URI,
                new String[]{MediaStore.Downloads._ID},
                MediaStore.Downloads.DISPLAY_NAME + "=? AND " + MediaStore.Downloads.RELATIVE_PATH + "=?",
                new String[]{name, rel + "/"}, null)) {
            if (c != null && c.moveToFirst()) {
                return ContentUris.withAppendedId(MediaStore.Downloads.EXTERNAL_CONTENT_URI, c.getLong(0));
            }
        } catch (Throwable ignored) { }
        return null;
    }

    private static void ensureMediaStore(Context ctx) throws IOException {
        String betaRel = mediaBetaRel();
        String pluginsRel = mediaPluginsRel();
        boolean fresh = false;
        ContentResolver cr = ctx.getContentResolver();
        try (Cursor c = cr.query(MediaStore.Downloads.EXTERNAL_CONTENT_URI,
                new String[]{MediaStore.Downloads._ID},
                MediaStore.Downloads.RELATIVE_PATH + "=?",
                new String[]{pluginsRel + "/"}, null)) {
            fresh = c == null || !c.moveToFirst();
        }
        writeMediaIfAbsent(ctx, betaRel, README, "text/plain", betaReadme());
        writeMediaIfAbsent(ctx, pluginsRel, README, "text/plain", pluginsReadme());
        if (fresh) {
            writeMediaIfAbsent(ctx, pluginsRel, EXAMPLE_FILE, "application/json", exampleOverlayJson());
        }
        writeMediaIfAbsent(ctx, pluginsRel, EXAMPLE_CONTROL_FILE, "application/json", exampleControlJson());
    }

    private static void writeMediaIfAbsent(Context ctx, String rel, String name, String mime, String content)
            throws IOException {
        if (findMediaDoc(ctx, rel, name) != null) return;
        ContentResolver cr = ctx.getContentResolver();
        ContentValues values = new ContentValues();
        values.put(MediaStore.Downloads.DISPLAY_NAME, name);
        values.put(MediaStore.Downloads.MIME_TYPE, mime);
        values.put(MediaStore.Downloads.RELATIVE_PATH, rel);
        Uri uri = cr.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values);
        if (uri == null) throw new IOException("MediaStore 插入失败");
        OutputStream os = cr.openOutputStream(uri, "wt");
        if (os == null) throw new IOException("MediaStore openOutputStream 返回 null");
        try {
            os.write(content.getBytes(StandardCharsets.UTF_8));
            os.flush();
        } finally {
            os.close();
        }
    }

    // ===================== 列出 BETA/plugins 下的 JSON 插件 =====================

    /** 读取 GPSHP/BETA/plugins/ 下的 .json 文件（不加载、不执行，只返回文本供解析）。 */
    public static List<Entry> listJsonPlugins(Context ctx) {
        List<Entry> out = new ArrayList<>();
        if (ctx == null) return out;
        try {
            if (TrackStore.hasDirectAccess(ctx)) {
                listDirect(out);
            } else if (TrackStore.hasSaf(ctx)) {
                listSaf(ctx, out);
            } else if (Build.VERSION.SDK_INT >= 29) {
                listMediaStore(ctx, out);
            }
        } catch (Throwable t) {
            RawLogger.error(ctx, "BETA_DIR_LIST", t);
        }
        // 按文件名去重并排序，最多 MAX_FILES 个
        List<Entry> dedup = new ArrayList<>();
        List<String> seen = new ArrayList<>();
        Collections.sort(out, new Comparator<Entry>() {
            @Override public int compare(Entry a, Entry b) {
                return a.name.compareToIgnoreCase(b.name);
            }
        });
        for (Entry e : out) {
            if (seen.contains(e.name)) continue;
            seen.add(e.name);
            dedup.add(e);
            if (dedup.size() >= MAX_FILES) break;
        }
        return dedup;
    }

    private static void listDirect(List<Entry> out) {
        File dir = pluginsDir();
        File[] files = dir.isDirectory() ? dir.listFiles() : null;
        if (files == null) return;
        for (File f : files) {
            if (!f.isFile() || !isJsonFileName(f.getName())) continue;
            if (f.length() <= 0 || f.length() > MAX_BYTES) continue;
            try {
                out.add(new Entry(f.getName(), readFile(f), f.getAbsolutePath()));
            } catch (IOException ignored) { }
        }
    }

    private static void listSaf(Context ctx, List<Entry> out) {
        try {
            Uri tree = StorageBackends.getSafTree(ctx);
            if (tree == null) return;
            Uri root = DocumentsContract.buildDocumentUriUsingTree(tree,
                    DocumentsContract.getTreeDocumentId(tree));
            Uri beta = safChild(ctx, root, BETA);
            if (beta == null) return;
            Uri dir = safChild(ctx, beta, PLUGINS);
            if (dir == null) return;
            Uri children = DocumentsContract.buildChildDocumentsUriUsingTree(tree,
                    DocumentsContract.getDocumentId(dir));
            ContentResolver cr = ctx.getContentResolver();
            try (Cursor c = cr.query(children, new String[]{
                    DocumentsContract.Document.COLUMN_DOCUMENT_ID,
                    DocumentsContract.Document.COLUMN_DISPLAY_NAME,
                    DocumentsContract.Document.COLUMN_SIZE}, null, null, null)) {
                if (c == null) return;
                while (c.moveToNext()) {
                    String name = c.getString(1);
                    if (!isJsonFileName(name)) continue;
                    long size = c.isNull(2) ? -1 : c.getLong(2);
                    if (size == 0 || size > MAX_BYTES) continue;
                    Uri doc = DocumentsContract.buildDocumentUriUsingTree(tree, c.getString(0));
                    try (InputStream is = cr.openInputStream(doc)) {
                        String content = readStream(is, MAX_BYTES);
                        out.add(new Entry(name, content,
                                "SAF: /" + TrackStore.ROOT_DIR + "/" + PLUGIN_REL + "/" + name));
                    } catch (Exception ignored) { }
                }
            }
        } catch (Throwable ignored) { }
    }

    private static void listMediaStore(Context ctx, List<Entry> out) {
        String rel = mediaPluginsRel();
        ContentResolver cr = ctx.getContentResolver();
        try (Cursor c = cr.query(MediaStore.Downloads.EXTERNAL_CONTENT_URI,
                new String[]{MediaStore.Downloads._ID, MediaStore.Downloads.DISPLAY_NAME,
                        MediaStore.Downloads.SIZE},
                MediaStore.Downloads.RELATIVE_PATH + "=?", new String[]{rel + "/"}, null)) {
            if (c == null) return;
            while (c.moveToNext()) {
                String name = c.getString(1);
                if (!isJsonFileName(name)) continue;
                long size = c.isNull(2) ? -1 : c.getLong(2);
                if (size == 0 || size > MAX_BYTES) continue;
                Uri uri = ContentUris.withAppendedId(MediaStore.Downloads.EXTERNAL_CONTENT_URI, c.getLong(0));
                try (InputStream is = cr.openInputStream(uri)) {
                    String content = readStream(is, MAX_BYTES);
                    out.add(new Entry(name, content,
                            "/Download/" + TrackStore.ROOT_DIR + "/" + PLUGIN_REL + "/" + name));
                } catch (Exception ignored) { }
            }
        } catch (Throwable ignored) { }
    }

    private static String readStream(InputStream is, int maxBytes) throws IOException {
        if (is == null) return "";
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        byte[] buf = new byte[4096];
        int total = 0, n;
        while ((n = is.read(buf)) > 0) {
            total += n;
            if (total > maxBytes) throw new IOException("文件过大（上限 " + (maxBytes / 1024) + " KB）");
            bos.write(buf, 0, n);
        }
        return new String(bos.toByteArray(), StandardCharsets.UTF_8);
    }
}
