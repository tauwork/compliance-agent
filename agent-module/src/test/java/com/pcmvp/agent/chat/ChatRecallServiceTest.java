package com.pcmvp.agent.chat;

import com.pcmvp.policy.domain.Clause;
import com.pcmvp.policy.domain.Policy;
import com.pcmvp.policy.domain.PolicyChunk;
import com.pcmvp.policy.domain.PolicyQa;
import com.pcmvp.policy.mapper.ClauseMapper;
import com.pcmvp.policy.mapper.PolicyChunkMapper;
import com.pcmvp.policy.mapper.PolicyMapper;
import com.pcmvp.policy.mapper.PolicyQaMapper;
import com.pcmvp.policy.search.SearchProperties;
import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import org.apache.ibatis.builder.MapperBuilderAssistant;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;

import java.time.LocalDate;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class ChatRecallServiceTest {

    private static final long USER_ID = 7L;

    @BeforeAll
    static void initTableInfo() {
        // 普通单测没有 MyBatis 启动流程；LambdaQueryWrapper.select 需要实体元数据
        MapperBuilderAssistant assistant = new MapperBuilderAssistant(new MybatisConfiguration(), "");
        TableInfoHelper.initTableInfo(assistant, Policy.class);
        TableInfoHelper.initTableInfo(assistant, Clause.class);
        TableInfoHelper.initTableInfo(assistant, PolicyChunk.class);
        TableInfoHelper.initTableInfo(assistant, PolicyQa.class);
    }

    private PolicyMapper policyMapper;
    private ClauseMapper clauseMapper;
    private PolicyChunkMapper chunkMapper;
    private PolicyQaMapper qaMapper;
    private ChatAccessProvider access;
    private ChatProperties props;
    private ChatRecallService service;

    @BeforeEach
    @SuppressWarnings("unchecked")
    void setUp() {
        policyMapper = mock(PolicyMapper.class);
        clauseMapper = mock(ClauseMapper.class);
        chunkMapper = mock(PolicyChunkMapper.class);
        qaMapper = mock(PolicyQaMapper.class);
        access = mock(ChatAccessProvider.class);
        ObjectProvider<ChatAccessProvider> provider = mock(ObjectProvider.class);
        when(provider.getIfAvailable()).thenReturn(access);
        when(access.allowedLibraryIds(USER_ID)).thenReturn(List.of(1L));

        props = new ChatProperties();
        props.setRetrieval("auto");
        props.setMinScore(2.0);
        props.setMaxSources(5);
        props.setMaxContextChars(12000);
        service = new ChatRecallService(policyMapper, clauseMapper, chunkMapper, qaMapper,
                props, provider,
                // 显式传裸默认 SearchProperties（mode=legacy）。三个作用：
                //   1) 让"这个测试用的是环境默认值"写在调用点上，不藏在被调方；
                //   2) HybridRecallService 是本类的 @Autowired(required=false) 字段、这里未注入 = null，
                //      所以 hybrid 分支根本进不去，9 个用例全走 legacy 路径；
                //   3) 逼掉"少传参数也能编译"的便利构造器——它的默认值恰好指向 legacy，
                //      曾能把 E2–E6 静默退化成 E1。
                new SearchProperties());
    }

    @Test
    void expiredPolicyIsNeverReturned() {
        Policy expired = policy(1L, 1L, LocalDate.now().minusDays(1));
        when(policyMapper.selectList(any())).thenReturn(List.of(expired));
        when(chunkMapper.selectList(any())).thenReturn(List.of(
                chunk(11L, 1L, 301L, "clause", 1, "第八条", "可以免于进场交易", true)));
        when(clauseMapper.selectBatchIds(any())).thenReturn(List.of(clause(301L, 1L, "第八条", "免于进场")));

        ChatRecallService.RecallResult result = service.recall(USER_ID, "什么情况下可以免于进场");

        assertTrue(result.noHit());
        assertEquals(0.0, result.topScore());
        verify(chunkMapper, never()).selectList(any());
    }

    @Test
    void libraryWithoutPermissionReturnsNoHitWithoutQueryingPolicies() {
        when(access.allowedLibraryIds(USER_ID)).thenReturn(List.of());

        ChatRecallService.RecallResult result = service.recall(USER_ID, "资产处置需要评估吗");

        assertTrue(result.noHit());
        assertEquals(0, result.libraryCount());
        verify(policyMapper, never()).selectList(any());
    }

    @Test
    void policyFromOtherLibraryIsFilteredEvenIfMapperReturnsIt() {
        when(policyMapper.selectList(any())).thenReturn(List.of(policy(10L, 2L, null)));

        ChatRecallService.RecallResult result = service.recall(USER_ID, "资产处置需要评估吗");

        assertTrue(result.noHit());
        verify(chunkMapper, never()).selectObjs(any());
    }

    @Test
    void disabledChunkDoesNotParticipateInRecall() {
        stubPolicyWithChunkPolicy();
        when(chunkMapper.selectList(any())).thenReturn(List.of(
                chunk(11L, 10L, 301L, "clause", 1, "第八条", "可以免于进场交易", false)));
        when(clauseMapper.selectBatchIds(any())).thenReturn(List.of(clause(301L, 10L, "第八条", "免于进场")));

        ChatRecallService.RecallResult result = service.recall(USER_ID, "什么情况下可以免于进场");

        assertTrue(result.noHit());
    }

    @Test
    void sameClauseKeepsOnlyHighestScoringPart() {
        stubPolicyWithChunkPolicy();
        PolicyChunk part1 = chunk(11L, 10L, 301L, "clause", 1, "第八条", "可以免于进场交易", true);
        PolicyChunk part2 = chunk(12L, 10L, 301L, "clause", 2, "第八条 进场豁免", "可以免于进场交易另有进场豁免", true);
        when(chunkMapper.selectList(any())).thenReturn(List.of(part1, part2));
        when(clauseMapper.selectBatchIds(any())).thenReturn(List.of(clause(301L, 10L, "第八条", "免于进场")));

        ChatRecallService.RecallResult result = service.recall(USER_ID, "什么情况下可以免于进场");

        assertEquals(1, result.hits().size());
        ChatHit hit = result.hits().get(0);
        assertEquals(301L, hit.clauseId());
        assertEquals(2, hit.partNo());
        assertEquals(12L, hit.chunkId());
        assertTrue(hit.score() > 3.0);
    }

    @Test
    void tableChunkWithoutClauseFallsBackToHeading() {
        stubPolicyWithChunkPolicy();
        when(chunkMapper.selectList(any())).thenReturn(List.of(
                chunk(20L, 10L, null, "table", 1, "金额门槛", "进场交易金额达到 100 万元", true)));

        ChatRecallService.RecallResult result = service.recall(USER_ID, "进场金额门槛是多少");

        assertEquals(1, result.hits().size());
        ChatHit hit = result.hits().get(0);
        assertEquals("table", hit.unitType());
        assertEquals("表格：金额门槛", hit.label());
        assertEquals(2.7, hit.score(), 0.001);
    }

    @Test
    void policyWithoutEnabledChunksFallsBackToClause() {
        Policy p = policy(10L, 1L, null);
        when(policyMapper.selectList(any())).thenReturn(List.of(p));
        when(chunkMapper.selectObjs(any())).thenReturn(List.of());
        when(clauseMapper.selectList(any())).thenReturn(List.of(
                clause(301L, 10L, "第八条", "符合条件可以免于进场交易")));

        ChatRecallService.RecallResult result = service.recall(USER_ID, "什么情况下可以免于进场");

        assertEquals(1, result.hits().size());
        ChatHit hit = result.hits().get(0);
        assertEquals("clause", hit.unitType());
        assertEquals(301L, hit.clauseId());
        assertEquals("第八条", hit.clauseNo());
        assertTrue(hit.chunkId() == null);
        assertEquals("clause", result.retrievalMode());
    }

    @Test
    void preambleWithSingleStrongWordIsRejectedByThreshold() {
        stubPolicyWithChunkPolicy();
        when(chunkMapper.selectList(any())).thenReturn(List.of(
                chunk(30L, 10L, null, "preamble", 1, "前言", "为规范进场交易行为制定本办法", true)));

        ChatRecallService.RecallResult result = service.recall(USER_ID, "进场");

        assertTrue(result.noHit());
        assertEquals(1.8, result.topScore(), 0.001);
    }

    @Test
    void qaLinkedToDisabledChunkIsIgnored() {
        stubPolicyWithChunkPolicy();
        when(chunkMapper.selectList(any())).thenReturn(List.of());
        when(qaMapper.selectList(any())).thenReturn(List.of(qa(1L, 10L, 99L, "进场需要什么条件？", "需要批准")));
        when(chunkMapper.selectBatchIds(any())).thenReturn(List.of(
                chunk(99L, 10L, 301L, "clause", 1, "第八条", "可以免于进场交易", false)));

        ChatRecallService.RecallResult result = service.recall(USER_ID, "进场需要什么条件");

        assertTrue(result.noHit());
    }

    private void stubPolicyWithChunkPolicy() {
        when(policyMapper.selectList(any())).thenReturn(List.of(policy(10L, 1L, null)));
        when(chunkMapper.selectObjs(any())).thenReturn(List.of(10L));
        when(qaMapper.selectList(any())).thenReturn(List.of());
    }

    private static Policy policy(Long id, Long libraryId, LocalDate expireDate) {
        Policy p = new Policy();
        p.setId(id);
        p.setLibraryId(libraryId);
        p.setTitle("测试政策");
        p.setStatus("draft");
        p.setExpireDate(expireDate);
        return p;
    }

    private static Clause clause(Long id, Long policyId, String clauseNo, String content) {
        Clause c = new Clause();
        c.setId(id);
        c.setPolicyId(policyId);
        c.setClauseNo(clauseNo);
        c.setContent(content);
        c.setStatus("active");
        return c;
    }

    private static PolicyChunk chunk(Long id, Long policyId, Long clauseId, String unitType,
                                     int partNo, String heading, String content, boolean enabled) {
        PolicyChunk k = new PolicyChunk();
        k.setId(id);
        k.setPolicyId(policyId);
        k.setClauseId(clauseId);
        k.setUnitType(unitType);
        k.setPartNo(partNo);
        k.setHeading(heading);
        k.setContent(content);
        k.setEnabled(enabled);
        k.setPageNo(12);
        return k;
    }

    private static PolicyQa qa(Long id, Long policyId, Long chunkId, String question, String answer) {
        PolicyQa qa = new PolicyQa();
        qa.setId(id);
        qa.setPolicyId(policyId);
        qa.setChunkId(chunkId);
        qa.setQuestion(question);
        qa.setAnswer(answer);
        return qa;
    }
}
