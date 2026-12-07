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
@TableName("review_binding")
public class ReviewBinding {

    @TableId(type = IdType.AUTO)
    private Long id;

    private String docType;

    private String libraryKind;

    private String libraryRef;
}
