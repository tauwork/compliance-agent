package com.pcmvp.policy.eval;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.pcmvp.policy.search.SearchProperties;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.jdbc.core.JdbcTemplate;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * 防退化：JDBC 返回的 JSONB 列可能是 PGobject。若原样返回，Jackson 会序列化成
 * {@code {"type":"jsonb","value":"..."}} 壳对象，报告分组拿 verdict 重新聚合时
 * by_experiment / by_llm / by_cell 全部变 null。caseResults 必须取出 value 再反序列化。
 */
class EvalCaseResultsJsonbTest {

    @Test
    void caseResultsUnwrapsPgJsonbInsteadOfExposingTypeValueShell() {
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        Map<String, Object> row = new LinkedHashMap<>();
        row.put("case_row_id", 1L);
        row.put("trial_id", 1L);
        row.put("verdict", new PGobject("{\"id\":\"D01\",\"cat\":\"field\",\"hitAt1\":true}"));
        row.put("sources", new PGobject("[{\"clauseNo\":\"第九条\"}]"));
        when(jdbc.queryForList(anyString(), any(Object[].class))).thenReturn(List.of(row));

        EvalRunService service = new EvalRunService(jdbc, new ObjectMapper(),
                mock(EvalTierService.class), mock(EvalExperimentService.class),
                mock(EvalGoldenSet.class), mock(ObjectProvider.class), new SearchProperties());

        Map<String, Object> out = service.caseResults(1L).get(0);

        assertEquals(Map.of("id", "D01", "cat", "field", "hitAt1", true), out.get("verdict"),
                "verdict 必须是解析后的对象，不能是 {type,value} 壳");
        assertEquals(List.of(Map.of("clauseNo", "第九条")), out.get("sources"),
                "sources 必须是解析后的数组，不能是 {type,value} 壳");
    }

    /** 只复现 PGobject 的鸭子类型：类名含 PGobject 且有 getValue():String。 */
    static final class PGobject {
        private final String value;

        PGobject(String value) {
            this.value = value;
        }

        public String getValue() {
            return value;
        }
    }
}
