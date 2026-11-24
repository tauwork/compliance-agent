package com.pcmvp.llm;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.Base64;

/**
 * 模型 API Key 的对称加解密（JDK 自带 JCE，不引第三方库）。
 * 算法：AES/GCM/NoPadding，256 位密钥，12 字节随机 IV，128 位 tag。
 * 存库格式：v1:base64(iv):base64(ciphertext)
 * 主密钥：APP_SECRET_KEY 环境变量 → -Dapp.llm.secret-key → 内置开发密钥（启动打 WARN）。
 */
public final class KeyCipher {

    private static final Logger log = LoggerFactory.getLogger(KeyCipher.class);

    private static final String PREFIX = "v1:";
    private static final String DEV_SECRET = "pcm-local-dev-secret";
    private static final int IV_LEN = 12;
    private static final int TAG_BITS = 128;

    private static final SecretKeySpec KEY = deriveKey();

    private KeyCipher() {}

    /** 空实现，仅用于在应用启动时触发静态初始化，让「未配置主密钥」的告警尽早出现在启动日志里 */
    public static void ensureReady() {
        // 静态块已在本类首次加载时完成密钥派生
    }

    /** 任何长度字符串 → SHA-256 → 32 字节 AES 密钥 */
    private static SecretKeySpec deriveKey() {
        String secret = System.getenv("APP_SECRET_KEY");
        if (secret == null || secret.isBlank()) {
            secret = System.getProperty("app.llm.secret-key");
        }
        if (secret == null || secret.isBlank()) {
            secret = DEV_SECRET;
            log.warn("未配置 APP_SECRET_KEY，模型 API Key 使用内置开发密钥加密；生产环境请务必设置环境变量");
        }
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(secret.getBytes(StandardCharsets.UTF_8));
            return new SecretKeySpec(digest, "AES");
        } catch (Exception e) {
            throw new IllegalStateException("主密钥派生失败", e);
        }
    }

    /** 加密；null/空串原样返回 null */
    public static String encrypt(String plain) {
        if (plain == null || plain.isBlank()) return null;
        try {
            byte[] iv = new byte[IV_LEN];
            new SecureRandom().nextBytes(iv);
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.ENCRYPT_MODE, KEY, new GCMParameterSpec(TAG_BITS, iv));
            byte[] data = cipher.doFinal(plain.getBytes(StandardCharsets.UTF_8));
            Base64.Encoder b64 = Base64.getEncoder();
            return PREFIX + b64.encodeToString(iv) + ":" + b64.encodeToString(data);
        } catch (Exception e) {
            throw new IllegalStateException("密钥加密失败", e);
        }
    }

    /**
     * 解密；null/空返回 null。
     * 不以 v1: 开头的视为历史明文，原样返回（便于手工插数据不炸）。
     * 密文损坏或主密钥变更时抛 IllegalStateException，由调用方降级处理。
     */
    public static String decrypt(String stored) {
        if (stored == null || stored.isBlank()) return null;
        if (!stored.startsWith(PREFIX)) return stored;
        try {
            String[] parts = stored.split(":");
            if (parts.length != 3) throw new IllegalStateException("密文格式错误");
            Base64.Decoder b64 = Base64.getDecoder();
            byte[] iv = b64.decode(parts[1]);
            byte[] data = b64.decode(parts[2]);
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.DECRYPT_MODE, KEY, new GCMParameterSpec(TAG_BITS, iv));
            return new String(cipher.doFinal(data), StandardCharsets.UTF_8);
        } catch (Exception e) {
            throw new IllegalStateException("密钥解密失败（主密钥可能已变更）", e);
        }
    }

    /** 脱敏展示：前 3 位 + **** + 后 4 位；过短的只显示 **** */
    public static String maskKey(String plain) {
        if (plain == null || plain.isBlank()) return "";
        if (plain.length() <= 8) return "****";
        return plain.substring(0, 3) + "****" + plain.substring(plain.length() - 4);
    }
}
