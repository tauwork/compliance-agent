package com.pcmvp.agent.retrieval;

import java.util.List;

/**
 * 召回通道契约。
 * <p>失败返回空列表，不抛异常：语义通道停了，问答仍应降级到纯词面，而不是 500。
 */
public interface RecallChannel {

    String name();

    List<Candidate> recall(SearchQuery query, int limit);
}
