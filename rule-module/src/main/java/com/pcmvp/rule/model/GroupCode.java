package com.pcmvp.rule.model;

import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

/**
 * 子库 / 规则集的分组：资产处置 / 对外担保 / 资产租赁 / 未归集。
 * <p>分组决定 scenario，租赁分组还必须带条线（见 {@link LeaseSegment}）。
 */
public enum GroupCode {

    ASSET("asset"),
    GUARANTEE("guarantee"),
    LEASE("lease"),
    OTHER(null);

    private final String scenario;

    GroupCode(String scenario) {
        this.scenario = scenario;
    }

    /** 分组对应的业务场景；未归集为空。 */
    public String scenario() {
        return scenario;
    }

    public boolean isLease() {
        return this == LEASE;
    }

    /** 解析分组：空值返回 null，未知值直接 400。 */
    public static GroupCode parse(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        String normalized = raw.trim();
        for (GroupCode group : values()) {
            if (group.name().equalsIgnoreCase(normalized)) {
                return group;
            }
        }
        throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "未知的分组：" + raw);
    }

    /** 按业务场景反推分组；场景为空时归为未归集。 */
    public static GroupCode ofScenario(String scenario) {
        if (scenario == null || scenario.isBlank()) {
            return OTHER;
        }
        for (GroupCode group : values()) {
            if (scenario.equals(group.scenario)) {
                return group;
            }
        }
        return OTHER;
    }
}
