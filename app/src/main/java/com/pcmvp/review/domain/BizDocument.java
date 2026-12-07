package com.pcmvp.review.domain;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.time.LocalDateTime;

@Getter
@Setter
@NoArgsConstructor
@TableName("biz_document")
public class BizDocument {

    @TableId(type = IdType.AUTO)
    private Long id;

    private String externalNo;

    private String name;

    private String reviewText;

    private String scenario;

    private String origin;

    /** process 过程单据，formal 正式单据 */
    private String stage;

    private Long libraryId;

    private LocalDateTime createdAt;
}
