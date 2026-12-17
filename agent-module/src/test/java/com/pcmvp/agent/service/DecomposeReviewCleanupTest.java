package com.pcmvp.agent.service;

import com.pcmvp.policy.structure.semantic.SemanticLexiconRegistry;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 重新拆解清理旧草稿规则时，必须同步删除引用这些规则的 rule_review，避免悬空待办。 */
class DecomposeReviewCleanupTest {

    static class RecordingJdbc extends JdbcTemplate {
        String sql;
        Object[] args;

        @Override
        public int update(String sql, Object... args) {
            this.sql = sql;
            this.args = args;
            return 1;
        }
    }

    private final RecordingJdbc jdbc = new RecordingJdbc();
    private final DecomposeService service = new DecomposeService(
            null, null, null, null, null, null, null, null, null, null,
            null, null, null, null, null, null, null, jdbc, null, null,
            null, new SemanticLexiconRegistry("classpath:semantic-roles.yml"),
            new FieldGuideRegistry("classpath:field-guide.yml"));

    @Test
    void deletesReviewsReferencingRemovedDraftRules() {
        service.deleteRuleReviews(List.of(10L, 19L));

        String sql = jdbc.sql.replaceAll("\\s+", " ").trim();
        assertTrue(sql.startsWith("DELETE FROM rule_review"), sql);
        assertEquals(3, sql.split("IN \\(\\?,\\?\\)", -1).length - 1, sql);
        assertArrayEquals(new Object[]{10L, 19L, 10L, 19L, 10L, 19L}, jdbc.args);
    }

    @Test
    void noSqlWhenNoRuleIds() {
        service.deleteRuleReviews(List.of());
        assertEquals(null, jdbc.sql);
    }
}
