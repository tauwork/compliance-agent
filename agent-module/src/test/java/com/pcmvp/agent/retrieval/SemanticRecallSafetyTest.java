package com.pcmvp.agent.retrieval;

import com.pcmvp.llm.EmbeddingClient;
import com.pcmvp.llm.ModelConfigService;
import com.pcmvp.llm.ModelProvider;
import com.pcmvp.llm.ModelTypes;
import com.pcmvp.policy.search.SearchParams;
import com.pcmvp.policy.search.SearchProperties;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.PreparedStatementSetter;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionStatus;

import java.sql.PreparedStatement;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * 语义通道两项现网止血的<b>变异验证</b>：这两组断言在改造前必须失败。
 *
 * <ul>
 *   <li>P0-a：改造前用连接级 {@code SET hnsw.ef_search}（HikariCP 复用串味）、失败被 debug 吞、
 *       且没有回读。这里断言 set_config(...,true) + ANN 查询 + current_setting 回读
 *       <b>在同一事务内按序发生</b>，且回读不等于请求值时丢弃候选。</li>
 *   <li>003b：改造前 {@code policy_id} 过滤在 agg join 之后，CTE 只按 dim+model_id 取候选。
 *       这里断言过滤已推进 {@code top_parts} CTE（filtered ANN）。</li>
 * </ul>
 *
 * <p>不需要真实 Postgres：RecordingJdbc 记录语句与参数顺序，TransactionManager 记录事务边界。
 * 这样"事务内另起一条语句回读"是可机器检查的，而不是靠注释声明。
 */
class SemanticRecallSafetyTest {

    // ==================== P0-a：事务内 set_config + 回读 ====================

    @Test
    void efSearchSetLocallyInsideTransactionAndReadBackAfterQuery() {
        Harness h = new Harness(128);

        h.recall();

        // 顺序即证据：开事务 → 局部设置 → ANN 查询 → 事务内回读 → 提交。
        // 改造前根本没有 set_config/current_setting，事件序列对不上，必然失败。
        assertEquals(List.of(
                "tx.begin",
                "set_config:hnsw.ef_search:128",
                "set_config:hnsw.iterative_scan:relaxed_order",
                "ann-query",
                "readback",
                "tx.commit"), h.events);
        assertFalse(h.events.stream().anyMatch(e -> e.startsWith("SET hnsw.")),
                "不得再发连接级 SET——连接池复用会把 ef_search 串给别的查询");
    }

    @Test
    void readbackMismatchDiscardsCandidates() {
        Harness h = new Harness(128);
        // 模拟 autocommit 下语句结束即退回 pgvector 默认 40：设置了 128 却读回 40。
        h.readbackOverride = "40";

        assertTrue(h.recall().isEmpty(),
                "回读与请求值不符时必须 fail-closed：宁可少召回，也不能把串味/回落的连接结果当真");
        assertTrue(h.events.contains("ann-query"));
        assertTrue(h.events.contains("readback"));
    }

    // ==================== 003b：policy_id 推进 ANN CTE ====================

    @Test
    void policyIdFilterIsInsideAnnCte() {
        Harness h = new Harness(200);

        h.recall();

        String cte = h.annSql.substring(h.annSql.indexOf("WITH top_parts AS"), h.annSql.indexOf("agg AS"));
        assertTrue(cte.contains("c.policy_id IN"),
                "policy_id 过滤必须推进 top_parts CTE 做 filtered ANN；改造前只有外层 WHERE，断言失败。实际=" + cte);
        assertTrue(cte.contains("JOIN policy_chunk c ON c.id = e.chunk_id"),
                "CTE 内必须 join policy_chunk 才能按可见策略过滤候选，实际=" + cte);
        // 参数顺序：vector, modelId, ids..., vector, kParts, ids..., kSem
        assertEquals(9, h.params.size());
        assertEquals(1L, h.params.get(2));
        assertEquals(2L, h.params.get(3));
    }

    @Test
    void policyIdFilterStaysInCteEvenForSmallPolicySet() {
        // 启动不变式：当前库 39 行时这个 bug 不触发，但"数据量小看不出差别"不是删掉内层过滤的理由。
        Harness h = new Harness(200);
        h.policyIds = List.of(1L);

        h.recall();

        String cte = h.annSql.substring(h.annSql.indexOf("WITH top_parts AS"), h.annSql.indexOf("agg AS"));
        assertTrue(cte.contains("c.policy_id IN"),
                "单条可见策略时也必须保留 CTE 内过滤——扩库后才不会静默掉召回，实际=" + cte);
    }

    // ============================== 工具 ==============================

    private static SearchQuery query(List<Long> policyIds) {
        return new SearchQuery("第八条 进场交易 的规定", policyIds, List.of("进场", "交易"));
    }

    /** 只记录、不执行的整套依赖；事件列表按真实调用顺序累积。 */
    private static final class Harness {
        final List<String> events = new ArrayList<>();
        final List<Object> params = new ArrayList<>();
        final RecordingJdbc jdbc;
        final SemanticRecallChannel channel;
        final SearchParams paramsObj;
        List<Long> policyIds = List.of(1L, 2L);
        String readbackOverride = null;
        String ef = null;
        String annSql = "";

        Harness(int requestedEf) {
            jdbc = new RecordingJdbc(this);
            ModelConfigService models = mock(ModelConfigService.class);
            EmbeddingClient client = mock(EmbeddingClient.class);
            ModelProvider provider = mock(ModelProvider.class);
            when(models.active(ModelTypes.EMBEDDING)).thenReturn(provider);
            when(models.plainKey(any())).thenReturn("test-key");
            when(provider.getId()).thenReturn(1L);
            when(provider.getBaseUrl()).thenReturn("http://tei.test");
            when(client.embed(anyString(), anyString(), anyString()))
                    .thenReturn(new float[]{0.1f, 0.2f, 0.3f, 0.4f});

            PlatformTransactionManager tm = mock(PlatformTransactionManager.class);
            when(tm.getTransaction(any())).thenAnswer(inv -> {
                events.add("tx.begin");
                return mock(TransactionStatus.class);
            });
            doAnswer(inv -> {
                events.add("tx.commit");
                return null;
            }).when(tm).commit(any());

            SearchProperties props = new SearchProperties();
            paramsObj = SearchParams.of(props).with(Map.of("hnswEfSearch", requestedEf));
            channel = new SemanticRecallChannel(jdbc, models, client, props, tm);
        }

        List<Candidate> recall() {
            return channel.recall(query(policyIds), paramsObj.semanticTopK(), paramsObj);
        }
    }

    private static final class RecordingJdbc extends JdbcTemplate {
        private final Harness h;

        RecordingJdbc(Harness h) {
            this.h = h;
        }

        @Override
        public <T> T queryForObject(String sql, Class<T> requiredType) {
            // Spring 6 有独立的 2 参重载，必须一并拦截，否则会落到真 JdbcTemplate 报 "No DataSource set"。
            return queryForObject(sql, requiredType, new Object[0]);
        }

        @Override
        public <T> T queryForObject(String sql, Class<T> requiredType, Object... args) {
            if (sql.contains("set_config('hnsw.ef_search'")) {
                h.ef = String.valueOf(args[0]);
                h.events.add("set_config:hnsw.ef_search:" + h.ef);
            } else if (sql.contains("set_config('hnsw.iterative_scan'")) {
                h.events.add("set_config:hnsw.iterative_scan:" + args[0]);
            } else if (sql.contains("current_setting('hnsw.ef_search')")) {
                h.events.add("readback");
                return requiredType.cast(h.readbackOverride != null ? h.readbackOverride : h.ef);
            }
            return requiredType.cast("");
        }

        @Override
        public <T> List<T> query(String sql, PreparedStatementSetter pss, RowMapper<T> rowMapper) {
            h.annSql = sql;
            h.events.add("ann-query");
            List<Object> captured = new ArrayList<>();
            // 动态代理按调用顺序收 setString/setLong/setInt 的值；不用 Mockito 是为了避免
            // 在 doAnswer().when() 链里嵌套 mock 触发 UnfinishedStubbing。
            PreparedStatement ps = (PreparedStatement) java.lang.reflect.Proxy.newProxyInstance(
                    PreparedStatement.class.getClassLoader(),
                    new Class<?>[]{PreparedStatement.class},
                    (proxy, method, args) -> {
                        if (args != null && args.length >= 2 && method.getName().startsWith("set")) {
                            captured.add(args[1]);
                        }
                        return null;
                    });
            try {
                pss.setValues(ps);
            } catch (java.sql.SQLException e) {
                throw new IllegalStateException(e);
            }
            h.params.addAll(captured);
            return List.of();
        }
    }
}
