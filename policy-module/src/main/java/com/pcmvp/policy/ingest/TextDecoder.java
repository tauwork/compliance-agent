package com.pcmvp.policy.ingest;

import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.Charset;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;

/**
 * 文本编码探测。中文政策文件大量是 GBK/GB18030，直接按 UTF-8 读会得到乱码。
 * <p>不引第三方探测库：先看 BOM，再依次尝试严格 UTF-8、严格 GB18030，全失败才用替换模式兜底并标记不确定。
 * 顺序不能反——GB18030 对多数字节序列都能解码成功，先试它会把 UTF-8 文本读坏。
 */
public final class TextDecoder {

    private TextDecoder() {
    }

    public record Decoded(String text, String charset, boolean certain) {
    }

    public static Decoded decode(byte[] bytes) {
        if (bytes == null || bytes.length == 0) {
            return new Decoded("", "UTF-8", true);
        }
        if (startsWith(bytes, 0xEF, 0xBB, 0xBF)) {
            return new Decoded(new String(bytes, 3, bytes.length - 3, StandardCharsets.UTF_8), "UTF-8", true);
        }
        if (startsWith(bytes, 0xFF, 0xFE)) {
            return new Decoded(new String(bytes, 2, bytes.length - 2, StandardCharsets.UTF_16LE), "UTF-16LE", true);
        }
        if (startsWith(bytes, 0xFE, 0xFF)) {
            return new Decoded(new String(bytes, 2, bytes.length - 2, StandardCharsets.UTF_16BE), "UTF-16BE", true);
        }
        String utf8 = strict(bytes, StandardCharsets.UTF_8);
        if (utf8 != null && utf8.indexOf('\u0000') < 0) {
            return new Decoded(utf8, "UTF-8", true);
        }
        String gb = strict(bytes, Charset.forName("GB18030"));
        if (gb != null && gb.indexOf('\u0000') < 0) {
            return new Decoded(gb, "GB18030", true);
        }
        return new Decoded(new String(bytes, StandardCharsets.UTF_8), "UTF-8(替换)", false);
    }

    private static String strict(byte[] bytes, Charset charset) {
        try {
            return charset.newDecoder()
                    .onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT)
                    .decode(ByteBuffer.wrap(bytes))
                    .toString();
        } catch (CharacterCodingException e) {
            return null;
        }
    }

    private static boolean startsWith(byte[] bytes, int... prefix) {
        if (bytes.length < prefix.length) {
            return false;
        }
        for (int i = 0; i < prefix.length; i++) {
            if ((bytes[i] & 0xFF) != prefix[i]) {
                return false;
            }
        }
        return true;
    }
}
