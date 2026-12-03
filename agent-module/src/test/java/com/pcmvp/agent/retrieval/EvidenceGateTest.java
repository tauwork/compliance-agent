package com.pcmvp.agent.retrieval;

import com.pcmvp.policy.search.SearchParams;
import com.pcmvp.policy.search.SearchProperties;
import org.junit.jupiter.api.Test;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class EvidenceGateTest {

    @Test
    void shadowOnlyRecords() {
        SearchProperties props = new SearchProperties();
        props.setGateMode("shadow");
        props.setGateThreshold(0.35);
        EvidenceGate gate = new EvidenceGate(props);
        SearchFeatures f = new SearchFeatures(0.1, false, false, false, true);
        EvidenceGate.Decision d = gate.decide(f, 0.1);
        assertFalse(d.reject());
        assertTrue(d.reason().startsWith("shadow:"));
    }

    @Test
    void onRejectsOnlyWhenAllConditionsMet() {
        SearchProperties props = new SearchProperties();
        props.setGateMode("on");
        props.setGateThreshold(0.35);
        EvidenceGate gate = new EvidenceGate(props);
        assertTrue(gate.decide(new SearchFeatures(0.1, false, false, false, true), 0.1).reject());
        // 短语命中则不拒答
        assertFalse(gate.decide(new SearchFeatures(0.1, true, false, false, true), 0.1).reject());
        // rerank 分高则不拒答
        assertFalse(gate.decide(new SearchFeatures(0.1, false, false, false, true), 0.9).reject());
        // 覆盖率够则不拒答
        assertFalse(gate.decide(new SearchFeatures(0.9, false, false, false, true), 0.1).reject());
    }

    @Test
    void offNeverRejects() {
        SearchProperties props = new SearchProperties();
        props.setGateMode("off");
        EvidenceGate gate = new EvidenceGate(props);
        assertFalse(gate.decide(new SearchFeatures(0, false, false, false, true), 0.0).reject());
    }

    // ===================== 带 params 的重载：E5 / E6 必须得出相反结论 =====================
    //
    // 上面三个用例走的是 2 参 decide()，它内部 of(props) 一次，验证的是"环境默认值仍生效"。
    // 下面两个走 3 参重载：同一个 gate 实例、同一份输入，只有 params 不同。
    // 这两个用例存在的理由：改造前 decide() 只读单例，E5(gate=off) 与 E6(gate=on) 会得出
    // 完全一致的结论 —— 报告上写着"跑了两档"，实际是同一套代码跑两遍。

    /** E6 形：gateMode=on、gateThreshold=0.05、rerank 分低于阈值 + 差特征 → 必须拒答。 */
    @Test
    void e6ParamsRejectWhenAllConditionsMet() {
        SearchProperties props = new SearchProperties();
        EvidenceGate gate = new EvidenceGate(props);
        SearchParams e6 = SearchParams.of(props).with(Map.of(
                "gateMode", "on",
                "gateThreshold", 0.05,
                "gateRequireIntentUnmatchable", true,
                "rerankEnabled", true));
        // coverage 0.20 < 0.67、phraseHit=false、intentUnmatchable=true、rerank 0.01 < 0.05
        SearchFeatures bad = new SearchFeatures(0.20, false, false, true, true);

        EvidenceGate.Decision d = gate.decide(bad, 0.01, e6);
        assertTrue(d.reject(), "E6 形参数下四条件全满足却没拒答：gate 的三个读取点没走 params");
        assertTrue(d.reason().startsWith("reject:"),
                "拒答原因应带 reject: 前缀，实际=" + d.reason());
        assertEquals("on", d.gateMode(), "gateMode 回显应为 on");

        // 阈值 0.05 真的被读到：rerank 分 0.90 时不应拒答
        assertFalse(gate.decide(bad, 0.90, e6).reject(),
                "rerank 分 0.90 > 阈值 0.05 却仍拒答：gateThreshold 没从 params 读");
    }

    /** E5 形：gateMode=off，同样的差输入 → 一律不拒答。 */
    @Test
    void e5ParamsNeverReject() {
        SearchProperties props = new SearchProperties();
        EvidenceGate gate = new EvidenceGate(props);
        SearchParams e5 = SearchParams.of(props).with(Map.of(
                "gateMode", "off",
                "rerankEnabled", true));
        SearchFeatures bad = new SearchFeatures(0.20, false, false, true, true);

        EvidenceGate.Decision d = gate.decide(bad, 0.01, e5);
        assertFalse(d.reject(), "E5 形（gateMode=off）不该拒答");
        assertEquals("off", d.gateMode(), "gateMode 回显应为 off");

        // 与 E6 形的对照：同一份 bad 输入，E6 拒、E5 不拒 —— 这才是"两档不同"的证据
        SearchParams e6 = SearchParams.of(props).with(Map.of(
                "gateMode", "on", "gateThreshold", 0.05, "rerankEnabled", true));
        assertTrue(gate.decide(bad, 0.01, e6).reject(),
                "E5 与 E6 对同一输入得出同一结论：说明 decide() 仍在读全局单例");
    }
}
