package com.pcmvp.policy.domain;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.time.LocalDateTime;

/** 合并判定的内容等价缓存：同一材料名下两条应写明内容的语义等价结论。 */
@Getter
@Setter
@NoArgsConstructor
@TableName("rule_content_equivalence")
public class RuleContentEquivalence {

    @TableId(type = IdType.AUTO)
    private Long id;
    /** 材料名 + 排序后两条 content 的哈希，保证左右对称。 */
    private String pairKey;
    private String materialName;
    private String contentA;
    private String contentB;
    /** EQUIVALENT / NOT_EQUIVALENT / UNCERTAIN。 */
    private String verdict;
    private String rationale;
    private LocalDateTime createdAt;
}
