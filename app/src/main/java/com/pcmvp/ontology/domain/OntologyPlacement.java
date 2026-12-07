package com.pcmvp.ontology.domain;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

@Getter
@Setter
@NoArgsConstructor
@TableName("ontology_placement")
public class OntologyPlacement {

    @TableId(type = IdType.INPUT)
    private Long obligationId;

    private Long libraryId;
}
