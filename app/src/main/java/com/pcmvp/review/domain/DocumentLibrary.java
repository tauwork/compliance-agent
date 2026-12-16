package com.pcmvp.review.domain;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.time.LocalDateTime;

/** 业务单据库。stage 区分正式单据和临时单据，两边不共用。scenario 只标记内置三资库，供预审单据自动归集。 */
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

    /** 租赁条线：GOVERNMENT / COLLECTIVE；仅 scenario=lease 的库有值 */
    private String leaseSegment;

    /** lease / asset / guarantee / unclassified。空表示临时单据里临时建的库。 */
    private String typeCode;

    /** formal 正式单据，process 临时单据。 */
    private String stage;

    private Boolean predefined;

    private LocalDateTime createdAt;
}
