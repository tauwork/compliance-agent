package com.pcmvp.policy.structure.parser.persist;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

/** shadow 结构节点；只读对照，不替代 clause_item。 */
@Getter
@Setter
@NoArgsConstructor
@TableName("document_node_shadow")
public class DocumentNodeShadow {

    @TableId(type = IdType.AUTO)
    private Long id;

    private Long runId;

    private Long policyId;

    private Long clauseId;

    private String clauseKey;

    private String nodeKey;

    private String parentKey;

    private String nodeType;

    private Integer level;

    private String marker;

    private Integer markerSeq;

    private Integer seq;

    private Integer charStart;

    private Integer charEnd;

    private String text;
}
