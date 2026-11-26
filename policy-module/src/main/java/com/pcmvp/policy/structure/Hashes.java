package com.pcmvp.policy.structure;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;

/** 结构层共用的小工具：内容哈希。 */
public final class Hashes {

    private Hashes() {
    }

    /** SHA-256 十六进制；空内容返回 null，便于区分“没有内容”和“哈希为空串”。 */
    public static String sha256(String text) {
        if (text == null || text.isEmpty()) {
            return null;
        }
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            byte[] digest = md.digest(text.getBytes(StandardCharsets.UTF_8));
            StringBuilder hex = new StringBuilder(digest.length * 2);
            for (byte b : digest) {
                hex.append(Character.forDigit((b >> 4) & 0xF, 16))
                        .append(Character.forDigit(b & 0xF, 16));
            }
            return hex.toString();
        } catch (Exception e) {
            throw new IllegalStateException("计算内容哈希失败", e);
        }
    }
}
