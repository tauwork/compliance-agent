package com.pcmvp.policy.eval;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.pcmvp.policy.eval.domain.EvalExperiment;
import com.pcmvp.policy.eval.domain.EvalTier;
import com.pcmvp.policy.search.SearchProperties;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.jdbc.core.JdbcTemplate;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** llm_provider_ids 三态：null=全部、{}=零个、[ids]=指定。不连真库，全用 mock。 */
class EvalLlmAxisThreeStateTest {

    @Test
    void nullMeansAllEnabledLlms() {
        Fixture f = fixture(null, true);
        List<EvalRunService.TrialSpec> specs = f.service.expandAxes(1L);

        assertEquals(3, specs.size()); // none + 2 个 enabled LLM
        assertEquals(List.of("none", "DeepSeek A", "DeepSeek B"),
                specs.stream().map(EvalRunService.TrialSpec::llmLabel).toList());
        verify(f.jdbc).queryForList(contains("SELECT id, name FROM sys_model_provider"));
    }

    @Test
    void emptyArrayMeansZeroLlmsAndDoesNotQueryProviderTable() {
        Fixture f = fixture(List.of(), true);
        List<EvalRunService.TrialSpec> specs = f.service.expandAxes(1L);

        assertEquals(1, specs.size()); // 只有 include_no_llm 的格
        assertEquals("none", specs.get(0).llmLabel());
        verify(f.jdbc, never()).queryForList(anyString());
    }

    @Test
    void emptyArrayWithoutNoLlmIsRejected() {
        Fixture f = fixture(List.of(), false);
        var e = assertThrows(org.springframework.web.server.ResponseStatusException.class,
                () -> f.service.expandAxes(1L));
        assertEquals(409, e.getStatusCode().value());
    }

    @Test
    void explicitIdsExpandOnlyThoseModels() {
        Fixture f = fixture(List.of(2L), true);
        List<EvalRunService.TrialSpec> specs = f.service.expandAxes(1L);

        assertEquals(2, specs.size()); // none + DeepSeek B
        assertEquals(List.of("none", "DeepSeek B"),
                specs.stream().map(EvalRunService.TrialSpec::llmLabel).toList());
        ArgumentCaptor<Object[]> args = ArgumentCaptor.forClass(Object[].class);
        verify(f.jdbc).queryForList(contains("WHERE id = ANY"), args.capture());
        assertTrue(String.valueOf(args.getValue()[0]).contains("2"));
    }

    // ------------------------------------------------------------------ 夹具

    private static String contains(String fragment) {
        return org.mockito.ArgumentMatchers.argThat(sql -> String.valueOf(sql).contains(fragment));
    }

    private static Fixture fixture(List<Long> llmIds, boolean includeNoLlm) {
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        when(jdbc.queryForList(contains("SELECT id, name FROM sys_model_provider")))
                .thenReturn(List.of(Map.of("id", 1L, "name", "DeepSeek A"),
                        Map.of("id", 2L, "name", "DeepSeek B")));
        when(jdbc.queryForList(contains("WHERE id = ANY"), any(Object[].class)))
                .thenAnswer(inv -> {
                    Object secondArg = inv.getArgument(1);
                    String arr = String.valueOf(secondArg);
                    List<Map<String, Object>> out = new java.util.ArrayList<>();
                    if (arr.contains("1")) {
                        out.add(Map.of("id", 1L, "name", "DeepSeek A"));
                    }
                    if (arr.contains("2")) {
                        out.add(Map.of("id", 2L, "name", "DeepSeek B"));
                    }
                    return out;
                });

        EvalExperiment exp = new EvalExperiment();
        exp.setId(1L);
        exp.setName("fixture");
        exp.setLlmProviderIds(llmIds);
        exp.setIncludeNoLlm(includeNoLlm);
        exp.setSplitFilter("dev");
        exp.setRepeat(1);
        exp.setWarmup(0);

        EvalTier tier = new EvalTier();
        tier.setCode("E1");
        tier.setName("E1");
        tier.setOverrides(Map.of("mode", "legacy"));

        EvalExperimentService experiments = mock(EvalExperimentService.class);
        when(experiments.get(1L)).thenReturn(exp);
        when(experiments.resolveTiers(exp)).thenReturn(List.of(tier));
        EvalTierService tiers = mock(EvalTierService.class);
        when(tiers.resolveEffective(any())).thenReturn(Map.of("mode", "legacy"));

        EvalRunService service = new EvalRunService(jdbc, new ObjectMapper(), tiers, experiments,
                mock(EvalGoldenSet.class), mock(ObjectProvider.class), new SearchProperties());
        return new Fixture(jdbc, service);
    }

    private record Fixture(JdbcTemplate jdbc, EvalRunService service) {
    }
}
