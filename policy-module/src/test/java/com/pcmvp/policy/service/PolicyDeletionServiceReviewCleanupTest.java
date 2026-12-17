package com.pcmvp.policy.service;

import com.baomidou.mybatisplus.core.conditions.Wrapper;
import com.pcmvp.policy.audit.PolicyAudit;
import com.pcmvp.policy.domain.Policy;
import com.pcmvp.policy.ingest.SourceFileStorage;
import com.pcmvp.policy.mapper.PolicyMapper;
import com.pcmvp.policy.mapper.PolicySourceFileMapper;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.jdbc.core.JdbcTemplate;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/** 删除政策前必须先清掉引用该政策规则/条款的 rule_review，避免留下悬空待办。 */
class PolicyDeletionServiceReviewCleanupTest {

    record SqlCall(String sql, Object[] args) {}

    static class RecordingJdbc extends JdbcTemplate {
        final List<SqlCall> updates = new ArrayList<>();

        @Override
        public int update(String sql, Object... args) {
            updates.add(new SqlCall(sql, args));
            return 1;
        }

        @Override
        public <T> List<T> queryForList(String sql, Class<T> elementType, Object... args) {
            return List.of();
        }

        @Override
        public <T> T queryForObject(String sql, Class<T> requiredType, Object... args) {
            return requiredType.cast(0L);
        }
    }

    @SuppressWarnings("unchecked")
    @Test
    void deletesRuleReviewsBeforeDeletingRules() {
        PolicyMapper policies = mock(PolicyMapper.class);
        PolicySourceFileMapper sources = mock(PolicySourceFileMapper.class);
        ObjectProvider<PolicyAudit> audit = mock(ObjectProvider.class);
        when(audit.getIfAvailable()).thenReturn(null);
        when(sources.selectList(any(Wrapper.class))).thenReturn(List.of());
        Policy policy = new Policy();
        policy.setId(2L);
        policy.setTitle("测试政策");
        when(policies.selectById(2L)).thenReturn(policy);

        RecordingJdbc jdbc = new RecordingJdbc();
        new PolicyDeletionService(policies, sources, jdbc, mock(SourceFileStorage.class), audit).delete(2L, 9L);

        int reviewIdx = -1;
        int ruleIdx = -1;
        for (int i = 0; i < jdbc.updates.size(); i++) {
            String sql = jdbc.updates.get(i).sql();
            if (sql.contains("DELETE FROM rule_review")) reviewIdx = i;
            if (sql.contains("DELETE FROM rule r USING clause")) ruleIdx = i;
        }
        assertTrue(reviewIdx >= 0, "应执行 rule_review 清理");
        assertTrue(ruleIdx >= 0, "应执行 rule 清理");
        assertTrue(reviewIdx < ruleIdx, "rule_review 清理必须先于规则删除");

        SqlCall call = jdbc.updates.get(reviewIdx);
        assertTrue(call.sql().contains("rv.policy_id = ?"));
        assertTrue(call.sql().contains("rv.clause_id IN"));
        assertFalse(call.sql().contains("ON DELETE"));
        assertArrayEquals(new Object[]{2L, 2L, 2L, "D-2-%"}, call.args());
    }
}
