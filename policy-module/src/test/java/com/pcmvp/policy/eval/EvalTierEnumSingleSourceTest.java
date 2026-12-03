package com.pcmvp.policy.eval;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.pcmvp.policy.search.SearchParams;
import com.pcmvp.policy.search.SearchProperties;
import org.junit.jupiter.api.Test;
import org.springframework.web.server.ResponseStatusException;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 三个枚举白名单的<b>单源</b>断言，与 {@code SearchParamsTest.keyOrderIsSingleSourceOfTruth}
 * 同规格（{@link SearchParams#KEY_ORDER} 那一份）。
 *
 * <p>为什么必须是 {@code assertSame}：这三份白名单的危险形态不是"内容不一致"，
 * 而是"内容一致但各写一份"——两份字面量今天长得一模一样，明天有人只改了校验侧。
 * {@code assertEquals} 对这两种情形都给绿灯，只有引用相等才能证明"校验侧读的就是定义侧那一份"。
 * {@code KEY_ORDER} 收口时的变异验证已经演示过：把委托改回独立 {@code List.of(...)}，
 * 断言报错信息里两个 List 的<b>内容完全相同</b>，只有 {@code assertSame} 会红。
 *
 * <p>第二条用例守的是<b>顺序</b>：{@code EvalTierService.oneOf()} 的报错文案是
 * {@code String.join("|", 列表)}，报错直接展示给前端用户，重排列表等于悄悄改了文案。
 *
 * <p>本类放在 {@code com.pcmvp.policy.eval} 包下，是为了能访问包级可见的
 * {@code EvalTierService.ENUM_*}——它们故意不是 {@code public}：外部要"合法取值"
 * 应该去 {@link SearchParams} 拿，而不是从校验器拿一份副本。
 */
class EvalTierEnumSingleSourceTest {

    /**
     * 校验器不持有白名单，只持有定义方的引用。
     *
     * <p>三条都写在一个用例里是有意的：这三份是同一条规矩的三个实例，
     * 分开写会让人以为它们是三件独立的事，而那正是"三份拷贝"的思维方式。
     * 真红了，报错信息会直接指出是哪一份。
     */
    @Test
    void enumWhitelistsAreDelegateReferencesNotCopies() {
        assertSame(SearchParams.MODES, EvalTierService.ENUM_MODE,
                "ENUM_MODE 必须是 SearchParams.MODES 的直接委托，不能另建一份"
                        + "（否则校验侧加 legacy_v2 + hybrid() 不认识 = 校验通过、报告写 legacy、两边都不报错）");
        assertSame(SearchParams.FUSION_MODES, EvalTierService.ENUM_FUSION,
                "ENUM_FUSION 必须是 SearchParams.FUSION_MODES 的直接委托，不能另建一份"
                        + "（否则校验侧加值 + 运行侧不认识 = 校验通过、运行时静默归一化）");
        assertSame(SearchParams.GATE_MODES, EvalTierService.ENUM_GATE,
                "ENUM_GATE 必须是 SearchParams.GATE_MODES 的直接委托");
        assertSame(SearchParams.ITERATIVE_SCAN_VALUES, EvalTierService.ENUM_ITERATIVE,
                "ENUM_ITERATIVE 必须是 SearchParams.ITERATIVE_SCAN_VALUES 的直接委托");

        // 列表非空且无重复：contains 判定依赖这个形状；重复值会让报错文案出现 "off|off"
        assertEquals(2, SearchParams.MODES.size());
        assertEquals(2, SearchParams.FUSION_MODES.size());
        assertEquals(3, SearchParams.GATE_MODES.size());
        assertEquals(3, SearchParams.ITERATIVE_SCAN_VALUES.size());
        assertEquals(SearchParams.MODES.size(), SearchParams.MODES.stream().distinct().count());
        assertEquals(SearchParams.FUSION_MODES.size(), SearchParams.FUSION_MODES.stream().distinct().count());
        assertEquals(SearchParams.GATE_MODES.size(), SearchParams.GATE_MODES.stream().distinct().count());
        assertEquals(SearchParams.ITERATIVE_SCAN_VALUES.size(),
                SearchParams.ITERATIVE_SCAN_VALUES.stream().distinct().count());

        // 形象上的约束：白名单里的值必须就是 hybrid() 认的那个字面量。
        // 只断 assertSame 是不够的 —— 有人可以把 MODES 写成 List.of("legacy","hybrid_v2")，
        // 引用关系照样成立、白名单却与运行侧脱钩。
        assertTrue(SearchParams.MODES.contains(SearchParams.MODE_HYBRID));
        assertEquals("hybrid", SearchParams.MODE_HYBRID);
    }

    /**
     * 列表顺序就是报错文案顺序，逐字断言。
     *
     * <p>{@code EvalTierService} 里那三条常量收口前的字面量是
     * {@code "off|rrf"} / {@code "off|shadow|on"} / {@code "off|relaxed_order|strict_order"}，
     * 收口后必须一位不差。这里不是"测实现细节"——报错文案是给人看的接口，
     * 用户会拿这句话去搜索、去改配置，顺序变了就是接口变了。
     */
    @Test
    void rejectionMessageKeepsTheOriginalWordingAndOrder() {
        // jdbc 传 null：validateOverrides 只做键名 + 类型 + 组合约束，不碰库。
        EvalTierService svc = new EvalTierService(null, new SearchProperties(), new ObjectMapper());

        assertEquals("overrides 校验未通过：`mode` 取值非法，实际 \"bogus\"，允许 legacy|hybrid",
                reasonOf(svc, "mode"));
        assertEquals("overrides 校验未通过：`fusionMode` 取值非法，实际 \"bogus\"，允许 off|rrf",
                reasonOf(svc, "fusionMode"));
        assertEquals("overrides 校验未通过：`gateMode` 取值非法，实际 \"bogus\"，允许 off|shadow|on",
                reasonOf(svc, "gateMode"));
        assertEquals("overrides 校验未通过：`hnswIterativeScan` 取值非法，实际 \"bogus\"，"
                        + "允许 off|relaxed_order|strict_order",
                reasonOf(svc, "hnswIterativeScan"));
    }

    /** 每个合法值都必须真的通过校验（不是"只有文案对"）；顺带覆盖大小写与空格归一。 */
    @Test
    void everyWhitelistedValueIsAccepted() {
        EvalTierService svc = new EvalTierService(null, new SearchProperties(), new ObjectMapper());

        for (String v : SearchParams.MODES) {
            svc.validateOverrides(Map.of("mode", v));
        }
        for (String v : SearchParams.FUSION_MODES) {
            svc.validateOverrides(Map.of("fusionMode", v));
        }
        for (String v : SearchParams.GATE_MODES) {
            // gateMode=on 会触发组合约束（需 rerank 打开），环境默认 rerank=true，所以能过；
            // 这里只关心"枚举认不认"，组合约束另有用例覆盖。
            svc.validateOverrides(Map.of("gateMode", v));
        }
        for (String v : SearchParams.ITERATIVE_SCAN_VALUES) {
            svc.validateOverrides(Map.of("hnswIterativeScan", v));
        }

        // 校验侧与运行侧对"大小写 / 前后空格"的处理必须一致：否则 " OFF " 校验过、
        // 运行侧认不出——正是这次收口要消灭的那类静默失效。
        svc.validateOverrides(Map.of("gateMode", " SHADOW "));
        assertEquals("shadow", SearchParams.of(new SearchProperties())
                .with(Map.of("gateMode", " SHADOW ")).normalizedGateMode());
    }

    private static String reasonOf(EvalTierService svc, String key) {
        ResponseStatusException ex = assertThrows(ResponseStatusException.class,
                () -> svc.validateOverrides(Map.of(key, "bogus")),
                "非法枚举值必须 400，不能静默落库");
        return ex.getReason();
    }
}
