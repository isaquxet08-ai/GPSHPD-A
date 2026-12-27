package com.gpshp.tracker;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import javax.crypto.Cipher;
import javax.crypto.spec.IvParameterSpec;
import javax.crypto.spec.SecretKeySpec;

/**
 * v1.9.13 轨迹加密：用户密码 → AES-128-CBC 加密 .data 内容。
 *
 * 设计：
 *  · 纯 Java {@code Cipher}，不引第三方库；
 *  · 密码 → SHA-256 取前 16 字节作为 AES-128 密钥（本版不做 PBKDF2 加盐迭代，保持体积小）；
 *  · 密文格式：Base64( IV(16) + ciphertext )，方便作为文本文件存储（.edata）；
 *  · 解密失败（密码错 / 数据损坏）返回 null，不抛异常给调用方；
 *  · 密码只存在本机偏好，不联网、不上传、不写入日志。
 *
 * 安全说明：
 *  · SHA-256 截 16 字节不是标准 KDF，抗暴力破解弱于 PBKDF2；但轨迹文件本地存储、
 *    攻击者需先拿到文件，风险可接受；后续可升级 PBKDF2；
 *  · CBC + 随机 IV，相同明文每次加密密文不同；
 *  · 不做完整性校验（无 HMAC），篡改检测留待后续。
 */
public final class TrackCipher {
    private TrackCipher() {}

    private static final String ALGO = "AES/CBC/PKCS5Padding";
    private static final int IV_LEN = 16;
    private static final String MAGIC = "GPENC1|";

    /** 密码 → 16 字节 AES 密钥（SHA-256 前 16 字节）。失败返回 null。 */
    public static byte[] deriveKey(String password) {
        if (password == null || password.isEmpty()) return null;
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            byte[] hash = md.digest(password.getBytes(StandardCharsets.UTF_8));
            byte[] key = new byte[16];
            System.arraycopy(hash, 0, key, 0, 16);
            return key;
        } catch (Throwable t) {
            return null;
        }
    }

    /**
     * 加密明文 → {@code GPENC1|base64(IV + ciphertext)}。
     * 带魔数前缀，便于区分加密 / 未加密文件。失败返回 null。
     */
    public static String encrypt(String plaintext, String password) {
        if (plaintext == null || password == null || password.isEmpty()) return null;
        try {
            byte[] key = deriveKey(password);
            if (key == null) return null;
            byte[] iv = new byte[IV_LEN];
            new SecureRandom().nextBytes(iv);
            Cipher c = Cipher.getInstance(ALGO);
            c.init(Cipher.ENCRYPT_MODE, new SecretKeySpec(key, "AES"), new IvParameterSpec(iv));
            byte[] ct = c.doFinal(plaintext.getBytes(StandardCharsets.UTF_8));
            byte[] out = new byte[iv.length + ct.length];
            System.arraycopy(iv, 0, out, 0, iv.length);
            System.arraycopy(ct, 0, out, iv.length, ct.length);
            return MAGIC + android.util.Base64.encodeToString(out, android.util.Base64.NO_WRAP);
        } catch (Throwable t) {
            return null;
        }
    }

    /**
     * 解密 {@code GPENC1|base64(IV + ciphertext)} → 明文。
     * 输入不带魔数或解密失败返回 null。
     */
    public static String decrypt(String input, String password) {
        if (input == null || password == null || password.isEmpty()) return null;
        String b64 = input;
        if (input.startsWith(MAGIC)) b64 = input.substring(MAGIC.length());
        try {
            byte[] key = deriveKey(password);
            if (key == null) return null;
            byte[] all = android.util.Base64.decode(b64, android.util.Base64.NO_WRAP);
            if (all == null || all.length < IV_LEN + 16) return null; // 至少 1 block 密文
            byte[] iv = new byte[IV_LEN];
            byte[] ct = new byte[all.length - IV_LEN];
            System.arraycopy(all, 0, iv, 0, IV_LEN);
            System.arraycopy(all, IV_LEN, ct, 0, ct.length);
            Cipher c = Cipher.getInstance(ALGO);
            c.init(Cipher.DECRYPT_MODE, new SecretKeySpec(key, "AES"), new IvParameterSpec(iv));
            byte[] pt = c.doFinal(ct);
            return new String(pt, StandardCharsets.UTF_8);
        } catch (Throwable t) {
            return null;
        }
    }

    /** 判断内容是否为加密格式（带 GPENC1 魔数前缀）。 */
    public static boolean isEncrypted(String content) {
        return content != null && content.startsWith(MAGIC);
    }

    /** 校验密码是否能解密给定密文（不返回明文，只验 true/false）。 */
    public static boolean verify(String input, String password) {
        return decrypt(input, password) != null;
    }

    /** 密码强度粗略判定：≥6 字符且含字母+数字返回 true。 */
    public static boolean isPasswordAcceptable(String password) {
        if (password == null || password.length() < 6) return false;
        boolean hasLetter = false, hasDigit = false;
        for (int i = 0; i < password.length(); i++) {
            char c = password.charAt(i);
            if ((c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z')) hasLetter = true;
            else if (c >= '0' && c <= '9') hasDigit = true;
        }
        return hasLetter && hasDigit;
    }
}
