package com.pcmvp.llm.usage.dto;

import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

/** 按人聚合原始行：只含 user_id 非空的调用，不 join sys_user。 */
@Getter
@Setter
@NoArgsConstructor
public class UserAggRow {
    private Long userId;
    private Long tokens;
    private Long calls;
}
