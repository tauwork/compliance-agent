package com.pcmvp.policy.structure.parser;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.pcmvp.policy.domain.Clause;
import com.pcmvp.policy.mapper.ClauseMapper;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.List;

/**
 * Phase 1 shadow 解析服务。
 *
 * <p>只读：读取 clause，返回 document_node / document_edge；
 * 不写 clause_item，不接 rebuild()。
 */
@Service
public class ShadowParseService {

    private final ClauseMapper clauseMapper;
    private final LeaseStructureParser parser;
    private final ParserProfileRegistry profiles;

    public ShadowParseService(ClauseMapper clauseMapper, LeaseStructureParser parser,
                              ParserProfileRegistry profiles) {
        this.clauseMapper = clauseMapper;
        this.parser = parser;
        this.profiles = profiles;
    }

    public ShadowParseResult parsePolicy(Long policyId) {
        return parsePolicy(policyId, null);
    }

    public ShadowParseResult parsePolicy(Long policyId, String profileCode) {
        ParserProfile profile = profiles.resolve(profileCode);
        List<Clause> clauses = clauseMapper.selectList(new LambdaQueryWrapper<Clause>()
                .eq(Clause::getPolicyId, policyId)
                .eq(Clause::getStatus, "active")
                .orderByAsc(Clause::getId));
        return parser.parsePolicy(policyId, toTexts(clauses), profile);
    }

    public ShadowParseResult parseClauses(Long policyId, List<Clause> clauses) {
        return parseClauses(policyId, clauses, null);
    }

    public ShadowParseResult parseClauses(Long policyId, List<Clause> clauses, String profileCode) {
        return parser.parsePolicy(policyId, toTexts(clauses), profiles.resolve(profileCode));
    }

    public List<ClauseText> toTexts(List<Clause> clauses) {
        List<ClauseText> out = new ArrayList<>(clauses.size());
        for (Clause c : clauses) {
            out.add(new ClauseText(c.getPolicyId(), c.getId(), c.getClauseKey(),
                    c.getClauseNo(), c.getContent()));
        }
        return out;
    }

    public ParserProfileRegistry profiles() {
        return profiles;
    }
}
