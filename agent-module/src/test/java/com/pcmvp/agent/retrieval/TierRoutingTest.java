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

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * 档位路由的<b>行为级</b>回归测试：给定 18 键，通道必须真的听话。
 *
 * <p>存在的理由：{@code E1–E6} 的差异最终都要落到"这一段代码跑不跑"上。改造前三个通道
 * 各自读 {@code SearchProperties} 单例，于是 E2/E3/E4 的 {@code *Enabled} 覆盖值全被通道内部
 * 忽略 —— 三个档位跑的是同一套代码，产出的数字却会被当成三份基线归档。
 *
 * <p>所以这里不断言"参数值不同"（那是配置层的事），只断言<b>行为不同</b>：
 * <ul>
 *   <li>{@code *Enabled=false} → 该通道一次 SQL 都不发；{@code =true} → 发。</li>
 *   <li>{@code gateMode=off} 与 {@code on} 对同一份输入得出相反结论。</li>
 * </ul>
 *
 * <p><b>任何人把通道里的 {@code params.xxx()} 改回 {@code props.getXxx()}，这几个用例必须变红。</b>
 * 这是本项目里唯一能机器检查"档位是否真的分叉"的地方，删了它，E1–E6 就退回黑盒。
 *
 * <p><b>不要改成从 V21 迁移脚本里读 overrides</b>：跨模块相对路径 + 工作目录依赖会让测试
 * 在不同机器上静默跳过或读错文件。这里要证明的是"给定 18 键，通道听话"，与 E1–E6 具体配了什么
 * 无关（那由 {@code docs} 的档位矩阵与 {@code eval_tier.overrides} 负责）。
 */
class TierRoutingTest {

    // ==================== 结构 / 词面通道：开关必须决定发不发 SQL ====================

    @Test
    void structuredEnabledFalseSendsNoSql() {
        RecordingJdbc jdbc = new RecordingJdbc();
        SearchProperties props = new SearchProperties();
        StructuredRecallChannel channel = new StructuredRecallChannel(jdbc, props);

        SearchParams params = SearchParams.of(props).with(Map.of("structuredEnabled", false));
        List<Candidate> out = channel.recall(query(), params.structuredTopK(), params);

        assertTrue(out.isEmpty(), "开关关闭时结构通道应返回空候选");
        assertEquals(0, jdbc.sqlCount(),
                "structuredEnabled=false 没生效：结构通道仍执行了 SQL，"
                        + "说明 StructuredRecallChannel 又回去读全局 props 了");
    }

    @Test
    void structuredEnabledTrueSendsSql() {
        RecordingJdbc jdbc = new RecordingJdbc();
        SearchProperties props = new SearchProperties();
        StructuredRecallChannel channel = new StructuredRecallChannel(jdbc, props);

        SearchParams params = SearchParams.of(props).with(Map.of("structuredEnabled", true));
        channel.recall(query(), params.structuredTopK(), params);

        assertEquals(1, jdbc.sqlCount(),
                "structuredEnabled=true 时结构通道应发 1 次 SQL（题面含“第八条”）；实际 0 次说明开关方向上判反了");
    }

    @Test
    void lexicalEnabledFalseSendsNoSql() {
        RecordingJdbc jdbc = new RecordingJdbc();
        SearchProperties props = new SearchProperties();
        LexicalRecallChannel channel = new LexicalRecallChannel(jdbc, props);

        SearchParams params = SearchParams.of(props).with(Map.of("lexicalEnabled", false));
        List<Candidate> out = channel.recall(query(), params.lexicalTopK(), params);

        assertTrue(out.isEmpty(), "开关关闭时词面通道应返回空候选");
        assertEquals(0, jdbc.sqlCount(),
                "lexicalEnabled=false 没生效：词面通道仍执行了 SQL，"
                        + "说明 LexicalRecallChannel 又回去读全局 props 了");
    }

    // ==================== 语义通道：关掉时连模型配置都不该碰 ====================

    @Test
    void semanticEnabledFalseNeverTouchesModels() {
        ModelConfigService models = mock(ModelConfigService.class);
        EmbeddingClient client = mock(EmbeddingClient.class);
        RecordingJdbc jdbc = new RecordingJdbc();
        SearchProperties props = new SearchProperties();
        SemanticRecallChannel channel = new SemanticRecallChannel(jdbc, models, client, props, directTxManager());

        SearchParams params = SearchParams.of(props).with(Map.of("semanticEnabled", false));
        List<Candidate> out = channel.recall(query(), params.semanticTopK(), params);

        assertTrue(out.isEmpty(), "开关关闭时语义通道应返回空候选");
        verifyNoInteractions(models);
        assertEquals(0, jdbc.executed().size(),
                "semanticEnabled=false 时不该 SET 任何 hnsw 会话参数");
    }

    // ==================== EvidenceGate：E5 与 E6 对同一输入必须相反 ====================

    @Test
    void gateOffAndGateOnDisagreeOnSameInput() {
        SearchProperties props = new SearchProperties();
        EvidenceGate gate = new EvidenceGate(props);
        // 差特征：coverage 0.20 < 0.67、无短语命中、意图不可匹配；rerank 0.01 低于 0.05 阈值
        SearchFeatures bad = new SearchFeatures(0.20, false, false, true, true);
        Double lowRerank = 0.01;

        SearchParams e5 = SearchParams.of(props).with(Map.of("gateMode", "off", "rerankEnabled", true));
        SearchParams e6 = SearchParams.of(props).with(Map.of(
                "gateMode", "on", "gateThreshold", 0.05, "rerankEnabled", true));

        EvidenceGate.Decision d5 = gate.decide(bad, lowRerank, e5);
        assertFalse(d5.reject(), "gateMode=off 不该拒答");
        assertEquals("off", d5.gateMode(), "gateMode 回显应为 off");

        EvidenceGate.Decision d6 = gate.decide(bad, lowRerank, e6);
        assertTrue(d6.reject(),
                "gateMode=on + 四条件全满足却没拒答：gateMode/gateThreshold/gateRequireIntentUnmatchable "
                        + "三个读取点没走 params，E6 与 E5 会得出完全相同的结论");
        assertTrue(d6.reason().startsWith("reject:"), "拒答原因应带 reject: 前缀，实际=" + d6.reason());
    }

    // ==================== hnsw.iterative_scan：归一化不能改变规范值的 SQL 文本 ====================

    @Test
    void iterativeScanNullSendsNoSetAndDoesNotThrow() {
        // ⚠ 不能直接用 "不传覆盖" 来表示 null：SearchProperties 的默认值就是 relaxed_order，
        //   所以必须显式 setHnswIterativeScan(null)，才是真的 null。
        List<String> sql = semanticStatementsWithNullScan();
        assertTrue(sql.contains("set_config(hnsw.ef_search,200,true)"), "ef_search 仍应发送，实际=" + sql);
        assertFalse(sql.stream().anyMatch(s -> s.contains("hnsw.iterative_scan")),
                "null 不该 SET iterative_scan（也不能 SET 成字符串 \"null\"），实际=" + sql);
    }

    @Test
    void canonicalIterativeScanValuesProduceIdenticalSql() {
        // 逐字比对：三个规范值归一化后必须与改造前完全相同的字符串
        assertEquals(List.of("set_config(hnsw.ef_search,200,true)", "set_config(hnsw.iterative_scan,off,true)"),
                semanticStatementsWith("off"));
        assertEquals(List.of("set_config(hnsw.ef_search,200,true)", "set_config(hnsw.iterative_scan,relaxed_order,true)"),
                semanticStatementsWith("relaxed_order"));
        assertEquals(List.of("set_config(hnsw.ef_search,200,true)", "set_config(hnsw.iterative_scan,strict_order,true)"),
                semanticStatementsWith("strict_order"));
    }

    @Test
    void paddedOrUppercaseIterativeScanIsNormalizedAndApplied() {
        // 这两种值能通过 EvalTierService.validateOverrides（它 trim+lower 后比对），
        // 但改造前消费端是精确 equals —— 校验说合法、运行时静默不 SET。
        // 现在兜在消费端：无论这个值是从 API 来还是从 UPDATE eval_tier 直接写进 JSONB 的。
        assertEquals(List.of("set_config(hnsw.ef_search,200,true)", "set_config(hnsw.iterative_scan,strict_order,true)"),
                semanticStatementsWith(" Strict_Order "));
        assertEquals(List.of("set_config(hnsw.ef_search,200,true)", "set_config(hnsw.iterative_scan,strict_order,true)"),
                semanticStatementsWith("STRICT_ORDER"));
    }

    @Test
    void bogusIterativeScanIsStillIgnoredAfterNormalization() {
        // 归一化不是放行：非法值依然不 SET（否则会拼出 SET hnsw.iterative_scan = bogus 让 Pg 报错）
        List<String> sql = semanticStatementsWith("bogus");
        assertTrue(sql.contains("set_config(hnsw.ef_search,200,true)"), "ef_search 仍应发送，实际=" + sql);
        assertFalse(sql.stream().anyMatch(s -> s.contains("hnsw.iterative_scan")),
                "非法值不该被归一化放行，实际=" + sql);
    }

    // ============================== 工具 ==============================

    /** 含“第八条”与可分词词项，让结构/词面通道的双重守卫（policyIds/terms 非空）都能通过。 */
    private static SearchQuery query() {
        return new SearchQuery("第八条 进场交易 的规定", List.of(1L, 2L), List.of("进场", "交易"));
    }

    /**
     * 跑一遍语义通道，返回它实际 {@code execute()} 出去的 SET 语句（按发送顺序）。
     * <p>让 models/client 都 mock 成功，才能走到 SET 那几行；SQL 查询本身被 RecordingJdbc 吞掉。
     */
    private static List<String> semanticStatements(SearchParams params) {
        ModelConfigService models = mock(ModelConfigService.class);
        EmbeddingClient client = mock(EmbeddingClient.class);
        ModelProvider provider = mock(ModelProvider.class);

        when(models.active(ModelTypes.EMBEDDING)).thenReturn(provider);
        when(models.plainKey(any())).thenReturn("test-key");
        when(provider.getId()).thenReturn(1L);
        when(provider.getBaseUrl()).thenReturn("http://tei.test");
        when(client.embed(anyString(), anyString(), anyString())).thenReturn(new float[]{0.1f, 0.2f, 0.3f, 0.4f});

        RecordingJdbc jdbc = new RecordingJdbc();
        SemanticRecallChannel channel = new SemanticRecallChannel(jdbc, models, client, new SearchProperties(), directTxManager());
        channel.recall(query(), params.semanticTopK(), params);
        // 只看 set_config 语句；current_setting 回读由 SemanticRecallSafetyTest 单独断言。
        return jdbc.executed().stream().filter(s -> s.startsWith("set_config(")).toList();
    }

    /** 不真正开事务的 PlatformTransactionManager：让 TransactionTemplate 直接跑 callback。 */
    private static PlatformTransactionManager directTxManager() {
        PlatformTransactionManager tm = mock(PlatformTransactionManager.class);
        when(tm.getTransaction(any())).thenReturn(mock(TransactionStatus.class));
        return tm;
    }

    /** 覆盖 {@code hnswIterativeScan}（null 请用 {@link #semanticStatementsWithNullScan()}）。 */
    private static List<String> semanticStatementsWith(String iterativeScan) {
        SearchProperties props = new SearchProperties();
        return semanticStatements(SearchParams.of(props).with(Map.of("hnswIterativeScan", iterativeScan)));
    }

    /** 环境值本身为 null 的情形（默认值是 relaxed_order，所以必须显式 set 成 null）。 */
    private static List<String> semanticStatementsWithNullScan() {
        SearchProperties props = new SearchProperties();
        props.setHnswIterativeScan(null);
        return semanticStatements(SearchParams.of(props));
    }

    /**
     * 只记录、不执行的 JdbcTemplate。
     * <p>{@code queryForObject} 收 set_config / current_setting，{@code query(...)} 收 ANN SQL 并给空结果。
     */
    private static class RecordingJdbc extends JdbcTemplate {

        private final List<String> executed = new ArrayList<>();
        private int sqlCount = 0;
        private String ef = null;

        @Override
        public <T> T queryForObject(String sql, Class<T> requiredType) {
            return queryForObject(sql, requiredType, new Object[0]);
        }

        @Override
        public <T> T queryForObject(String sql, Class<T> requiredType, Object... args) {
            if (sql.contains("set_config('hnsw.ef_search'")) {
                ef = String.valueOf(args[0]);
                executed.add("set_config(hnsw.ef_search," + ef + ",true)");
            } else if (sql.contains("set_config('hnsw.iterative_scan'")) {
                executed.add("set_config(hnsw.iterative_scan," + args[0] + ",true)");
            } else if (sql.contains("current_setting('hnsw.ef_search')")) {
                executed.add("readback hnsw.ef_search");
            }
            return requiredType.cast(ef == null ? "40" : ef);
        }

        @Override
        public void execute(String sql) {
            executed.add(sql);
        }

        @Override
        public <T> List<T> query(String sql, PreparedStatementSetter pss, RowMapper<T> rowMapper) {
            sqlCount++;
            return List.of();
        }

        List<String> executed() {
            return executed;
        }

        int sqlCount() {
            return sqlCount;
        }
    }
}
