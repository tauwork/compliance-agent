package com.pcmvp.policy.eval.domain;

import lombok.Getter;
import lombok.Setter;

import java.time.OffsetDateTime;
import java.util.List;

/**
 * 实验配置（表 eval_experiment，V21）。
 * <p>一个实验 = 档位集合 × LLM 集合 × QA 开关，展开成 N 个 trial。
 * <ul>
 *   <li>{@code experimentCodes == null} → 全部【已启用】档位（动态解析，非保存时的历史快照）</li>
 *   <li>{@code llmProviderIds == null} → 未指定，全部类型为 LLM 的启用模型</li>
 *   <li>{@code llmProviderIds.isEmpty()} → 明确零个 LLM，LLM 轴为空（只有 includeNoLlm 控制无 LLM 格）</li>
 *   <li>非空 → 指定的 LLM 列表（V25 起最多 64 个）</li>
 * </ul>
 */
@Getter
@Setter
public class EvalExperiment {

    private Long id;
    private String name;

    /** null = 全部已启用档位。 */
    private List<String> experimentCodes;

    /** null = 全部 LLM；空数组 = 明确零个 LLM；非空 = 指定 LLM。 */
    private List<Long> llmProviderIds;

    private boolean includeNoLlm;
    private boolean qaEnabled;
    private int repeat;
    private int warmup;

    /** dev / heldout / all */
    private String splitFilter;

    private boolean isDefault;
    private Long createdBy;
    private OffsetDateTime createdAt;
    private OffsetDateTime updatedAt;
}
