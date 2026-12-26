package com.gpshp.tracker;

import android.content.Context;
import android.content.SharedPreferences;

import java.util.Locale;

/**
 * v1.9.11 扩展插件（DEX）授权记录与指纹绑定。
 *
 * 授权模型：
 *  · 扩展插件按「文件名 id + .dex 字节 SHA-256」绑定；
 *  · 用户逐插件批准后，存 grant_ext_<id> = "1|<ts>|<sha256>"；
 *  · .dex 内容改了指纹变，原授权自动失效，需重新确认；
 *  · 授权只是「允许加载运行」，插件内部 onCommand 的具体行为不受细粒度管控
 *    （DEX 可执行任意代码，门面只是最小暴露，风险由安装者承担）。
 *
 * 元数据（meta_ext_<id> = id|name|version）由插件 onLoad 时通过 host.register 自报，
 * 仅供列表显示，不作为信任依据。
 */
public final class ExtGrant {
    private ExtGrant() {}

    /** 扩展插件授权独立偏好文件，不随备份导出。 */
    public static final String PREF_NAME = "gpshp_ext_plugins";
    public static final String GRANT_PREFIX = "grant_ext_";
    public static final String META_PREFIX = "meta_ext_";

    /** 解析后的授权记录。 */
    public static final class Grant {
        public final long grantedAtMs;
        public final String sha256;

        Grant(long grantedAtMs, String sha256) {
            this.grantedAtMs = grantedAtMs;
            this.sha256 = sha256;
        }
    }

    // ===================== 纯逻辑（可单测） =====================

    public static String encodeGrant(long ts, String sha256) {
        return "1|" + ts + "|" + (sha256 == null ? "" : sha256);
    }

    /** 解析授权记录；格式或取值非法返回 null。 */
    public static Grant parseGrant(String raw) {
        if (raw == null) return null;
        String[] parts = raw.split("\\|", -1);
        if (parts.length != 3) return null;
        if (!"1".equals(parts[0])) return null;
        long ts;
        try {
            ts = Long.parseLong(parts[1]);
        } catch (NumberFormatException e) {
            return null;
        }
        if (ts <= 0L) return null;
        if (!PluginTrust.isValidSigHex(parts[2])) return null;
        return new Grant(ts, parts[2].toLowerCase(Locale.US));
    }

    /** 授权是否仍有效：指纹一致。 */
    public static boolean grantUsable(Grant g, String currentSha256) {
        if (g == null || currentSha256 == null || currentSha256.isEmpty()) return false;
        return g.sha256.equalsIgnoreCase(currentSha256);
    }

    /** .dex 字节 SHA-256 指纹。 */
    public static String fingerprint(byte[] dexBytes) {
        if (dexBytes == null || dexBytes.length == 0) return "";
        return PluginTrust.sha256Hex(dexBytes);
    }

    // ===================== Android 侧 =====================

    private static SharedPreferences prefs(Context ctx) {
        return ctx.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE);
    }

    public static Grant grantFor(Context ctx, String id) {
        if (ctx == null || id == null || !JsonPlugin.isValidId(id)) return null;
        return parseGrant(prefs(ctx).getString(GRANT_PREFIX + id, null));
    }

    /** 当前是否已授权该插件加载运行（5 层开关 + 指纹一致）。 */
    public static boolean isGranted(Context ctx, String id, String currentSha256) {
        if (ctx == null || id == null) return false;
        if (!ExtApproval.isSystemReady(ctx)) return false;
        return grantUsable(grantFor(ctx, id), currentSha256);
    }

    /** 授权一个扩展插件（绑定当前 .dex 指纹）。 */
    public static boolean authorize(Context ctx, String id, String sha256) {
        if (ctx == null || id == null || !JsonPlugin.isValidId(id)) return false;
        if (!ExtApproval.isSystemReady(ctx)) return false;
        if (!PluginTrust.isValidSigHex(sha256)) return false;
        boolean ok = prefs(ctx).edit().putString(GRANT_PREFIX + id,
                encodeGrant(System.currentTimeMillis(), sha256)).commit();
        if (ok) RawLogger.write(ctx, "EVENT", "EXT_GRANT|id=" + id + "|fp=" + PluginTrust.shortSig(sha256));
        return ok;
    }

    /** 撤销授权并清元数据。 */
    public static boolean revoke(Context ctx, String id) {
        if (ctx == null || id == null) return false;
        boolean ok = prefs(ctx).edit()
                .remove(GRANT_PREFIX + id)
                .remove(META_PREFIX + id)
                .commit();
        if (ok) RawLogger.write(ctx, "EVENT", "EXT_REVOKE|id=" + id);
        return ok;
    }

    /** 保存插件自报元数据（id|name|version）。 */
    public static boolean saveMeta(Context ctx, String id, String name, String version) {
        if (ctx == null || id == null || !JsonPlugin.isValidId(id)) return false;
        String n = name == null ? "" : name;
        String v = version == null || version.isEmpty() ? "1.0" : version;
        return prefs(ctx).edit().putString(META_PREFIX + id, id + "|" + n + "|" + v).commit();
    }

    /** 读取自报元数据；无返回 null。 */
    public static String[] metaFor(Context ctx, String id) {
        if (ctx == null || id == null) return null;
        String raw = prefs(ctx).getString(META_PREFIX + id, null);
        if (raw == null) return null;
        String[] parts = raw.split("\\|", -1);
        if (parts.length < 3) return null;
        return parts;
    }
}
