package com.pcmvp.policy.search;

import com.pcmvp.policy.eval.EvalTierService;
import org.junit.jupiter.api.Test;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@link SearchParams#asMap()} 的契约：18 键全量、键序唯一来源、<b>可往返</b>。
 *
 * <p>为什么往返是硬要求：执行器要用 {@code asMap()} 把"这一题实际生效的参数"落
 * {@code eval_case_result}，审计再拿这份 JSON 去复现。如果 {@code with(asMap())} 不等价于原对象，
 * 那么"落库的参数"与"真正跑的参数"就是两份东西——报告会看起来完整，实际不可复现。
 */
class SearchParamsTest {

    @Test
    void asMapHasAllKeysInAllowedOrder() {
        SearchProperties p = new SearchProperties();
        Map<String, Object> m = SearchParams.of(p).asMap();

        assertEquals(18, m.size(), "asMap 必须是 18 键全量，少了就是漏字段");
        assertEquals(SearchParams.KEY_ORDER, List.copyOf(m.keySet()),
                "键序必须直接来自 SearchParams.KEY_ORDER；本类不得再抄一份顺序");
        assertInstanceOf(LinkedHashMap.class, m, "必须是有序 Map，否则落库后键序随机");
    }

    /**
     * 18 键的定义只有一处：{@code SearchParams.KEY_ORDER}。
     * {@code EvalTierService.ALLOWED_ORDER} / {@code ALLOWED} 必须是同一对象的委托。
     *
     * <p>用 {@code assertSame} 而不是 {@code assertEquals}：相等还不够，必须是<b>同一个引用</b>，
     * 否则"两份内容相同但各自独立的常量"照样会漂移——改一处忘一处，而报错文案与落库键序
     * 从此各说各话。
     */
    @Test
    void keyOrderIsSingleSourceOfTruth() {
        assertSame(SearchParams.KEY_ORDER, EvalTierService.ALLOWED_ORDER,
                "EvalTierService.ALLOWED_ORDER 必须是 SearchParams.KEY_ORDER 的直接委托，不能另建一份");
        assertSame(SearchParams.KEYS, EvalTierService.ALLOWED,
                "EvalTierService.ALLOWED 必须是 SearchParams.KEYS 的直接委托");
        assertEquals(18, SearchParams.KEY_ORDER.size());
        assertEquals(18, SearchParams.KEYS.size());
    }

    @Test
    void asMapKeepsJsonFriendlyValueTypes() {
        SearchProperties p = new SearchProperties();
        Map<String, Object> m = SearchParams.of(p).asMap();

        // 与 with() 接受的类型对齐：布尔 Boolean、int Integer、gateThreshold Double、字符串原样。
        // 类型跑偏的后果是 with(asMap()) 抛异常，或者 Jackson 序列化出 1L / 0.35000000000000003 之类。
        assertInstanceOf(Boolean.class, m.get("lexicalEnabled"), "boolean 组件必须落成 Boolean");
        assertInstanceOf(Integer.class, m.get("rrfK"), "int 组件必须落成 Integer（不是 Long）");
        assertInstanceOf(Double.class, m.get("gateThreshold"), "gateThreshold 必须是 Double");
        assertInstanceOf(String.class, m.get("mode"));
        assertInstanceOf(String.class, m.get("hnswIterativeScan"));
    }

    @Test
    void roundTripFromEnvironmentDefaults() {
        SearchProperties p = new SearchProperties();
        SearchParams before = SearchParams.of(p);
        SearchParams after = before.with(before.asMap());

        assertEquals(before, after, "环境默认值往返后必须相等（record 逐组件 equals）");
    }

    /**
     * 关键用例：归一化过的值往返后必须<b>原样保留</b>。
     *
     * <p>如果 {@code asMap()} 返回的是 {@code normalizedGateMode()} 而不是 {@code gateMode()}，
     * 这里就会从 {@code " SHADOW "} 变成 {@code "shadow"} —— 值看着"更干净"，但往返断了，
     * 且落库的参数与当时配置的不再是同一个字符串。
     */
    @Test
    void roundTripPreservesRawValuesNotNormalizedOnes() {
        SearchProperties p = new SearchProperties();
        Map<String, Object> overrides = new LinkedHashMap<>();
        overrides.put("gateMode", " SHADOW ");
        overrides.put("gateThreshold", 0.05);
        overrides.put("partsPerChunkFactor", 7);

        SearchParams before = SearchParams.of(p).with(overrides);

        // 前置：消费点确实按归一化后的语义工作
        assertEquals("shadow", before.normalizedGateMode(), "消费端应把 \" SHADOW \" 归一成 shadow");

        Map<String, Object> m = before.asMap();
        assertEquals(" SHADOW ", m.get("gateMode"),
                "asMap 必须原样返回 \" SHADOW \"：归一化是消费点的事，落库要存当时配置的原文");
        assertEquals(0.05, m.get("gateThreshold"));
        assertEquals(7, m.get("partsPerChunkFactor"));

        SearchParams after = before.with(m);
        assertEquals(before, after, "含未归一化字符串的往返必须相等");
        assertEquals(" SHADOW ", after.gateMode(), "往返不得把原始值洗掉");
        assertEquals("shadow", after.normalizedGateMode(), "往返后归一化语义不变");
    }

    @Test
    void roundTripSurvivesAllEighteenKeysOverridden() {
        SearchProperties p = new SearchProperties();
        Map<String, Object> all = new LinkedHashMap<>();
        all.put("mode", "hybrid");
        all.put("lexicalEnabled", false);
        all.put("semanticEnabled", true);
        all.put("structuredEnabled", false);
        all.put("fusionMode", "off");
        all.put("rerankEnabled", true);
        all.put("gateMode", "on");
        all.put("gateThreshold", 0.95);          // 上界，validateOverrides 也收
        all.put("gateRequireIntentUnmatchable", false);
        all.put("rrfK", 17);
        all.put("topK", 21);
        all.put("lexicalTopK", 23);
        all.put("semanticTopK", 25);
        all.put("structuredTopK", 27);
        all.put("rerankTopK", 29);
        all.put("partsPerChunkFactor", 3);
        all.put("hnswEfSearch", 333);
        all.put("hnswIterativeScan", "strict_order");

        SearchParams before = SearchParams.of(p).with(all);
        SearchParams after = before.with(before.asMap());

        assertEquals(before, after, "18 键全部覆盖时往返仍必须相等");
        assertEquals(all.keySet(), before.asMap().keySet(), "键集合必须与 ALLOWED_ORDER 完全一致");
        assertTrue(before.hybrid(), "mode=hybrid 必须被判为 hybrid 路径");
    }

    @Test
    void asMapIsNotTheNormalizedView() {
        // 反向确认：原始值与归一化值是两个不同的东西，不能混用
        SearchProperties p = new SearchProperties();
        SearchParams s = SearchParams.of(p).with(Map.of("gateMode", " OFF "));
        assertEquals("off", s.normalizedGateMode());
        assertEquals(" OFF ", s.asMap().get("gateMode"));
        assertNotEquals(s.normalizedGateMode(), s.asMap().get("gateMode"));
    }

    /**
     * {@code hybrid()} 的逐输入行为表（7 行）。
     *
     * <p>这里<b>故意不拿 {@code SearchProperties.hybrid()} 做参照</b>：那个方法已经从
     * {@code SearchProperties} 删掉了（语义只留 {@code SearchParams} 一份），拿它当基准就等于
     * 让测试依赖一份本该消失的实现。行为改为<b>显式固化在表里</b>：
     * 每一行都是"输入 → 期望"，谁改语义谁改表，改动会被 review 看见。
     *
     * <p>{@code null} 与空串必须 false（不是 NPE、也不是 true）：
     * {@code mode} 是 record 组件，{@link SearchParams#of(SearchProperties)} 只做复制，
     * 环境变量缺省/测试显式 set null 都会让它是 null。
     * 把实现"顺手简化"成 {@code MODE_HYBRID.equalsIgnoreCase(mode.trim())} 会 NPE，
     * 简化成 {@code MODE_HYBRID.equals(mode)} 会在 {@code " HYBRID "} / {@code "Hybrid"} 上变 false。
     */
    @Test
    void hybridBehaviorTable() {
        // {输入, 期望}
        Object[][] cases = {
                {null, false},
                {" HYBRID ", true},
                {"Hybrid", true},
                {"hybrid", true},
                {"legacy", false},
                {"", false},
                {"hybridx", false},
        };
        for (Object[] c : cases) {
            SearchProperties p = new SearchProperties();
            p.setMode((String) c[0]);
            assertEquals(c[1], SearchParams.of(p).hybrid(),
                    "mode=\"" + c[0] + "\" 时 hybrid() 必须是 " + c[1]);
        }

        // 白名单常量与选择器必须指同一个字面量：MODES 里没有 hybrid，hybrid() 就永远返回 false
        assertTrue(SearchParams.MODES.contains(SearchParams.MODE_HYBRID));
        assertTrue(SearchParams.MODES.contains(SearchParams.MODE_LEGACY));
    }

    /** {@code resolvedView()} 必须是"实际生效值"，且每个值都来自现成的派生方法。 */
    @Test
    void resolvedViewReportsActualEffectiveValues() {
        SearchProperties p = new SearchProperties();

        Map<String, Object> hybrid = SearchParams.of(p)
                .with(Map.of("mode", " HYBRID ", "gateMode", " shadow ", "fusionMode", "RRF",
                        "hnswIterativeScan", " Strict_Order "))
                .resolvedView();
        assertEquals("hybrid", hybrid.get("path"));
        assertEquals("shadow", hybrid.get("gateMode"));
        assertEquals(true, hybrid.get("fusionModeIsRrf"));
        assertEquals("strict_order", hybrid.get("hnswIterativeScan"));

        // 非法值：运行时按 off 跑（normalizedGateMode 兜底）、iterative_scan 干脆不 SET，
        // resolvedView 必须如实反映"实际生效"，而不是抄原文
        Map<String, Object> bogus = SearchParams.of(p)
                .with(Map.of("gateMode", "bogus", "fusionMode", "off", "hnswIterativeScan", "bogus"))
                .resolvedView();
        assertEquals("off", bogus.get("gateMode"));
        assertEquals(false, bogus.get("fusionModeIsRrf"));
        assertNull(bogus.get("hnswIterativeScan"),
                "非法 iterative_scan 运行时不 SET，resolved 必须是 null（= 用会话默认），不能透传 bogus");
        assertEquals("legacy", bogus.get("path"), "环境默认 mode=legacy");

        assertEquals(4, hybrid.size(), "resolved 只列原文≠生效值的四个键；多列会让读者以为其余键也会被归一化");
    }

    /**
     * {@code normalizedHnswIterativeScan()} 的返回值就是"实际会被 SET 的值"：
     * 三个规范值归一后原样，非法值返回 {@code null}（= 不 SET）。
     *
     * <p>这个方法同时供给 {@code SemanticRecallChannel} 与 {@code resolvedView()}，
     * 所以它一旦退化，通道行为与审计记录会同时错——变异验证就是打这一条。
     */
    @Test
    void normalizedHnswIterativeScanIsTheAppliedValue() {
        SearchProperties p = new SearchProperties();

        assertEquals("off", SearchParams.of(p).with(Map.of("hnswIterativeScan", "off"))
                .normalizedHnswIterativeScan());
        assertEquals("relaxed_order", SearchParams.of(p).with(Map.of("hnswIterativeScan", " relaxed_order "))
                .normalizedHnswIterativeScan());
        assertEquals("strict_order", SearchParams.of(p).with(Map.of("hnswIterativeScan", "STRICT_ORDER"))
                .normalizedHnswIterativeScan());
        assertNull(SearchParams.of(p).with(Map.of("hnswIterativeScan", "bogus"))
                        .normalizedHnswIterativeScan(),
                "非法值必须归 null（不 SET），不能透传——否则 resolved 会声称 bogus 生效了");

        SearchProperties nullScan = new SearchProperties();
        nullScan.setHnswIterativeScan(null);
        assertNull(SearchParams.of(nullScan).normalizedHnswIterativeScan(),
                "null 必须仍是 null，不能 NPE、也不能变成字符串 \"null\"");
    }
}
