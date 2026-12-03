package com.pcmvp.agent.retrieval;

import com.pcmvp.policy.search.SearchParams;
import com.pcmvp.policy.search.SearchProperties;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;

/**
 * 词面通道：jieba 词项 → to_tsquery('simple') → GIN（@@）。
 * <p>search_text 只负责召回，rawScore（ts_rank_cd）只用于诊断，融合只看名次。
 */
@Component
public class LexicalRecallChannel implements RecallChannel {

    private static final Logger log = LoggerFactory.getLogger(LexicalRecallChannel.class);
    private static final Pattern SAFE = Pattern.compile("[^\\p{L}\\p{N}]+");

    private final JdbcTemplate jdbc;
    private final SearchProperties props;

    public LexicalRecallChannel(JdbcTemplate jdbc, SearchProperties props) {
        this.jdbc = jdbc;
        this.props = props;
    }

    @Override
    public String name() {
        return "lexical";
    }

    @Override
    public List<Candidate> recall(SearchQuery q, int limit) {
        return recall(q, limit, SearchParams.of(props));
    }

    /**
     * 带参数版本（理由同 {@link StructuredRecallChannel#recall(SearchQuery, int, SearchParams)}）：
     * {@code lexicalEnabled=false} 必须真的关掉词面通道，否则 E3 的"仅语义"档里词面还在投票。
     */
    public List<Candidate> recall(SearchQuery q, int limit, SearchParams params) {
        if (!params.lexicalEnabled() || q.policyIds().isEmpty() || q.terms().isEmpty()) {
            return List.of();
        }
        List<String> terms = new ArrayList<>();
        for (String t : q.terms()) {
            String safe = SAFE.matcher(t).replaceAll("");
            if (!safe.isBlank()) terms.add(safe);
        }
        if (terms.isEmpty()) return List.of();
        String tsquery = String.join(" | ", terms);
        String in = SqlSupport.in(q.policyIds().size());
        // 显式 ::regconfig / ::text：PgJDBC 会把 String 当 varchar，
        // 隐式解析 to_tsquery(unknown, varchar) 在部分驱动版本上会报 bad SQL grammar。
        String sql = """
                SELECT c.id,
                       ts_rank_cd(c.search_vector,
                                  to_tsquery('simple'::regconfig, CAST(? AS text))) AS score
                FROM policy_chunk c
                WHERE c.enabled
                  AND c.unit_type IN ('clause','table','preamble','paragraph')
                  AND c.policy_id IN (%s)
                  AND c.search_vector @@ to_tsquery('simple'::regconfig, CAST(? AS text))
                ORDER BY score DESC, c.id
                LIMIT ?
                """.formatted(in);
        try {
            int max = Math.max(1, limit);
            List<Candidate> out = jdbc.query(sql, ps -> {
                int i = 1;
                ps.setString(i++, tsquery);          // ts_rank_cd
                for (Long id : q.policyIds()) {
                    ps.setLong(i++, id);             // policy_id IN (...)
                }
                ps.setString(i++, tsquery);          // search_vector @@
                ps.setInt(i, max);                   // LIMIT
            }, (rs, i) -> new Candidate(rs.getLong("id"), name(), i + 1, rs.getDouble("score")));
            return out;
        } catch (RuntimeException e) {
            // tsquery 语法/索引异常不应该让问答 500
            Throwable root = e;
            while (root.getCause() != null && root.getCause() != root) root = root.getCause();
            log.warn("lexical channel failed: {} (tsquery={})", root.getMessage(), tsquery);
            log.debug("lexical channel stack", e);
            return List.of();
        }
    }
}
