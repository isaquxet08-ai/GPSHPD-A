package com.gpshp.tracker;

import android.content.Context;
import android.os.Build;
import android.os.Environment;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 公共存储目录管理：GPSHP/data/*.data
 * Android 7-9 直接写 /sdcard/GPSHP/data；
 * Android 11+ 优先 MANAGE_EXTERNAL_STORAGE 直接写同路径，
 * 其次 SAF 授权 GPSHP 目录，最后 MediaStore 写入 Download/GPSHP/data。
 */
public class TrackStore {
    public static final String ROOT_DIR = "GPSHP";
    public static final String DATA_DIR = "data";

    public static class Entry {
        public String name;
        public String content;
        public String source;
        public long modified;
        public Entry(String name, String content, String source, long modified) {
            this.name = name;
            this.content = content;
            this.source = source;
            this.modified = modified;
        }
    }

    public static File publicDataDir() {
        return new File(Environment.getExternalStorageDirectory(), ROOT_DIR + File.separator + DATA_DIR);
    }

    public static boolean hasDirectAccess(Context ctx) {
        if (Build.VERSION.SDK_INT <= 29) {
            // Android 10 配合 requestLegacyExternalStorage=true 可直接写公共存储
            return ctx.checkSelfPermission(android.Manifest.permission.WRITE_EXTERNAL_STORAGE)
                    == android.content.pm.PackageManager.PERMISSION_GRANTED;
        }
        if (Build.VERSION.SDK_INT >= 30) {
            try {
                return Environment.isExternalStorageManager();
            } catch (Throwable t) {
                return false;
            }
        }
        return false;
    }

    public static boolean hasSaf(Context ctx) {
        return StorageBackends.hasSaf(ctx);
    }

    public static String locationDescription(Context ctx) {
        if (hasDirectAccess(ctx)) return publicDataDir().getAbsolutePath();
        if (hasSaf(ctx)) return "公共存储 /" + ROOT_DIR + "/" + DATA_DIR + "（已授权目录）";
        if (Build.VERSION.SDK_INT >= 29) return "公共存储 /Download/" + ROOT_DIR + "/" + DATA_DIR + "（媒体存储）";
        return publicDataDir().getAbsolutePath();
    }

    private static String writeDirect(String fileName, String content) throws IOException {
        File dir = publicDataDir();
        if (!dir.exists() && !dir.mkdirs()) throw new IOException("无法创建 GPSHP/data 目录");
        File f = new File(dir, fileName);
        FileOutputStream fos = new FileOutputStream(f, false);
        try {
            fos.write(content.getBytes(StandardCharsets.UTF_8));
            fos.flush();
        } finally {
            fos.close();
        }
        return f.getAbsolutePath();
    }

    private static String readDirect(String fileName) throws IOException {
        File f = new File(publicDataDir(), fileName);
        FileInputStream fis = new FileInputStream(f);
        try {
            byte[] buf = new byte[(int) f.length()];
            int off = 0;
            while (off < buf.length) {
                int n = fis.read(buf, off, buf.length - off);
                if (n <= 0) break;
                off += n;
            }
            return new String(buf, 0, off, StandardCharsets.UTF_8);
        } finally {
            fis.close();
        }
    }

    /** 保存 .data 文件；oldFileName 不为空表示续记后重命名，会删除旧文件。 */
    public static String save(Context ctx, String fileName, String content, String oldFileName) {
        String result = null;
        IOException lastErr = null;
        if (hasDirectAccess(ctx)) {
            try {
                result = writeDirect(fileName, content);
                if (oldFileName != null && !oldFileName.equals(fileName)) deleteDirect(oldFileName);
            } catch (IOException e) {
                lastErr = e;
            }
        }
        if (result == null && StorageBackends.hasSaf(ctx)) {
            try {
                result = StorageBackends.writeSaf(ctx, fileName, content);
                if (oldFileName != null && !oldFileName.equals(fileName))
                    StorageBackends.deleteSaf(ctx, oldFileName);
            } catch (Exception e) {
                lastErr = new IOException(e.getMessage());
            }
        }
        if (result == null && Build.VERSION.SDK_INT >= 29) {
            try {
                result = StorageBackends.writeMediaStore(ctx, fileName, content);
                if (oldFileName != null && !oldFileName.equals(fileName))
                    StorageBackends.deleteByName(ctx, oldFileName);
            } catch (Exception e) {
                lastErr = new IOException(e.getMessage());
            }
        }
        if (result == null) {
            throw new IllegalStateException("无法写入公共存储：" +
                    (lastErr == null ? "请先授予存储权限" : lastErr.getMessage()));
        }
        return result;
    }

    private static boolean deleteDirect(String fileName) {
        File f = new File(publicDataDir(), fileName);
        return f.exists() && f.delete();
    }

    /** 重命名记录：把旧文件内容另存为新文件名并删除旧文件；失败返回 false。 */
    public static boolean rename(Context ctx, String oldName, String newName) {
        if (oldName == null || newName == null || oldName.equals(newName)) return false;
        String content = read(ctx, oldName);
        if (content == null) return false;
        try {
            save(ctx, newName, content, oldName);
            return true;
        } catch (Throwable t) {
            return false;
        }
    }

    public static void delete(Context ctx, String fileName) {
        if (hasDirectAccess(ctx)) deleteDirect(fileName);
        if (StorageBackends.hasSaf(ctx)) StorageBackends.deleteSaf(ctx, fileName);
        if (Build.VERSION.SDK_INT >= 29) StorageBackends.deleteByName(ctx, fileName);
    }

    public static String read(Context ctx, String fileName) {
        if (hasDirectAccess(ctx)) {
            try { return readDirect(fileName); } catch (IOException ignored) { }
        }
        if (StorageBackends.hasSaf(ctx)) {
            try { return StorageBackends.readSaf(ctx, fileName); } catch (Exception ignored) { }
        }
        if (Build.VERSION.SDK_INT >= 29) {
            try { return StorageBackends.readMediaStore(ctx, fileName); } catch (Exception ignored) { }
        }
        return null;
    }

    public static class Summary {
        public String name;
        public String source;
        public long modified;
        public long size;
        public Summary(String name, String source, long modified, long size) {
            this.name = name; this.source = source; this.modified = modified; this.size = size;
        }
    }

    /** v1.9.15 是否是可列出的轨迹存档文件（.data 原文 / .edata 加密）。 */
    public static boolean isTrackFile(String name) {
        if (name == null) return false;
        String n = name.toLowerCase(java.util.Locale.US);
        return n.endsWith(".data") || n.endsWith(".edata");
    }

    /** 只列文件名/大小/修改时间，不预读全部内容，避免历史记录列表 OOM 或 ANR 崩溃。 */
    public static List<Summary> listSummaries(Context ctx) {
        Map<String, Summary> map = new LinkedHashMap<>();
        if (hasDirectAccess(ctx)) {
            File[] files = publicDataDir().listFiles();
            if (files != null) {
                for (File f : files) {
                    if (f.isFile() && isTrackFile(f.getName())) {
                        map.put(f.getName(), new Summary(f.getName(), f.getAbsolutePath(), f.lastModified(), f.length()));
                    }
                }
            }
        }
        if (StorageBackends.hasSaf(ctx)) {
            try {
                android.content.ContentResolver cr = ctx.getContentResolver();
                android.net.Uri tree = StorageBackends.getSafTree(ctx);
                android.net.Uri dir = StorageBackends.dirUri(ctx, "data");
                if (dir != null && tree != null) {
                    String parentId = android.provider.DocumentsContract.getDocumentId(dir);
                    android.net.Uri children = android.provider.DocumentsContract.buildChildDocumentsUriUsingTree(tree, parentId);
                    try (android.database.Cursor c = cr.query(children,
                            new String[]{android.provider.DocumentsContract.Document.COLUMN_DOCUMENT_ID,
                                    android.provider.DocumentsContract.Document.COLUMN_DISPLAY_NAME,
                                    android.provider.DocumentsContract.Document.COLUMN_LAST_MODIFIED,
                                    android.provider.DocumentsContract.Document.COLUMN_SIZE},
                            null, null, null)) {
                        if (c != null) {
                            while (c.moveToNext()) {
                                String name = c.getString(1);
                                if (isTrackFile(name) && !map.containsKey(name)) {
                                    map.put(name, new Summary(name, "GPSHP/data", c.getLong(2), c.getLong(3)));
                                }
                            }
                        }
                    }
                }
            } catch (Throwable ignored) { }
        }
        if (Build.VERSION.SDK_INT >= 29) {
            try {
                android.content.ContentResolver cr = ctx.getContentResolver();
                try (android.database.Cursor c = cr.query(android.provider.MediaStore.Downloads.EXTERNAL_CONTENT_URI,
                        new String[]{android.provider.MediaStore.Downloads.DISPLAY_NAME,
                                android.provider.MediaStore.Downloads.DATE_MODIFIED,
                                android.provider.MediaStore.Downloads.SIZE},
                        android.provider.MediaStore.Downloads.RELATIVE_PATH + " LIKE ?",
                        new String[]{"%GPSHP/data%"}, null)) {
                    if (c != null) {
                        while (c.moveToNext()) {
                            String name = c.getString(0);
                            if (isTrackFile(name) && !map.containsKey(name)) {
                                map.put(name, new Summary(name, "Download/GPSHP/data", c.getLong(1) * 1000L, c.getLong(2)));
                            }
                        }
                    }
                }
            } catch (Throwable ignored) { }
        }
        List<Summary> list = new ArrayList<>(map.values());
        Collections.sort(list, new Comparator<Summary>() {
            @Override public int compare(Summary a, Summary b) {
                return Long.compare(b.modified, a.modified);
            }
        });
        if (list.size() > 100) return new ArrayList<>(list.subList(0, 100));
        return list;
    }

    /** 原样追加日志到公共存储 GPSHP/<subDir>/<fileName>，不覆盖历史。 */
    public static String appendLog(Context ctx, String subDir, String fileName, String text) {
        IOException lastErr = null;
        if (hasDirectAccess(ctx)) {
            try {
                File dir = new File(Environment.getExternalStorageDirectory(),
                        ROOT_DIR + File.separator + subDir);
                if (!dir.exists() && !dir.mkdirs()) throw new IOException("无法创建目录 " + dir);
                File f = new File(dir, fileName);
                FileOutputStream fos = new FileOutputStream(f, true);
                try { fos.write(text.getBytes(StandardCharsets.UTF_8)); fos.flush(); }
                finally { fos.close(); }
                return f.getAbsolutePath();
            } catch (IOException e) { lastErr = e; }
        }
        if (StorageBackends.hasSaf(ctx)) {
            try { return StorageBackends.appendSaf(ctx, subDir, fileName, text); }
            catch (Exception e) { lastErr = new IOException(e.getMessage()); }
        }
        if (Build.VERSION.SDK_INT >= 29) {
            try { return StorageBackends.appendMediaStore(ctx, subDir, fileName, text); }
            catch (Exception e) { lastErr = new IOException(e.getMessage()); }
        }
        throw new IllegalStateException("无法写入原样日志：" +
                (lastErr == null ? "未授予存储权限" : lastErr.getMessage()));
    }

    public static String readLog(Context ctx, String subDir, String fileName) {
        if (hasDirectAccess(ctx)) {
            File f = new File(Environment.getExternalStorageDirectory(),
                    ROOT_DIR + File.separator + subDir + File.separator + fileName);
            if (f.exists()) {
                try {
                    FileInputStream fis = new FileInputStream(f);
                    try {
                        byte[] buf = new byte[(int) f.length()];
                        int off = 0;
                        while (off < buf.length) {
                            int n = fis.read(buf, off, buf.length - off);
                            if (n <= 0) break;
                            off += n;
                        }
                        return new String(buf, 0, off, StandardCharsets.UTF_8);
                    } finally { fis.close(); }
                } catch (IOException ignored) { }
            }
        }
        if (StorageBackends.hasSaf(ctx)) {
            try { return StorageBackends.readSafIn(ctx, subDir, fileName); } catch (Exception ignored) { }
        }
        if (Build.VERSION.SDK_INT >= 29) {
            try { return StorageBackends.readMediaStoreIn(ctx, subDir, fileName); } catch (Exception ignored) { }
        }
        return null;
    }

    /**
     * 只读日志文件末尾 maxChars 个字符（v1.9.18 原样日志加固）。
     * 直接存储通道用 RandomAccessFile 定位到文件尾，避免把几十 MB 的整天日志整份读进内存
     * 造成 HyperOS 上点击「原样日志」卡顿或 OOM；SAF / MediaStore 通道仍走 readLog 后取尾部。
     */
    public static String readLogTail(Context ctx, String subDir, String fileName, int maxChars) {
        if (maxChars <= 0) maxChars = 6000;
        if (hasDirectAccess(ctx)) {
            File f = new File(Environment.getExternalStorageDirectory(),
                    ROOT_DIR + File.separator + subDir + File.separator + fileName);
            if (f.isFile()) {
                try {
                    long len = f.length();
                    int readLen = (int) Math.min(len, (long) maxChars * 3 + 128);
                    byte[] buf = new byte[readLen];
                    RandomAccessFile raf = new RandomAccessFile(f, "r");
                    try {
                        raf.seek(len - readLen);
                        int off = 0;
                        while (off < readLen) {
                            int n = raf.read(buf, off, readLen - off);
                            if (n <= 0) break;
                            off += n;
                        }
                        String s = new String(buf, 0, off, StandardCharsets.UTF_8);
                        if (len > readLen) {
                            int nl = s.indexOf('\n');
                            if (nl >= 0 && nl < s.length() - 1) s = s.substring(nl + 1);
                        }
                        return s.length() > maxChars ? s.substring(s.length() - maxChars) : s;
                    } finally { raf.close(); }
                } catch (IOException ignored) { }
            }
        }
        String full = readLog(ctx, subDir, fileName);
        if (full == null) return null;
        return full.length() > maxChars ? full.substring(full.length() - maxChars) : full;
    }

    public static String logLocationDescription(Context ctx) {
        if (hasDirectAccess(ctx)) return publicDataDir().getParentFile().getAbsolutePath() + "/logs/";
        if (StorageBackends.hasSaf(ctx)) return "公共存储 /GPSHP/logs/（已授权目录）";
        if (Build.VERSION.SDK_INT >= 29) return "公共存储 /Download/GPSHP/logs/（媒体存储）";
        return publicDataDir().getParentFile().getAbsolutePath() + "/logs/";
    }
}
