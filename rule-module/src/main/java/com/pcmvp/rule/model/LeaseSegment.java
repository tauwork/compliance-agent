package com.pcmvp.rule.model;

import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

/**
 * 租赁条线：政府物业 / 集体物业。
 * <p>scenario 仍是 lease，条线只做隔离维度（知识库、规则集、规则、待办、申报单、审核场景）。
 */
public enum LeaseSegment {

    GOVERNMENT("政府物业租赁"),
    COLLECTIVE("集体物业租赁");

    private final String label;

    LeaseSegment(String label) {
        this.label = label;
    }

    public String label() {
        return label;
    }

    /** 解析条线：空值返回 null（由调用方按"缺条线"处理），未知值直接 400。 */
    public static LeaseSegment parse(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        String normalized = raw.trim();
        for (LeaseSegment segment : values()) {
            if (segment.name().equalsIgnoreCase(normalized)) {
                return segment;
            }
        }
        throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "未知的租赁条线：" + raw);
    }

    /** 业务场景是否为租赁：只有租赁场景才做条线隔离。 */
    public static boolean isLease(String scenario) {
        return "lease".equals(scenario);
    }
}
