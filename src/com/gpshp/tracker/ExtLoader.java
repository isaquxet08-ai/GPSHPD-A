package com.gpshp.tracker;

import android.content.Context;

import dalvik.system.DexClassLoader;
import dalvik.system.DexFile;

import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.lang.reflect.Modifier;
import java.util.Enumeration;
import java.util.Locale;

/**
 * v1.9.11 扩展插件（DEX）加载器。
 *
 * 加载流程：
 *  1. 校验 {@link ExtApproval#isSystemReady}（5 层开关全开）
 *  2. 校验文件名 → 合法 id
 *  3. 读 .dex 字节 + 魔数校验 + 算 SHA-256 指纹
 *  4. 校验 {@link ExtGrant#isGranted}（授权 + 指纹一致）
 *  5. DexClassLoader 加载 .dex
 *  6. 扫描 dex 里所有类，找实现 {@link IGpshpExtension} 的非接口、非抽象类
 *  7. 实例化（无参 public 构造）
 *  8. 调 onLoad(host)，返回非 null 视为加载失败
 *
 * 安全：
 *  · host 不传 Context / 文件 / 网络；
 *  · optDir 用 ctx.getCodeCacheDir()/ext/，隔离优化产物；
 *  · 加载异常不把堆栈抛给插件，统一转成错误文案。
 *
 * 注意：DEX 可执行任意代码，门面只是最小暴露，不是绝对沙箱。
 */
public final class ExtLoader {
    private ExtLoader() {}

    /** .dex 文件大小上限（2 MB）。 */
    public static final int MAX_DEX_BYTES = 2 * 1024 * 1024;

    public static final class Result {
        /** 加载成功的插件实例（失败为 null）。 */
        public final IGpshpExtension extension;
        /** 失败原因（成功为 null）。 */
        public final String error;
        /** .dex 指纹（无论成败都返回，便于授权流程使用）。 */
        public final String sha256;

        Result(IGpshpExtension extension, String error, String sha256) {
            this.extension = extension;
            this.error = error;
            this.sha256 = sha256;
        }

        public boolean ok() {
            return extension != null;
        }
    }

    // ===================== 纯逻辑（可单测） =====================

    /** 文件名 → 合法 id（去 .dex，校验合法）。非法返回 null。 */
    public static String idFromFileName(String name) {
        if (name == null) return null;
        String n = name.trim().toLowerCase(Locale.US);
        if (!n.endsWith(".dex")) return null;
        String id = n.substring(0, n.length() - 4);
        return JsonPlugin.isValidId(id) ? id : null;
    }

    /** 校验 .dex 魔数（dex\n）。 */
    public static boolean hasDexMagic(byte[] buf) {
        if (buf == null || buf.length < 4) return false;
        return buf[0] == 'd' && buf[1] == 'e' && buf[2] == 'x' && buf[3] == '\n';
    }

    /** 读 .dex 字节并校验魔数。 */
    public static byte[] readDex(File f) throws IOException {
        if (f == null || !f.isFile()) throw new IOException("文件不存在");
        long len = f.length();
        if (len <= 0 || len > MAX_DEX_BYTES) {
            throw new IOException("文件大小非法（上限 " + (MAX_DEX_BYTES / 1024) + " KB）");
        }
        byte[] buf = new byte[(int) len];
        FileInputStream fis = new FileInputStream(f);
        try {
            int total = 0, n;
            while (total < buf.length && (n = fis.read(buf, total, buf.length - total)) > 0) {
                total += n;
            }
            if (total != buf.length) throw new IOException("读取不完整");
        } finally {
            fis.close();
        }
        if (!hasDexMagic(buf)) throw new IOException("不是有效的 .dex 文件（魔数不匹配）");
        return buf;
    }

    // ===================== Android 侧：加载 =====================

    /**
     * 加载扩展插件（从文件）。
     *
     * @param ctx     宿主上下文
     * @param dexFile .dex 文件（直接存储模式）
     * @param host    门面（不传 Context）
     * @return 加载结果（含指纹，便于授权流程）
     */
    public static Result load(Context ctx, File dexFile, GpshpHost host) {
        if (ctx == null) return fail("上下文为空");
        if (!ExtApproval.isSystemReady(ctx)) return fail("扩展功能未启用（需 5 层开关全开）");
        if (dexFile == null) return fail("文件为空");

        String id = idFromFileName(dexFile.getName());
        if (id == null) {
            return fail("文件名非法（需小写字母开头，a-z 0-9 _，.dex 结尾）");
        }

        byte[] bytes;
        try {
            bytes = readDex(dexFile);
        } catch (IOException e) {
            return new Result(null, e.getMessage(), "");
        }
        return loadBytes(ctx, bytes, id, host);
    }

    /**
     * v1.9.13 从字节加载扩展插件（SAF / MediaStore 模式下读到的 bytes）。
     * 内部写到 {@code codeCacheDir/ext/tmp_<id>.dex} 临时文件再用 DexClassLoader 加载。
     *
     * @param ctx    宿主上下文
     * @param bytes  .dex 字节（已校验魔数与大小）
     * @param id     插件 id（从文件名提取或调用方指定）
     * @param host   门面
     * @return 加载结果
     */
    public static Result loadBytes(Context ctx, byte[] bytes, String id, GpshpHost host) {
        if (ctx == null) return fail("上下文为空");
        if (!ExtApproval.isSystemReady(ctx)) return fail("扩展功能未启用（需 5 层开关全开）");
        if (bytes == null || bytes.length == 0) return fail("字节为空");
        if (id == null || !JsonPlugin.isValidId(id)) return fail("id 非法");
        if (!hasDexMagic(bytes)) return new Result(null, "不是有效的 .dex 文件（魔数不匹配）", "");
        if (bytes.length > MAX_DEX_BYTES) {
            return new Result(null, "文件过大（上限 " + (MAX_DEX_BYTES / 1024) + " KB）", "");
        }
        String sha = ExtGrant.fingerprint(bytes);
        if (sha.isEmpty()) return new Result(null, "指纹计算失败", "");
        if (!ExtGrant.isGranted(ctx, id, sha)) {
            return new Result(null, "未授权或 .dex 内容已变（需重新授权）", sha);
        }

        File optDir = new File(ctx.getCodeCacheDir(), "ext");
        if (!optDir.exists() && !optDir.mkdirs()) {
            return new Result(null, "无法创建优化目录", sha);
        }

        // 写临时文件供 DexClassLoader 加载（DexClassLoader 需要 File 路径）
        File tmp = new File(optDir, "tmp_" + id + ".dex");
        try {
            java.io.FileOutputStream fos = new java.io.FileOutputStream(tmp, false);
            try { fos.write(bytes); fos.flush(); }
            finally { fos.close(); }
        } catch (IOException e) {
            return new Result(null, "无法写入临时文件：" + e.getMessage(), sha);
        }

        DexClassLoader loader = null;
        Class<?> implClass = null;
        try {
            loader = new DexClassLoader(tmp.getAbsolutePath(),
                    optDir.getAbsolutePath(), null, ctx.getClassLoader());
            implClass = scanForExtension(loader, tmp);
        } catch (Throwable t) {
            return new Result(null, "加载异常：" + safeMsg(t), sha);
        }
        if (implClass == null) {
            return new Result(null, ".dex 中未找到 IGpshpExtension 实现类", sha);
        }

        IGpshpExtension ext;
        try {
            ext = (IGpshpExtension) implClass.newInstance();
        } catch (Throwable t) {
            return new Result(null, "无法实例化（需无参 public 构造）：" + safeMsg(t), sha);
        }

        try {
            String err = ext.onLoad(host);
            if (err != null) {
                try { ext.onUnload(); } catch (Throwable ignored) { }
                return new Result(null, "插件 onLoad 失败：" + err, sha);
            }
        } catch (Throwable t) {
            return new Result(null, "插件 onLoad 异常：" + safeMsg(t), sha);
        }

        RawLogger.write(ctx, "EVENT", "EXT_LOAD|id=" + id + "|fp=" + PluginTrust.shortSig(sha));
        return new Result(ext, null, sha);
    }

    /** 卸载插件：调 onUnload 后丢弃引用。 */
    public static void unload(Context ctx, String id, IGpshpExtension ext) {
        if (ext == null) return;
        try {
            ext.onUnload();
        } catch (Throwable ignored) { }
        if (ctx != null && id != null) {
            RawLogger.write(ctx, "EVENT", "EXT_UNLOAD|id=" + id);
        }
    }

    /** 扫描 dex 里所有类，找实现 IGpshpExtension 的非接口、非抽象类。 */
    private static Class<?> scanForExtension(DexClassLoader loader, File dexFile) {
        DexFile dex = null;
        try {
            dex = DexFile.loadDex(dexFile.getAbsolutePath(), null, 0);
            Enumeration<String> entries = dex.entries();
            Class<?> found = null;
            while (entries.hasMoreElements()) {
                String name = entries.nextElement();
                try {
                    Class<?> c = loader.loadClass(name);
                    if (c == null) continue;
                    if (c.isInterface()) continue;
                    if (Modifier.isAbstract(c.getModifiers())) continue;
                    if (IGpshpExtension.class.isAssignableFrom(c)) {
                        if (found == null) {
                            found = c;
                        }
                        // 多个实现：取第一个，忽略其余（避免歧义）
                    }
                } catch (Throwable ignored) { }
            }
            return found;
        } catch (Throwable t) {
            return null;
        } finally {
            if (dex != null) {
                try { dex.close(); } catch (Throwable ignored) { }
            }
        }
    }

    private static String safeMsg(Throwable t) {
        String m = t.getMessage();
        return m == null ? t.getClass().getSimpleName() : m;
    }

    private static Result fail(String error) {
        return new Result(null, error, "");
    }
}
