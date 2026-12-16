package com.pcmvp.ontology.domain;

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
@TableName("ontology_library")
public class OntologyLibrary {

    @TableId(type = IdType.AUTO)
    private Long id;

    private Long categoryId;

    private String name;

    private String description;

    private String scenario;

    /** 租赁条线：GOVERNMENT / COLLECTIVE；仅 scenario=lease 的库有值 */
    private String leaseSegment;

    private LocalDateTime createdAt;
}
