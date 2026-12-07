package com.pcmvp.review.domain;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

@Getter
@Setter
@NoArgsConstructor
@TableName("review_scenario_document_library")
public class ReviewScenarioDocumentLibrary {

    @TableId(type = IdType.AUTO)
    private Long id;

    private Long scenarioId;

    private Long libraryId;
}
