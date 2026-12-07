package com.pcmvp.ontology;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import java.util.List;
import java.util.Map;

@Service
public class OntologyService {

    private final JdbcTemplate jdbc;

    public OntologyService(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public List<Map<String, Object>> list() {
        return jdbc.queryForList("""
                SELECT o.id, o.description, o.dept, o.threshold, o.deadline,
                       c.clause_no AS "clauseNo", p.title AS "policyTitle",
                       coalesce(l.name, '未归类') AS "libraryName",
                       string_agg(DISTINCT nullif(cp.biz_stage, ''), '、') AS stages,
                       string_agg(DISTINCT nullif(cp.check_mode, ''), '、') AS modes,
                       string_agg(DISTINCT nullif(cp.bind_fields, ''), '、') AS fields
                FROM obligation o
                LEFT JOIN clause c ON c.id = o.clause_id
                LEFT JOIN policy p ON p.id = c.policy_id
                LEFT JOIN policy_library l ON l.id = p.library_id
                LEFT JOIN control_point cp ON cp.obligation_id = o.id
                GROUP BY o.id, o.description, o.dept, o.threshold, o.deadline,
                         c.clause_no, p.title, l.name
                ORDER BY l.name NULLS LAST, o.id
                """);
    }
}
