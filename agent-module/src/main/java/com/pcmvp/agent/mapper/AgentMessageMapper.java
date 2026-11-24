package com.pcmvp.agent.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.pcmvp.agent.domain.AgentMessage;
import org.apache.ibatis.annotations.Mapper;

@Mapper
public interface AgentMessageMapper extends BaseMapper<AgentMessage> {
}
