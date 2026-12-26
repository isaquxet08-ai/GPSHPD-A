package com.gpshp.tracker;

import android.content.ContentResolver;
import android.content.ContentValues;
import android.content.Context;
import android.content.SharedPreferences;
import android.net.Uri;
import android.os.Build;
import android.os.Environment;
import android.provider.MediaStore;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;
import java.util.zip.ZipOutputStream;

/**
 * v1.9.0 换机备份 / 恢复（纯离线）：把全部 .data 轨迹与偏好设置打包为 zip，新手机导入即可。
 * 不包含蓝牙认证密钥（hr_auth_key* 永远跳过）；不联网、不加密（只是普通 zip，请自行妥善保管）。
 */
public class BackupRestore {
    public static final String PREF = "gpshp_state";
    public static final String SETTINGS_ENTRY = "settings.txt";
    public static final int MAX_ENTRIES = 300;
    public static final long MAX_ENTRY_BYTES = 30L * 1024 * 1024;
    public static final long MAX_TOTAL_BYTES = 80L * 1024 * 1024;

    private BackupRestore() { }

    // ===================== 纯逻辑（可单元测试） =====================

    /** 偏好设置序列化为文本：每行 "类型\t键\t值"，类型 S/I/L/F/B；跳过密钥类键。 */
    public static String encodeSettings(Map<String, ?> values) {
        StringBuilder sb = new StringBuilder();
        TreeMap<String, Object> sorted = new TreeMap<>();
        if (values != null) {
            for (Map.Entry<String, ?> e : values.entrySet()) {
                if (e.getKey() == null || e.getValue() == null) continue;
                if (isSensitiveKey(e.getKey())) continue;
                sorted.put(e.getKey(), e.getValue());
            }
        }
        for (Map.Entry<String, Object> e : sorted.entrySet()) {
            Object v = e.getValue();
            char type;
            String sv;
            if (v instanceof Boolean) { type = 'B'; sv = ((Boolean) v) ? "1" : "0"; }
            else if (v instanceof Integer) { type = 'I'; sv = v.toString(); }
            else if (v instanceof Long) { type = 'L'; sv = v.toString(); }
            else if (v instanceof Float) { type = 'F'; sv = v.toString(); }
            else if (v instanceof String) { type = 'S'; sv = (String) v; }
            else continue;
            sb.append(type).append('\t').append(escape(e.getKey())).append('\t')
                    .append(escape(sv)).append('\n');
        }
        return sb.toString();
    }

    /** 解析设置文本为 [类型, 键, 值] 列表；忽略格式错误行与密钥键。 */
    public static List<String[]> parseSettings(String text) {
        List<String[]> out = new ArrayList<>();
        if (text == null || text.isEmpty()) return out;
        String[] lines = text.split("\n");
        for (String line : lines) {
            if (line.isEmpty()) continue;
            String[] p = line.split("\t", 3);
            if (p.length != 3 || p[0].length() != 1) continue;
            char type = p[0].charAt(0);
            if ("SILFB".indexOf(type) < 0) continue;
            String key = unescape(p[1]);
            String value = unescape(p[2]);
            if (key.isEmpty() || isSensitiveKey(key)) continue;
            out.add(new String[]{String.valueOf(type), key, value});
        }
        return out;
    }

    /** 是否是 GPSHP 的 .data 内容（允许开头有 "# GPSHP DATA FORMAT" 注释行）。 */
    public static boolean isDataContent(String content) {
        if (content == null || content.isEmpty()) return false;
        return content.startsWith("HEADER|GPSHP") || content.contains("\nHEADER|GPSHP|");
    }

    public static boolean isSensitiveKey(String key) {
        return key != null && key.toLowerCase(Locale.ROOT).startsWith("hr_auth_key");
    }

    /** zip 条目名安全校验：拒绝绝对路径、..、反斜杠、控制字符与超长名字（防 zip slip）。 */
    public static boolean isSafeEntryName(String name) {
        if (name == null || name.isEmpty() || name.length() > 120) return false;
        if (name.startsWith("/") || name.startsWith("\\")) return false;
        if (name.contains("..") || name.contains("\\") || name.contains(":")) return false;
        for (int i = 0; i < name.length(); i++) {
            if (name.charAt(i) < 32) return false;
        }
        return true;
    }

    /** 把若干文本文件打包为 zip 字节数组。 */
    public static byte[] zipTextFiles(Map<String, String> files) throws IOException {
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        ZipOutputStream zos = new ZipOutputStream(bos);
        try {
            for (Map.Entry<String, String> e : files.entrySet()) {
                if (!isSafeEntryName(e.getKey())) continue;
                zipPut(zos, e.getKey(), e.getValue() == null ? "" : e.getValue());
            }
        } finally {
            zos.close();
        }
        return bos.toByteArray();
    }

    private static void zipPut(ZipOutputStream zos, String name, String text) throws IOException {
        ZipEntry ze = new ZipEntry(name);
        ze.setTime(System.currentTimeMillis());
        zos.putNextEntry(ze);
        zos.write(text.getBytes(StandardCharsets.UTF_8));
        zos.closeEntry();
    }

    /** 解压 zip 为 条目名 → 文本（仅安全名字；超过条目数 / 单条 / 总大小限制抛出 IOException）。 */
    public static Map<String, String> unzipTextFiles(byte[] zip) throws IOException {
        if (zip == null || zip.length == 0) throw new IOException("备份文件为空");
        Map<String, String> out = new LinkedHashMap<>();
        long total = 0;
        int count = 0;
        ZipInputStream zis = new ZipInputStream(new ByteArrayInputStream(zip));
        try {
            ZipEntry ze;
            byte[] buf = new byte[8192];
            while ((ze = zis.getNextEntry()) != null) {
                String name = ze.getName();
                if (ze.isDirectory()) continue;
                count++;
                if (count > MAX_ENTRIES) throw new IOException("备份内文件过多");
                if (!isSafeEntryName(name)) throw new IOException("备份内含非法文件名：" + name);
                ByteArrayOutputStream bos = new ByteArrayOutputStream();
                long size = 0;
                int n;
                while ((n = zis.read(buf)) > 0) {
                    size += n;
                    total += n;
                    if (size > MAX_ENTRY_BYTES || total > MAX_TOTAL_BYTES) throw new IOException("备份文件过大");
                    bos.write(buf, 0, n);
                }
                out.put(name, new String(bos.toByteArray(), StandardCharsets.UTF_8));
                zis.closeEntry();
            }
        } finally {
            try { zis.close(); } catch (Throwable ignored) { }
        }
        if (out.isEmpty()) throw new IOException("备份文件内容为空");
        return out;
    }

    // ===================== Android 侧 =====================

    /** 打包全部 .data 轨迹与偏好设置。 */
    public static byte[] buildBackupZip(Context ctx) throws IOException {
        Map<String, String> files = new LinkedHashMap<>();
        List<TrackStore.Summary> summaries = TrackStore.listSummaries(ctx);
        for (TrackStore.Summary s : summaries) {
            if (files.size() >= MAX_ENTRIES - 1) break;
            if (!isSafeEntryName(s.name)) continue;
            String content = TrackStore.read(ctx, s.name);
            if (!isDataContent(content)) continue;
            files.put(s.name, content);
        }
        SharedPreferences sp = ctx.getSharedPreferences(PREF, Context.MODE_PRIVATE);
        files.put(SETTINGS_ENTRY, encodeSettings(sp.getAll()));
        return zipTextFiles(files);
    }

    /** 把备份 zip 保存到公共目录（优先 GPSHP/backup，其次 Download/GPSHP/backup，最后 App 专属目录）。 */
    public static String saveBackupPackage(Context ctx, String name, byte[] bytes) throws IOException {
        String safe = PublicSupport.sanitizeDataFileName(name, null).replaceAll("\\.data$", ".zip");
        if (TrackStore.hasDirectAccess(ctx)) {
            File dir = new File(Environment.getExternalStorageDirectory(), TrackStore.ROOT_DIR + "/backup");
            if (!dir.exists() && !dir.mkdirs()) throw new IOException("无法创建目录 " + dir);
            File f = new File(dir, safe);
            OutputStream os = new FileOutputStream(f, false);
            try { os.write(bytes); os.flush(); } finally { os.close(); }
            return f.getAbsolutePath();
        }
        if (Build.VERSION.SDK_INT >= 29) {
            try {
                ContentResolver cr = ctx.getContentResolver();
                ContentValues v = new ContentValues();
                v.put(MediaStore.Downloads.DISPLAY_NAME, safe);
                v.put(MediaStore.Downloads.MIME_TYPE, "application/zip");
                v.put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS + "/GPSHP/backup");
                Uri uri = cr.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, v);
                if (uri == null) throw new IOException("MediaStore 创建备份失败");
                OutputStream os = cr.openOutputStream(uri);
                if (os == null) throw new IOException("MediaStore 打开备份输出流失败");
                try { os.write(bytes); os.flush(); } finally { os.close(); }
                return "Download/GPSHP/backup/" + safe;
            } catch (IOException e) {
                throw e;
            } catch (Throwable t) {
                throw new IOException("保存备份失败：" + t.getMessage());
            }
        }
        File dir = new File(ctx.getExternalFilesDir(null), "backup");
        if (!dir.exists() && !dir.mkdirs()) throw new IOException("无法创建备份目录");
        File f = new File(dir, safe);
        OutputStream os = new FileOutputStream(f, false);
        try { os.write(bytes); os.flush(); } finally { os.close(); }
        return f.getAbsolutePath();
    }

    public static String backupDirDescription(Context ctx) {
        if (TrackStore.hasDirectAccess(ctx)) {
            return new File(Environment.getExternalStorageDirectory(), TrackStore.ROOT_DIR + "/backup").getAbsolutePath();
        }
        if (Build.VERSION.SDK_INT >= 29) return "Download/GPSHP/backup";
        return new File(ctx.getExternalFilesDir(null), "backup").getAbsolutePath();
    }

    /** 从输入流恢复备份：不覆盖已存在的同名 .data，跳过密钥键；返回可读的恢复摘要。 */
    public static String restoreFromStream(Context ctx, InputStream in) throws IOException {
        byte[] all = readAllLimited(in, MAX_TOTAL_BYTES + 1024);
        Map<String, String> files = unzipTextFiles(all);
        int restored = 0, skipped = 0, settingsApplied = 0;
        List<String[]> settingsEntries = null;
        for (Map.Entry<String, String> e : files.entrySet()) {
            String name = e.getKey();
            if (SETTINGS_ENTRY.equals(name)) {
                settingsEntries = parseSettings(e.getValue());
                continue;
            }
            if (!name.toLowerCase(Locale.ROOT).endsWith(".data")) continue;
            String content = e.getValue();
            if (!isDataContent(content)) continue;
            if (TrackStore.read(ctx, name) != null) {
                skipped++;
                continue;
            }
            TrackStore.save(ctx, name, content, null);
            restored++;
        }
        if (settingsEntries != null && !settingsEntries.isEmpty()) {
            settingsApplied = applySettings(ctx, settingsEntries);
        }
        return "已恢复 " + restored + " 条轨迹记录，导入 " + settingsApplied + " 项设置"
                + (skipped > 0 ? "；已存在同名记录 " + skipped + " 条（未覆盖）" : "");
    }

    private static int applySettings(Context ctx, List<String[]> entries) {
        SharedPreferences.Editor ed = ctx.getSharedPreferences(PREF, Context.MODE_PRIVATE).edit();
        int applied = 0;
        for (String[] t : entries) {
            if (t == null || t.length < 3) continue;
            String type = t[0], key = t[1], val = t[2];
            if (isSensitiveKey(key)) continue;
            try {
                switch (type.charAt(0)) {
                    case 'S': ed.putString(key, val); applied++; break;
                    case 'I': ed.putInt(key, Integer.parseInt(val)); applied++; break;
                    case 'L': ed.putLong(key, Long.parseLong(val)); applied++; break;
                    case 'F': ed.putFloat(key, Float.parseFloat(val)); applied++; break;
                    case 'B': ed.putBoolean(key, "1".equals(val) || "true".equalsIgnoreCase(val)); applied++; break;
                    default: break;
                }
            } catch (Throwable ignored) { }
        }
        ed.apply();
        return applied;
    }

    private static byte[] readAllLimited(InputStream in, long limit) throws IOException {
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        byte[] buf = new byte[8192];
        long total = 0;
        int n;
        while ((n = in.read(buf)) > 0) {
            total += n;
            if (total > limit) throw new IOException("备份文件过大");
            bos.write(buf, 0, n);
        }
        return bos.toByteArray();
    }

    private static String escape(String s) {
        if (s == null) return "";
        StringBuilder sb = new StringBuilder(s.length() + 8);
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == '\\') sb.append("\\\\");
            else if (c == '\n') sb.append("\\n");
            else if (c == '\r') sb.append("\\r");
            else if (c == '\t') sb.append("\\t");
            else sb.append(c);
        }
        return sb.toString();
    }

    private static String unescape(String s) {
        if (s == null) return "";
        StringBuilder sb = new StringBuilder(s.length());
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == '\\' && i + 1 < s.length()) {
                char n = s.charAt(++i);
                if (n == 'n') sb.append('\n');
                else if (n == 'r') sb.append('\r');
                else if (n == 't') sb.append('\t');
                else if (n == '\\') sb.append('\\');
                else { sb.append('\\').append(n); }
            } else {
                sb.append(c);
            }
        }
        return sb.toString();
    }
}
