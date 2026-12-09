package com.pcmvp.policy.structure.semantic.persist;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

/** norm shadow。租赁规则候选的输入，不喂 obligation。 */
@Getter
@Setter
@NoArgsConstructor
@TableName("document_norm_shadow")
public class DocumentNormShadow {

    @TableId(type = IdType.AUTO)
    private Long id;

    private Long runId;

    private Long policyId;

    private Long clauseId;

    private String nodeKey;

    private String normKey;

    private Integer seq;

    private String modality;

    private String subject;

    private String action;

    private String objectText;

    private String conditionText;

    private String exceptionText;

    private String thresholdText;

    private String evidenceText;

    private Integer evidenceCharStart;

    private Integer evidenceCharEnd;
}
