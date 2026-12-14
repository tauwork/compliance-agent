package com.pcmvp.review.domain;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.time.LocalDateTime;

@Getter
@Setter
@NoArgsConstructor
@TableName("review_record")
public class ReviewRecord {

    @TableId(type = IdType.AUTO)
    private Long id;

    private Long documentId;

    private String reviewType;

    private String result;

    private String summary;

    private String sourceRef;

    private String decisionView;

    private LocalDateTime createdAt;

    @TableField(exist = false)
    private String documentName;

    @TableField(exist = false)
    private String externalNo;
}
