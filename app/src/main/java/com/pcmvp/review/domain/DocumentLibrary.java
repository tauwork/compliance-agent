package com.pcmvp.review.domain;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.time.LocalDateTime;

/** 业务单据库。scenario 只标记内置三资库，供预审单据自动归集。 */
@Getter
@Setter
@NoArgsConstructor
@TableName("document_library")
public class DocumentLibrary {

    @TableId(type = IdType.AUTO)
    private Long id;

    private Long categoryId;

    private String name;

    private String description;

    private String scenario;

    private LocalDateTime createdAt;
}
