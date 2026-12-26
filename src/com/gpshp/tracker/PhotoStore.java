package com.gpshp.tracker;

import android.content.ContentResolver;
import android.content.ContentUris;
import android.content.ContentValues;
import android.content.Context;
import android.content.Intent;
import android.database.Cursor;
import android.net.Uri;
import android.os.Build;
import android.os.Environment;
import android.provider.MediaStore;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.OutputStream;

/**
 * 红线活动图 PNG 专用存储：公共存储下独立的 CAMM PhotoAddress 文件夹。
 * Android 7-10 直接写 /storage/emulated/0/CAMM PhotoAddress/；
 * Android 11+ 无直接存储权限时写 Pictures/CAMM PhotoAddress/（相册可见），同名覆盖不堆积。
 */
public class PhotoStore {
    public static final String FOLDER = "CAMM PhotoAddress";
    /** 最近一次保存的活动图可分享 Uri（MediaStore 图片 Uri；直接存储分支不可用时为 null）。 */
    public static volatile Uri lastSavedUri = null;

    public static File directDir() {
        return new File(Environment.getExternalStorageDirectory(), FOLDER);
    }

    private static File picturesDir() {
        return new File(Environment.getExternalStorageDirectory(),
                Environment.DIRECTORY_PICTURES + "/" + FOLDER);
    }

    /** 活动图目录统计：返回 [文件数, 字节数]（仅统计可列出的目录）。 */
    public static long[] photoStats(Context ctx) {
        long count = 0, bytes = 0;
        File[] dirs = hasDirectAccess(ctx)
                ? new File[]{directDir()}
                : (Build.VERSION.SDK_INT >= 29 ? new File[]{picturesDir()} : new File[]{directDir()});
        for (File dir : dirs) {
            if (dir != null && dir.isDirectory()) {
                File[] files = dir.listFiles();
                if (files != null) {
                    for (File f : files) {
                        if (f.isFile() && f.getName().toLowerCase().endsWith(".png")) {
                            count++;
                            bytes += f.length();
                        }
                    }
                }
            }
        }
        return new long[]{count, bytes};
    }

    /**
     * 清理超过 keepDays 天的旧活动图 PNG（保留最近与当天）。
     * 返回删除个数；目录不可列时返回 -1。
     */
    public static int cleanOldPhotos(Context ctx, int keepDays) {
        if (keepDays < 1) keepDays = 7;
        long cutoff = System.currentTimeMillis() - keepDays * 86400000L;
        File[] dirs = hasDirectAccess(ctx)
                ? new File[]{directDir()}
                : (Build.VERSION.SDK_INT >= 29 ? new File[]{picturesDir()} : new File[]{directDir()});
        int deleted = 0;
        boolean listable = false;
        for (File dir : dirs) {
            if (dir == null || !dir.isDirectory()) continue;
            listable = true;
            File[] files = dir.listFiles();
            if (files == null) continue;
            for (File f : files) {
                if (!f.isFile() || !f.getName().toLowerCase().endsWith(".png")) continue;
                if (f.lastModified() > 0 && f.lastModified() < cutoff) {
                    if (f.delete()) {
                        deleted++;
                        try {
                            if (Build.VERSION.SDK_INT >= 29) {
                                ctx.getContentResolver().delete(MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
                                        MediaStore.Images.Media.DATA + "=?", new String[]{f.getAbsolutePath()});
                            }
                        } catch (Throwable ignored) { }
                    }
                }
            }
        }
        return listable ? deleted : -1;
    }

    private static boolean hasDirectAccess(Context ctx) {
        return TrackStore.hasDirectAccess(ctx);
    }

    /** 通过 MediaStore 写入 Pictures/CAMM PhotoAddress 并返回 content Uri（用于分享）。 */
    private static Uri saveViaMediaStore(Context ctx, String name, byte[] bytes) throws IOException {
        if (Build.VERSION.SDK_INT < 29) return null;
        ContentResolver cr = ctx.getContentResolver();
        String rel = Environment.DIRECTORY_PICTURES + "/" + FOLDER;
        Uri uri = null;
        try (Cursor c = cr.query(MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
                new String[]{MediaStore.Images.Media._ID},
                MediaStore.Images.Media.DISPLAY_NAME + "=? AND " + MediaStore.Images.Media.RELATIVE_PATH + "=?",
                new String[]{name, rel + "/"}, null)) {
            if (c != null && c.moveToFirst()) {
                uri = ContentUris.withAppendedId(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, c.getLong(0));
            }
        } catch (Exception ignored) { }
        if (uri == null) {
            ContentValues v = new ContentValues();
            v.put(MediaStore.Images.Media.DISPLAY_NAME, name);
            v.put(MediaStore.Images.Media.MIME_TYPE, "image/png");
            v.put(MediaStore.Images.Media.RELATIVE_PATH, rel);
            uri = cr.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, v);
            if (uri == null) throw new IOException("MediaStore 插入图片失败");
        }
        OutputStream os = cr.openOutputStream(uri, "wt");
        if (os == null) throw new IOException("MediaStore 打开图片输出流失败");
        try { os.write(bytes); os.flush(); } finally { os.close(); }
        return uri;
    }

    public static String description(Context ctx) {
        if (TrackStore.hasDirectAccess(ctx)) return directDir().getAbsolutePath();
        if (Build.VERSION.SDK_INT >= 29) {
            return new File(Environment.getExternalStorageDirectory(),
                    Environment.DIRECTORY_PICTURES + "/" + FOLDER).getAbsolutePath();
        }
        return directDir().getAbsolutePath();
    }

    public static String savePng(Context ctx, String name, byte[] bytes) throws IOException {
        lastSavedUri = null;
        if (TrackStore.hasDirectAccess(ctx)) {
            File dir = directDir();
            if (!dir.exists() && !dir.mkdirs()) throw new IOException("无法创建目录 " + dir);
            File f = new File(dir, name);
            FileOutputStream fos = new FileOutputStream(f, false);
            try { fos.write(bytes); fos.flush(); } finally { fos.close(); }
            try {
                android.media.MediaScannerConnection.scanFile(ctx,
                        new String[]{f.getAbsolutePath()}, new String[]{"image/png"}, null);
            } catch (Throwable ignored) { }
            // 额外写一份到 MediaStore（Pictures/CAMM PhotoAddress）仅用于系统分享 Uri
            try { lastSavedUri = saveViaMediaStore(ctx, name, bytes); } catch (Throwable ignored) { }
            return f.getAbsolutePath();
        }
        if (Build.VERSION.SDK_INT >= 29) {
            Uri uri = saveViaMediaStore(ctx, name, bytes);
            lastSavedUri = uri;
            return picturesDir().getAbsolutePath() + "/" + name;
        }
        throw new IOException("无存储权限，无法导出活动图");
    }

    /** 通过系统分享面板分享已导出的活动图（需要 lastSavedUri 非空）。 */
    public static boolean shareLast(Context ctx) {
        return shareLast(ctx, null);
    }

    /** v1.9.0 分享活动图并附带文字摘要（extraText 为空时只分享图片）。 */
    public static boolean shareLast(Context ctx, String extraText) {
        Uri uri = lastSavedUri;
        if (uri == null) return false;
        try {
            Intent share = new Intent(Intent.ACTION_SEND);
            share.setType("image/png");
            share.putExtra(Intent.EXTRA_STREAM, uri);
            if (extraText != null && extraText.length() > 0) {
                share.putExtra(Intent.EXTRA_TEXT, extraText);
            }
            share.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
            ctx.startActivity(Intent.createChooser(share, "分享活动图"));
            return true;
        } catch (Throwable t) { return false; }
    }
}
