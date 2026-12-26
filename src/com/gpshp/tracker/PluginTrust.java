package com.gpshp.tracker;

import android.content.Context;
import android.content.SharedPreferences;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.content.pm.Signature;
import android.content.pm.SigningInfo;
import android.os.Build;

import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * v1.9.3 插件信任存储：用户授权记录 + 签名固定（信用模型）。
 *
 * 信用规则：
 *  · 每个插件按「包名 + 签名证书 SHA-256」绑定，换签名（重打包 / 非官方更新）自动失效；
 *  · 授权必须由用户在应用内明确操作，能力按位最小化（状态摘要 / 记录控制），可随时撤销；
 *  · 插件系统关闭时 API 整体不可用（组件禁用 + 每次调用再校验），授权名单保留但无法使用；
 *  · 所有校验都在网关服务每次调用时重新执行，不依赖绑定时的缓存。
 */
public final class PluginTrust {
    private PluginTrust() {}

    /** 插件授权独立偏好文件，不随普通设置导出 / 备份。 */
    public static final String TRUST_PREF = "gpshp_plugins";
    public static final String KEY_PREFIX = "grant_";
    /** 插件系统开关（位于 gpshp_state，与实验性功能总开关配合）。默认关闭。 */
    public static final String PREF_ENABLED = "plugin_enabled";

    /** 解析后的授权记录。 */
    public static final class Grant {
        public final int caps;
        public final long grantedAtMs;
        public final String sigSha256;

        Grant(int caps, long grantedAtMs, String sigSha256) {
            this.caps = caps;
            this.grantedAtMs = grantedAtMs;
            this.sigSha256 = sigSha256;
        }
    }

    // ===================== 纯逻辑（可单测） =====================

    public static String encodeGrant(int caps, long grantedAtMs, String sigSha256) {
        return PluginApi.sanitizeCaps(caps) + "|" + grantedAtMs + "|" + (sigSha256 == null ? "" : sigSha256);
    }

    /** 解析授权记录；格式或取值非法返回 null。 */
    public static Grant parseGrant(String raw) {
        if (raw == null) return null;
        String[] parts = raw.split("\\|", -1);
        if (parts.length != 3) return null;
        int caps;
        long ts;
        try {
            caps = Integer.parseInt(parts[0]);
            ts = Long.parseLong(parts[1]);
        } catch (NumberFormatException e) {
            return null;
        }
        if (caps < 0 || caps > PluginApi.CAP_ALL) return null;
        if (ts <= 0L) return null;
        String sig = parts[2];
        if (!isValidSigHex(sig)) return null;
        return new Grant(caps, ts, sig.toLowerCase(Locale.US));
    }

    public static boolean isValidSigHex(String s) {
        if (s == null || s.length() != 64) return false;
        for (int i = 0; i < 64; i++) {
            char ch = s.charAt(i);
            boolean ok = (ch >= '0' && ch <= '9') || (ch >= 'a' && ch <= 'f') || (ch >= 'A' && ch <= 'F');
            if (!ok) return false;
        }
        return true;
    }

    /** 授权记录是否仍然有效（签名一致且至少有一项能力）。 */
    public static boolean grantUsable(Grant g, String currentSig) {
        if (g == null || currentSig == null) return false;
        if (g.caps == 0) return false;
        return g.sigSha256.equalsIgnoreCase(currentSig);
    }

    /** 授权是否覆盖所需能力。 */
    public static boolean grantCovers(Grant g, String currentSig, int needCap) {
        if (!grantUsable(g, currentSig)) return false;
        int need = PluginApi.sanitizeCaps(needCap);
        if (need == 0) return false;
        return (g.caps & need) == need;
    }

    public static String sha256Hex(byte[] data) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            byte[] out = md.digest(data);
            StringBuilder sb = new StringBuilder(64);
            for (byte b : out) {
                sb.append(String.format(Locale.US, "%02x", b & 0xFF));
            }
            return sb.toString();
        } catch (Throwable t) {
            return "";
        }
    }

    /** 证书指纹前 16 位（界面展示用，不可逆）。 */
    public static String shortSig(String sigSha256) {
        if (sigSha256 == null) return "";
        String s = sigSha256.toLowerCase(Locale.US);
        return s.length() > 16 ? s.substring(0, 16) : s;
    }

    // ===================== Android 侧操作 =====================

    private static SharedPreferences trustPref(Context ctx) {
        return ctx.getSharedPreferences(TRUST_PREF, Context.MODE_PRIVATE);
    }

    /** 读取当前包名的签名证书 SHA-256；失败返回空串。 */
    public static String signingSha256(Context ctx, String pkg) {
        if (ctx == null || pkg == null) return "";
        PackageManager pm = ctx.getPackageManager();
        try {
            if (Build.VERSION.SDK_INT >= 28) {
                PackageInfo pi = pm.getPackageInfo(pkg, PackageManager.GET_SIGNING_CERTIFICATES);
                SigningInfo si = pi.signingInfo;
                Signature[] sigs = null;
                if (si != null) {
                    sigs = si.hasMultipleSigners() ? si.getApkContentsSigners()
                            : si.getSigningCertificateHistory();
                }
                if (sigs != null && sigs.length > 0) return sha256Hex(sigs[0].toByteArray());
            } else {
                PackageInfo pi = pm.getPackageInfo(pkg, PackageManager.GET_SIGNATURES);
                if (pi.signatures != null && pi.signatures.length > 0) {
                    return sha256Hex(pi.signatures[0].toByteArray());
                }
            }
        } catch (Throwable ignored) { }
        return "";
    }

    /** 调用方 UID → 包名；无法解析返回 null。 */
    public static String callerPackage(Context ctx, int uid) {
        if (ctx == null) return null;
        try {
            String[] pkgs = ctx.getPackageManager().getPackagesForUid(uid);
            if (pkgs != null && pkgs.length > 0 && PluginApi.isValidPackageName(pkgs[0])) return pkgs[0];
        } catch (Throwable ignored) { }
        return null;
    }

    public static Grant grantFor(Context ctx, String pkg) {
        if (ctx == null || !PluginApi.isValidPackageName(pkg)) return null;
        String raw = trustPref(ctx).getString(KEY_PREFIX + pkg, null);
        return parseGrant(raw);
    }

    public static boolean authorize(Context ctx, String pkg, String sig, int caps) {
        if (ctx == null || !PluginApi.isValidPackageName(pkg) || !isValidSigHex(sig)) return false;
        int c = PluginApi.sanitizeCaps(caps);
        if (c == 0) return false;
        trustPref(ctx).edit().putString(KEY_PREFIX + pkg,
                encodeGrant(c, System.currentTimeMillis(), sig)).apply();
        RawLogger.write(ctx, "EVENT", "PLUGIN_AUTH|pkg=" + pkg + "|caps=" + c);
        return true;
    }

    public static void revoke(Context ctx, String pkg) {
        if (ctx == null || pkg == null) return;
        trustPref(ctx).edit().remove(KEY_PREFIX + pkg).apply();
        RawLogger.write(ctx, "EVENT", "PLUGIN_REVOKE|pkg=" + pkg);
    }

    public static void revokeAll(Context ctx) {
        if (ctx == null) return;
        SharedPreferences.Editor ed = trustPref(ctx).edit();
        for (Map.Entry<String, ?> e : trustPref(ctx).getAll().entrySet()) {
            if (e.getKey() != null && e.getKey().startsWith(KEY_PREFIX)) ed.remove(e.getKey());
        }
        ed.apply();
        RawLogger.write(ctx, "EVENT", "PLUGIN_REVOKE_ALL");
    }

    public static List<String> authorizedPackages(Context ctx) {
        List<String> out = new ArrayList<>();
        if (ctx == null) return out;
        for (Map.Entry<String, ?> e : trustPref(ctx).getAll().entrySet()) {
            String key = e.getKey();
            if (key == null || !key.startsWith(KEY_PREFIX)) continue;
            String pkg = key.substring(KEY_PREFIX.length());
            if (PluginApi.isValidPackageName(pkg) && parseGrant(e.getValue() instanceof String ? (String) e.getValue() : null) != null) {
                out.add(pkg);
            }
        }
        return out;
    }

    public static int count(Context ctx) {
        return authorizedPackages(ctx).size();
    }

    /** 网关调用校验：调用方必须不是自己、签名与授权记录一致，且覆盖所需能力。 */
    public static boolean isAuthorizedCaller(Context ctx, String pkg, String currentSig, int needCap) {
        if (ctx == null || pkg == null || currentSig == null || currentSig.isEmpty()) return false;
        try {
            if (pkg.equals(ctx.getPackageName())) return false;
        } catch (Throwable ignored) { }
        return grantCovers(grantFor(ctx, pkg), currentSig, needCap);
    }

    // ===================== 开关 =====================

    public static boolean isPrefEnabled(Context ctx) {
        if (ctx == null) return false;
        return ctx.getSharedPreferences(Experimental.PREF_NAME, Context.MODE_PRIVATE)
                .getBoolean(PREF_ENABLED, false);
    }

    /** 插件系统是否真正生效：实验性功能总开关打开 且 插件系统开关打开。 */
    public static boolean isSystemEnabled(Context ctx) {
        if (ctx == null) return false;
        return Experimental.masterEnabled(ctx) && isPrefEnabled(ctx);
    }

    /** 写入插件系统开关并同步网关组件启用状态；关闭时立即让已绑定插件的后续调用失效。 */
    public static void setEnabled(Context ctx, boolean on) {
        if (ctx == null) return;
        boolean allowed = on && Experimental.masterEnabled(ctx);
        ctx.getSharedPreferences(Experimental.PREF_NAME, Context.MODE_PRIVATE)
                .edit().putBoolean(PREF_ENABLED, allowed).apply();
        PluginGatewayService.setComponentEnabled(ctx, allowed);
        RawLogger.write(ctx, "EVENT", "PLUGIN_SYSTEM|enabled=" + allowed);
    }

    /** 应用启动 / 总开关变化时同步：总开关关闭则强制关闭插件系统并禁用网关组件。 */
    public static void syncState(Context ctx) {
        if (ctx == null) return;
        boolean on = isSystemEnabled(ctx);
        if (!Experimental.masterEnabled(ctx) && isPrefEnabled(ctx)) {
            ctx.getSharedPreferences(Experimental.PREF_NAME, Context.MODE_PRIVATE)
                    .edit().putBoolean(PREF_ENABLED, false).apply();
        }
        PluginGatewayService.setComponentEnabled(ctx, on);
    }
}
