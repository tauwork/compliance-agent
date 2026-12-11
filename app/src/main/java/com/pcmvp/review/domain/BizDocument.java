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

    /** process 临时单据，formal 正式单据 */
    private String stage;

    private Long libraryId;

    /** 单据类型表单。资产租赁使用固定字段。 */
    private String formJson;

    /** 大模型根据合同生成的审核契约。 */
    private String auditContract;

    private Integer formVersion;

    private LocalDateTime createdAt;
}
