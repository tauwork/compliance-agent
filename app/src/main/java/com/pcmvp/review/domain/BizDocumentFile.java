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
@TableName("biz_document_file")
public class BizDocumentFile {

    @TableId(type = IdType.AUTO)
    private Long id;

    private Long documentId;

    private String fileName;

    private String contentType;

    private String storagePath;

    private Long sizeBytes;

    /** contract / appraisal / minutes / other */
    private String slot;

    private LocalDateTime createdAt;
}
