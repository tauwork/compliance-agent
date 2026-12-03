package com.pcmvp.policy.eval;

import com.pcmvp.policy.eval.domain.EvalExperiment;
import com.pcmvp.policy.eval.domain.EvalTier;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.server.ResponseStatusException;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * 防退化：显式选择档位时，resolveTiers 必须保留 eval_tier.overrides。
 *
 * <p>曾经的实现另写了一份 SELECT 却漏掉 {@code setOverrides}，于是 E1–E6 全部拿到
 * null overrides，{@code resolveEffective} 回落到环境默认值（SEARCH_MODE=legacy），
 * 六个档位跑出完全相同的"假基线"，不报错、不告警。
 */
class EvalExperimentResolveTiersTest {

    @Test
    void explicitCodesKeepOverridesAndDeclarationOrder() {
        EvalTier e1 = tier("E1", Map.of("mode", "legacy"));
        EvalTier e4 = tier("E4", Map.of("mode", "hybrid", "semanticEnabled", true));
        EvalTierService tiers = mock(EvalTierService.class);
        // list() 按 sort_order 返回 E1、E4；实验声明顺序是 E4、E1，必须按声明顺序还原。
        when(tiers.list(Boolean.TRUE)).thenReturn(List.of(e1, e4));

        EvalExperiment exp = new EvalExperiment();
        exp.setName("explicit");
        exp.setExperimentCodes(List.of("E4", "E1"));

        List<EvalTier> out = new EvalExperimentService(mock(JdbcTemplate.class), tiers).resolveTiers(exp);

        assertEquals(List.of("E4", "E1"), out.stream().map(EvalTier::getCode).toList());
        assertEquals("hybrid", out.get(0).getOverrides().get("mode"),
                "显式选择的档位必须带上自己的 overrides，否则会静默回落到环境默认值");
        assertEquals("legacy", out.get(1).getOverrides().get("mode"));
    }

    @Test
    void disabledOrMissingCodeIsRejectedNotSilentlyDropped() {
        EvalTierService tiers = mock(EvalTierService.class);
        when(tiers.list(Boolean.TRUE)).thenReturn(List.of(tier("E1", Map.of("mode", "legacy"))));

        EvalExperiment exp = new EvalExperiment();
        exp.setName("missing");
        exp.setExperimentCodes(List.of("E1", "E6"));

        ResponseStatusException e = assertThrows(ResponseStatusException.class,
                () -> new EvalExperimentService(mock(JdbcTemplate.class), tiers).resolveTiers(exp));
        assertEquals(HttpStatus.CONFLICT, e.getStatusCode());
    }

    @Test
    void nullCodesResolveToAllEnabledTiers() {
        EvalTierService tiers = mock(EvalTierService.class);
        List<EvalTier> all = List.of(tier("E1", Map.of("mode", "legacy")),
                tier("E4", Map.of("mode", "hybrid")));
        when(tiers.list(Boolean.TRUE)).thenReturn(all);

        EvalExperiment exp = new EvalExperiment();
        exp.setName("all");
        exp.setExperimentCodes(null);

        List<EvalTier> out = new EvalExperimentService(mock(JdbcTemplate.class), tiers).resolveTiers(exp);
        assertEquals(all, out);
    }

    private static EvalTier tier(String code, Map<String, Object> overrides) {
        EvalTier t = new EvalTier();
        t.setCode(code);
        t.setOverrides(overrides);
        t.setEnabled(true);
        return t;
    }
}
