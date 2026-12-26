package com.gpshp.tracker;

import android.content.ContentResolver;
import android.content.ContentValues;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.database.Cursor;
import android.net.Uri;
import android.content.ContentUris;
import android.os.Build;
import android.os.Environment;
import android.provider.DocumentsContract;
import android.provider.MediaStore;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

/** SAF 与 MediaStore 存储后端（仅在 API 29+ 分支调用）。 */
public class StorageBackends {
    private static final String PREF = "gpshp_storage";
    private static final String KEY_TREE = "saf_tree_uri";

    public static class SafEntry {
        public String name;
        public String content;
        public long modified;
        public SafEntry(String name, String content, long modified) {
            this.name = name;
            this.content = content;
            this.modified = modified;
        }
    }

    public static void saveSafTree(Context ctx, Uri treeUri) {
        ctx.getSharedPreferences(PREF, Context.MODE_PRIVATE).edit()
                .putString(KEY_TREE, treeUri.toString()).apply();
    }

    public static void clearSafTree(Context ctx) {
        ctx.getSharedPreferences(PREF, Context.MODE_PRIVATE).edit().remove(KEY_TREE).apply();
    }

    public static Uri getSafTree(Context ctx) {
        String s = ctx.getSharedPreferences(PREF, Context.MODE_PRIVATE).getString(KEY_TREE, null);
        if (s == null || s.length() == 0) return null;
        try { return Uri.parse(s); } catch (Exception e) { return null; }
    }

    public static boolean hasSaf(Context ctx) {
        return getSafTree(ctx) != null;
    }

    public static Intent openTreeIntent() {
        Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT_TREE);
        intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION
                | Intent.FLAG_GRANT_WRITE_URI_PERMISSION
                | Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION
                | Intent.FLAG_GRANT_PREFIX_URI_PERMISSION);
        return intent;
    }

    public static void takePersistablePermission(Context ctx, Uri uri) {
        try {
            ctx.getContentResolver().takePersistableUriPermission(uri,
                    Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_WRITE_URI_PERMISSION);
        } catch (Exception ignored) { }
    }

    public static Uri dirUri(Context ctx, String subDir) throws IOException {
        Uri tree = getSafTree(ctx);
        if (tree == null) throw new IOException("未授权 SAF 目录");
        String treeId = DocumentsContract.getTreeDocumentId(tree);
        Uri target = DocumentsContract.buildDocumentUriUsingTree(tree, treeId + "/" + subDir);
        ContentResolver cr = ctx.getContentResolver();
        try (Cursor c = cr.query(target, new String[]{DocumentsContract.Document.COLUMN_DOCUMENT_ID}, null, null, null)) {
            if (c != null && c.moveToFirst()) return target;
        } catch (Exception ignored) { }
        Uri parent = DocumentsContract.buildDocumentUriUsingTree(tree, treeId);
        return DocumentsContract.createDocument(cr, parent, DocumentsContract.Document.MIME_TYPE_DIR, subDir);
    }

    private static Uri dataDirUri(Context ctx) throws IOException {
        return dirUri(ctx, "data");
    }

    private static Uri findDoc(Context ctx, String name) throws IOException {
        return findDocIn(ctx, "data", name);
    }

    private static Uri findDocIn(Context ctx, String subDir, String name) throws IOException {
        Uri dir = dirUri(ctx, subDir);
        String parentId = DocumentsContract.getDocumentId(dir);
        Uri children = DocumentsContract.buildChildDocumentsUriUsingTree(getSafTree(ctx), parentId);
        ContentResolver cr = ctx.getContentResolver();
        try (Cursor c = cr.query(children, new String[]{DocumentsContract.Document.COLUMN_DOCUMENT_ID,
                DocumentsContract.Document.COLUMN_DISPLAY_NAME}, null, null, null)) {
            if (c != null) {
                while (c.moveToNext()) {
                    if (name.equals(c.getString(1))) {
                        return DocumentsContract.buildDocumentUriUsingTree(getSafTree(ctx), c.getString(0));
                    }
                }
            }
        }
        return null;
    }

    public static Uri createSafDocument(Context ctx, String name) throws IOException {
        return DocumentsContract.createDocument(ctx.getContentResolver(),
                dataDirUri(ctx), "image/png", name);
    }

    public static String writeSaf(Context ctx, String name, String content) throws IOException {
        ContentResolver cr = ctx.getContentResolver();
        Uri existing = findDoc(ctx, name);
        Uri target = existing;
        if (target == null) {
            target = DocumentsContract.createDocument(cr, dataDirUri(ctx), "application/octet-stream", name);
        }
        try (OutputStream os = cr.openOutputStream(target, "wt")) {
            os.write(content.getBytes(StandardCharsets.UTF_8));
            os.flush();
        }
        return "SAF: GPSHP/data/" + name;
    }

    public static String readSaf(Context ctx, String name) throws IOException {
        Uri doc = findDoc(ctx, name);
        if (doc == null) return null;
        try (InputStream is = ctx.getContentResolver().openInputStream(doc)) {
            return streamToString(is);
        }
    }

    public static void deleteSaf(Context ctx, String name) {
        try {
            Uri doc = findDoc(ctx, name);
            if (doc != null) DocumentsContract.deleteDocument(ctx.getContentResolver(), doc);
        } catch (Exception ignored) { }
    }

    public static List<SafEntry> listSaf(Context ctx) {
        List<SafEntry> out = new ArrayList<>();
        try {
            Uri dir = dataDirUri(ctx);
            String parentId = DocumentsContract.getDocumentId(dir);
            Uri children = DocumentsContract.buildChildDocumentsUriUsingTree(getSafTree(ctx), parentId);
            ContentResolver cr = ctx.getContentResolver();
            try (Cursor c = cr.query(children, new String[]{DocumentsContract.Document.COLUMN_DOCUMENT_ID,
                    DocumentsContract.Document.COLUMN_DISPLAY_NAME, DocumentsContract.Document.COLUMN_LAST_MODIFIED},
                    null, null, null)) {
                if (c != null) {
                    while (c.moveToNext()) {
                        String name = c.getString(1);
                        if (name == null || !name.toLowerCase().endsWith(".data")) continue;
                        Uri doc = DocumentsContract.buildDocumentUriUsingTree(getSafTree(ctx), c.getString(0));
                        try (InputStream is = cr.openInputStream(doc)) {
                            out.add(new SafEntry(name, streamToString(is), c.getLong(2)));
                        } catch (Exception ignored) { }
                    }
                }
            }
        } catch (Throwable ignored) { }
        return out;
    }

    private static String mediaRelativePath() {
        return Environment.DIRECTORY_DOWNLOADS + "/GPSHP/data";
    }

    /** 兼容 Android 7-16：MediaStore.X.getContentUri(volume, id) 是 API 30 才有，
     * 在 Android 10 上会抛 NoSuchMethodError，统一用 ContentUris.withAppendedId。 */
    private static Uri downloadUri(long id) {
        return ContentUris.withAppendedId(MediaStore.Downloads.EXTERNAL_CONTENT_URI, id);
    }

    public static String writeMediaStore(Context ctx, String name, String content) throws IOException {
        ContentResolver cr = ctx.getContentResolver();
        String rel = mediaRelativePath();
        Uri uri = null;
        try (Cursor c = cr.query(MediaStore.Downloads.EXTERNAL_CONTENT_URI,
                new String[]{MediaStore.Downloads._ID},
                MediaStore.Downloads.DISPLAY_NAME + "=? AND " + MediaStore.Downloads.RELATIVE_PATH + "=?",
                new String[]{name, rel + "/"}, null)) {
            if (c != null && c.moveToFirst()) {
                uri = downloadUri(c.getLong(0));
            }
        } catch (Exception ignored) { }
        if (uri == null) {
            ContentValues values = new ContentValues();
            values.put(MediaStore.Downloads.DISPLAY_NAME, name);
            values.put(MediaStore.Downloads.MIME_TYPE, "application/octet-stream");
            values.put(MediaStore.Downloads.RELATIVE_PATH, rel);
            uri = cr.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values);
            if (uri == null) throw new IOException("MediaStore 插入失败");
        }
        OutputStream os = cr.openOutputStream(uri, "wt");
        if (os == null) throw new IOException("MediaStore openOutputStream 返回 null (wt)");
        try {
            os.write(content.getBytes(StandardCharsets.UTF_8));
            os.flush();
        } finally { os.close(); }
        return "Download/GPSHP/data/" + name;
    }

    public static String readMediaStore(Context ctx, String name) throws IOException {
        ContentResolver cr = ctx.getContentResolver();
        try (Cursor c = cr.query(MediaStore.Downloads.EXTERNAL_CONTENT_URI,
                new String[]{MediaStore.Downloads._ID},
                MediaStore.Downloads.DISPLAY_NAME + "=?", new String[]{name}, null)) {
            if (c != null && c.moveToFirst()) {
                Uri uri = downloadUri(c.getLong(0));
                try (InputStream is = cr.openInputStream(uri)) {
                    return streamToString(is);
                }
            }
        }
        return null;
    }

    public static List<SafEntry> listMediaStore(Context ctx) {
        List<SafEntry> out = new ArrayList<>();
        ContentResolver cr = ctx.getContentResolver();
        try (Cursor c = cr.query(MediaStore.Downloads.EXTERNAL_CONTENT_URI,
                new String[]{MediaStore.Downloads._ID, MediaStore.Downloads.DISPLAY_NAME,
                        MediaStore.Downloads.DATE_MODIFIED, MediaStore.Downloads.RELATIVE_PATH},
                MediaStore.Downloads.RELATIVE_PATH + " LIKE ?",
                new String[]{"%" + "GPSHP/data%"}, null)) {
            if (c != null) {
                while (c.moveToNext()) {
                    String name = c.getString(1);
                    if (name == null || !name.toLowerCase().endsWith(".data")) continue;
                    Uri uri = downloadUri(c.getLong(0));
                    try (InputStream is = cr.openInputStream(uri)) {
                        out.add(new SafEntry(name, streamToString(is), c.getLong(2) * 1000L));
                    } catch (Exception ignored) { }
                }
            }
        } catch (Throwable ignored) { }
        return out;
    }

    public static void deleteByName(Context ctx, String name) {
        try {
            ContentResolver cr = ctx.getContentResolver();
            try (Cursor c = cr.query(MediaStore.Downloads.EXTERNAL_CONTENT_URI,
                    new String[]{MediaStore.Downloads._ID},
                    MediaStore.Downloads.DISPLAY_NAME + "=?", new String[]{name}, null)) {
                if (c != null && c.moveToFirst()) {
                    Uri uri = downloadUri(c.getLong(0));
                    cr.delete(uri, null, null);
                }
            }
        } catch (Exception ignored) { }
    }

    public static String appendSaf(Context ctx, String subDir, String name, String text) throws IOException {
        ContentResolver cr = ctx.getContentResolver();
        Uri existing = findDocIn(ctx, subDir, name);
        Uri target = existing;
        if (target == null) {
            target = DocumentsContract.createDocument(cr, dirUri(ctx, subDir), "text/plain", name);
        }
        OutputStream os = null;
        try { os = cr.openOutputStream(target, "wa"); } catch (Throwable ignored) { }
        if (os == null) {
            String old = "";
            try (InputStream is = cr.openInputStream(target)) { old = streamToString(is); }
            catch (Throwable ignored) { }
            os = cr.openOutputStream(target, "wt");
            if (os == null) throw new IOException("openOutputStream 返回 null (wt)");
            os.write(old.getBytes(StandardCharsets.UTF_8));
        }
        try {
            os.write(text.getBytes(StandardCharsets.UTF_8));
            os.flush();
        } finally { os.close(); }
        return "SAF: GPSHP/" + subDir + "/" + name;
    }

    public static String readSafIn(Context ctx, String subDir, String name) throws IOException {
        Uri doc = findDocIn(ctx, subDir, name);
        if (doc == null) return null;
        try (InputStream is = ctx.getContentResolver().openInputStream(doc)) {
            return streamToString(is);
        }
    }

    public static String appendMediaStore(Context ctx, String subDir, String name, String text) throws IOException {
        ContentResolver cr = ctx.getContentResolver();
        String rel = Environment.DIRECTORY_DOWNLOADS + "/" + TrackStore.ROOT_DIR + "/" + subDir;
        try (Cursor c = cr.query(MediaStore.Downloads.EXTERNAL_CONTENT_URI,
                new String[]{MediaStore.Downloads._ID},
                MediaStore.Downloads.DISPLAY_NAME + "=? AND " + MediaStore.Downloads.RELATIVE_PATH + "=?",
                new String[]{name, rel + "/"}, null)) {
            if (c != null && c.moveToFirst()) {
                Uri u = downloadUri(c.getLong(0));
                OutputStream os = null;
                try { os = cr.openOutputStream(u, "wa"); } catch (Throwable ignored) { }
                if (os == null) {
                    // Android 10 部分机型不支持 "wa" 追加模式：读取原文后原样拼接再以 "wt" 写回
                    String old = "";
                    try (InputStream is = cr.openInputStream(u)) { old = streamToString(is); }
                    catch (Throwable ignored) { }
                    os = cr.openOutputStream(u, "wt");
                    if (os == null) throw new IOException("MediaStore openOutputStream 返回 null (wt)");
                    os.write(old.getBytes(StandardCharsets.UTF_8));
                }
                try {
                    os.write(text.getBytes(StandardCharsets.UTF_8));
                    os.flush();
                } finally { os.close(); }
                return rel + "/" + name;
            }
        }
        ContentValues values = new ContentValues();
        values.put(MediaStore.Downloads.DISPLAY_NAME, name);
        values.put(MediaStore.Downloads.MIME_TYPE, "text/plain");
        values.put(MediaStore.Downloads.RELATIVE_PATH, rel);
        Uri uri = cr.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values);
        if (uri == null) throw new IOException("MediaStore 插入失败");
        OutputStream os = cr.openOutputStream(uri, "wt");
        if (os == null) throw new IOException("MediaStore openOutputStream 返回 null (wt)");
        try {
            os.write(text.getBytes(StandardCharsets.UTF_8));
            os.flush();
        } finally { os.close(); }
        return rel + "/" + name;
    }

    public static String readMediaStoreIn(Context ctx, String subDir, String name) throws IOException {
        ContentResolver cr = ctx.getContentResolver();
        String rel = Environment.DIRECTORY_DOWNLOADS + "/" + TrackStore.ROOT_DIR + "/" + subDir + "/";
        try (Cursor c = cr.query(MediaStore.Downloads.EXTERNAL_CONTENT_URI,
                new String[]{MediaStore.Downloads._ID},
                MediaStore.Downloads.DISPLAY_NAME + "=? AND " + MediaStore.Downloads.RELATIVE_PATH + "=?",
                new String[]{name, rel}, null)) {
            if (c != null && c.moveToFirst()) {
                Uri uri = downloadUri(c.getLong(0));
                try (InputStream is = cr.openInputStream(uri)) {
                    return streamToString(is);
                }
            }
        }
        return null;
    }

    private static String streamToString(InputStream is) throws IOException {
        if (is == null) return "";
        ByteArrayOutputStream bo = new ByteArrayOutputStream();
        byte[] buf = new byte[8192];
        int n;
        while ((n = is.read(buf)) > 0) bo.write(buf, 0, n);
        return new String(bo.toByteArray(), StandardCharsets.UTF_8);
    }
}
