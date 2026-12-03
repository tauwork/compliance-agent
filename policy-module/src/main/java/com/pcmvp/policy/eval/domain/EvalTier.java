package com.pcmvp.policy.eval.domain;

import lombok.Getter;
import lombok.Setter;

import java.time.OffsetDateTime;
import java.util.Map;

/**
 * 档位定义（表 eval_tier，V21）。
 * <p>overrides 只表达"检索形状"，键名与
 * {@code com.pcmvp.policy.search.SearchProperties} 的字段名严格一致（camelCase）。
 * 档位不含 QA / LLM 维度——那是 eval_experiment 的网格轴，不是档位属性。
 */
@Getter
@Setter
public class EvalTier {

    private Long id;
    private String code;
    private String name;
    private String description;

    /** 请求级检索参数覆盖；空 Map 表示完全走环境默认。 */
    private Map<String, Object> overrides;

    /** 内置档位（E1..E6）：不可删除；overrides 不可改（防止 E6 这个名字跨 run 改变含义）。 */
    private boolean builtin;

    private boolean enabled;
    private int sortOrder;
    private Long createdBy;
    private OffsetDateTime createdAt;
    private OffsetDateTime updatedAt;
}
