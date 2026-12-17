package com.pcmvp.rule.service;

import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

/**
 * 规则级别的唯一口径：对外只允许 红 / 黄。
 *
 * <p>红 = 规则明确命中，不需要人工二次复核，禁止携带 checkHint；
 * 黄 = 需要人工二次复核，必须携带 checkHint（待核查说明）。
 */
public final class RuleSeverity {

    public static final String RED = "红";
    public static final String YELLOW = "黄";

    private RuleSeverity() {
    }

    /** 归一化：红/RED → 红，黄/YELLOW → 黄，其余（含历史 蓝/BLUE）返回 null。 */
    public static String normalize(String value) {
        if (value == null || value.isBlank()) return null;
        String v = value.trim();
        if (RED.equals(v) || "RED".equalsIgnoreCase(v)) return RED;
        if (YELLOW.equals(v) || "YELLOW".equalsIgnoreCase(v)) return YELLOW;
        return null;
    }

    public static boolean isRed(String value) {
        return RED.equals(normalize(value));
    }

    public static boolean isYellow(String value) {
        return YELLOW.equals(normalize(value));
    }

    /** 校验并归一化级别；空值或 红/黄 以外的值一律 400。 */
    public static String require(String value, String subject) {
        String normalized = normalize(value);
        if (normalized == null) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    (subject == null ? "规则" : subject) + "级别只能是红/黄，不支持：" + value);
        }
        return normalized;
    }

    /** 红灯规则不得携带 checkHint（返回 null）；黄灯规则保留去空白后的提示。 */
    public static String normalizeHint(String severity, String hint) {
        if (!isYellow(severity)) return null;
        if (hint == null || hint.isBlank()) return null;
        return hint.trim();
    }

    /** 校验级别与核查提示的一致性：红灯清空提示，黄灯必须带提示。 */
    public static String requireHint(String severity, String hint, String subject) {
        String normalized = require(severity, subject);
        if (RED.equals(normalized)) {
            return null;
        }
        String text = normalizeHint(normalized, hint);
        if (text == null) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    (subject == null ? "黄灯规则" : subject) + "必须填写人工核查提示（checkHint）");
        }
        return text;
    }
}
