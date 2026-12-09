package com.pcmvp.rule.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.pcmvp.rule.domain.RulePredicate;
import org.apache.ibatis.annotations.Mapper;

@Mapper
public interface RulePredicateMapper extends BaseMapper<RulePredicate> {
}
