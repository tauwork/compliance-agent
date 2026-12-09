package com.pcmvp.policy.structure.parser.persist;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

/** shadow 结构边；引用/但书/例外/定义只在这里，不生成节点。 */
@Getter
@Setter
@NoArgsConstructor
@TableName("document_edge_shadow")
public class DocumentEdgeShadow {

    @TableId(type = IdType.AUTO)
    private Long id;

    private Long runId;

    private Long policyId;

    private Long clauseId;

    private String fromNodeKey;

    private String edgeType;

    private String targetText;

    private Integer fromCharStart;

    private Integer fromCharEnd;

    private String toNodeKey;

    private String status;
}
