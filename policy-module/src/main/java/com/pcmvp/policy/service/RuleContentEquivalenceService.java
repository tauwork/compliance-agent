package com.pcmvp.policy.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.pcmvp.llm.DeepSeekClient;
import com.pcmvp.policy.domain.RuleContentEquivalence;
import com.pcmvp.policy.mapper.RuleContentEquivalenceMapper;
import com.pcmvp.rule.service.ContentEquivalence;
import com.pcmvp.rule.service.RuleCanonical;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * 合并判定的内容等价判定：同材料名下两条应写明内容交给模型判语义等价，
 * 结论按对称文本对落库缓存，重启后仍稳定；模型不可用或判定失败不写缓存并按不等价退化。
 */
@Service
public class RuleContentEquivalenceService implements ContentEquivalence {

    private static final Logger log = LoggerFactory.getLogger(RuleContentEquivalenceService.class);

    static final String PURPOSE = "content_equivalence";
    static final String MATERIAL_PURPOSE = "material_equivalence";
    private static final String EQUIVALENT = "EQUIVALENT";
    private static final String NOT_EQUIVALENT = "NOT_EQUIVALENT";
    private static final String UNCERTAIN = "UNCERTAIN";
    private static final int MAX_RATIONALE = 500;

    private final RuleContentEquivalenceMapper mapper;
    private final DeepSeekClient llm;
    private final ObjectMapper om = new ObjectMapper();

    public RuleContentEquivalenceService(RuleContentEquivalenceMapper mapper, DeepSeekClient llm) {
        this.mapper = mapper;
        this.llm = llm;
    }

    @Override
    public boolean equivalent(String material, String leftContent, String rightContent) {
        Pair pair = normalized(material, leftContent, rightContent);
        if (pair == null) return false;
        if (pair.left().equals(pair.right())) return true;
        RuleContentEquivalence cached = find(pair.key());
        if (cached != null) return EQUIVALENT.equals(cached.getVerdict());
        if (!llmConfigured()) return false;
        Verdict verdict = judge(List.of(pair)).get(pair.key());
        if (verdict == null) return false;
        persist(pair, verdict);
        return verdict.equivalent();
    }

    @Override
    public boolean materialEquivalent(String leftMaterial, String rightMaterial) {
        String a = trim(leftMaterial);
        String b = trim(rightMaterial);
        if (a.equals(b)) return true;
        MaterialPair pair = normalizedMaterial(a, b);
        if (pair == null) return false;
        RuleContentEquivalence cached = find(pair.key());
        if (cached != null) return EQUIVALENT.equals(cached.getVerdict());
        if (!llmConfigured()) return false;
        Verdict verdict = judgeMaterials(List.of(pair)).get(pair.key());
        if (verdict == null) return false;
        persistMaterial(pair, verdict);
        return verdict.equivalent();
    }

    @Override
    public void prefetchMaterials(List<MaterialQuery> queries) {
        if (queries == null || queries.isEmpty()) return;
        Map<String, MaterialPair> distinct = new LinkedHashMap<>();
        for (MaterialQuery query : queries) {
            if (query == null) continue;
            MaterialPair pair = normalizedMaterial(query.leftMaterial(), query.rightMaterial());
            if (pair == null) continue;
            distinct.putIfAbsent(pair.key(), pair);
        }
        if (distinct.isEmpty()) return;
        Set<String> cached = findKeys(distinct.keySet());
        Map<String, MaterialPair> misses = new LinkedHashMap<>();
        for (Map.Entry<String, MaterialPair> entry : distinct.entrySet()) {
            if (!cached.contains(entry.getKey())) misses.put(entry.getKey(), entry.getValue());
        }
        if (misses.isEmpty() || !llmConfigured()) return;
        Map<String, Verdict> verdicts = judgeMaterials(new ArrayList<>(misses.values()));
        for (Map.Entry<String, MaterialPair> entry : misses.entrySet()) {
            Verdict verdict = verdicts.get(entry.getKey());
            if (verdict != null) persistMaterial(entry.getValue(), verdict);
        }
    }

    @Override
    public void prefetch(List<Query> queries) {
        if (queries == null || queries.isEmpty()) return;
        Map<String, Pair> distinct = new LinkedHashMap<>();
        for (Query query : queries) {
            if (query == null) continue;
            Pair pair = normalized(query.material(), query.leftContent(), query.rightContent());
            if (pair == null || pair.left().equals(pair.right())) continue;
            distinct.putIfAbsent(pair.key(), pair);
        }
        if (distinct.isEmpty()) return;
        Set<String> cached = findKeys(distinct.keySet());
        Map<String, Pair> misses = new LinkedHashMap<>();
        for (Map.Entry<String, Pair> entry : distinct.entrySet()) {
            if (!cached.contains(entry.getKey())) misses.put(entry.getKey(), entry.getValue());
        }
        if (misses.isEmpty() || !llmConfigured()) return;
        Map<String, Verdict> verdicts = judge(new ArrayList<>(misses.values()));
        for (Map.Entry<String, Pair> entry : misses.entrySet()) {
            Verdict verdict = verdicts.get(entry.getKey());
            if (verdict != null) persist(entry.getValue(), verdict);
        }
    }

    private Pair normalized(String material, String leftContent, String rightContent) {
        String m = material == null ? "" : material.trim();
        String a = leftContent == null ? "" : leftContent.trim();
        String b = rightContent == null ? "" : rightContent.trim();
        if (m.isEmpty() || a.isEmpty() || b.isEmpty()) return null;
        if (a.compareTo(b) > 0) {
            String tmp = a;
            a = b;
            b = tmp;
        }
        String key = RuleCanonical.fingerprint("ceq", m, a, b);
        return new Pair(key, m, a, b);
    }

    private MaterialPair normalizedMaterial(String leftMaterial, String rightMaterial) {
        String a = trim(leftMaterial);
        String b = trim(rightMaterial);
        if (a.isEmpty() || b.isEmpty() || a.equals(b)) return null;
        if (a.compareTo(b) > 0) {
            String tmp = a;
            a = b;
            b = tmp;
        }
        String key = RuleCanonical.fingerprint("meq", a, b);
        return new MaterialPair(key, a, b);
    }

    private static String trim(String value) {
        return value == null ? "" : value.trim();
    }

    private RuleContentEquivalence find(String pairKey) {
        try {
            return mapper.selectOne(new LambdaQueryWrapper<RuleContentEquivalence>()
                    .eq(RuleContentEquivalence::getPairKey, pairKey)
                    .last("LIMIT 1"));
        } catch (Exception e) {
            log.warn("content equivalence cache read failed key={} reason={}", pairKey, e.getMessage());
            return null;
        }
    }

    private Set<String> findKeys(Set<String> pairKeys) {
        if (pairKeys == null || pairKeys.isEmpty()) return Set.of();
        try {
            List<RuleContentEquivalence> rows = mapper.selectList(new LambdaQueryWrapper<RuleContentEquivalence>()
                    .in(RuleContentEquivalence::getPairKey, pairKeys));
            if (rows == null) return Set.of();
            return rows.stream().map(RuleContentEquivalence::getPairKey).collect(Collectors.toSet());
        } catch (Exception e) {
            log.warn("content equivalence cache batch read failed size={} reason={}", pairKeys.size(), e.getMessage());
            return Set.of();
        }
    }

    private boolean llmConfigured() {
        try {
            return llm != null && llm.isConfigured();
        } catch (Exception e) {
            return false;
        }
    }

    /** 一次调用判定多组文本对；未返回或解析失败的组不落缓存，下次重试。 */
    private Map<String, Verdict> judge(List<Pair> pairs) {
        Map<String, Verdict> out = new LinkedHashMap<>();
        if (pairs == null || pairs.isEmpty()) return out;
        try {
            ArrayNode input = om.createArrayNode();
            Map<Integer, Pair> byId = new LinkedHashMap<>();
            int id = 1;
            for (Pair pair : pairs) {
                ObjectNode node = input.addObject();
                node.put("id", id);
                node.put("material", pair.material());
                node.put("a", pair.left());
                node.put("b", pair.right());
                byId.put(id, pair);
                id++;
            }
            String system = "你是规则条件的语义等价判定器。所有判断只依据输入文本，不猜测未提供的信息。"
                    + "只输出一个 JSON 对象，不输出解释、不输出 Markdown。";
            StringBuilder user = new StringBuilder();
            user.append("判断下列每组「应载明内容」是否语义等价：即两项要求是否指向同一项应写明内容。\n");
            user.append("只看语义是否等价，不要求字面一致；仅相关、近义但对象/范围/标准实质不同的判 NOT_EQUIVALENT；")
                    .append("无法确定判 UNCERTAIN，不要猜。\n");
            user.append("每组给出不超过 40 字的理由。\n");
            user.append("输入：\n").append(om.writeValueAsString(input)).append('\n');
            user.append("只输出一个 JSON 对象：{\"results\":[{\"id\":1,\"verdict\":\"EQUIVALENT|NOT_EQUIVALENT|UNCERTAIN\",\"reason\":\"...\"}]}");
            String raw = llm.chat(PURPOSE, system, user.toString());
            return parseVerdicts(raw, rid -> {
                Pair pair = byId.get(rid);
                return pair == null ? null : pair.key();
            });
        } catch (Exception e) {
            log.warn("content equivalence judge failed: {}", e.getMessage());
        }
        return out;
    }

    /** 一次调用判定多组材料名对；未返回或解析失败的组不落缓存，下次重试。 */
    private Map<String, Verdict> judgeMaterials(List<MaterialPair> pairs) {
        Map<String, Verdict> out = new LinkedHashMap<>();
        if (pairs == null || pairs.isEmpty()) return out;
        try {
            ArrayNode input = om.createArrayNode();
            Map<Integer, MaterialPair> byId = new LinkedHashMap<>();
            int id = 1;
            for (MaterialPair pair : pairs) {
                ObjectNode node = input.addObject();
                node.put("id", id);
                node.put("a", pair.left());
                node.put("b", pair.right());
                byId.put(id, pair);
                id++;
            }
            String system = "你是规则条件的语义等价判定器。所有判断只依据输入文本，不猜测未提供的信息。"
                    + "只输出一个 JSON 对象，不输出解释、不输出 Markdown。";
            StringBuilder user = new StringBuilder();
            user.append("判断下列每组「申报材料名称」是否指同一份材料：即两项要求提交/载明的材料是否同一材料。\n");
            user.append("只看材料本身是否相同，允许措辞、修饰词或指称详略不同；主体、标的或用途实质不同判 NOT_EQUIVALENT；")
                    .append("无法确定判 UNCERTAIN，不要猜。\n");
            user.append("每组给出不超过 40 字的理由。\n");
            user.append("输入：\n").append(om.writeValueAsString(input)).append('\n');
            user.append("只输出一个 JSON 对象：{\"results\":[{\"id\":1,\"verdict\":\"EQUIVALENT|NOT_EQUIVALENT|UNCERTAIN\",\"reason\":\"...\"}]}");
            String raw = llm.chat(MATERIAL_PURPOSE, system, user.toString());
            return parseVerdicts(raw, rid -> {
                MaterialPair pair = byId.get(rid);
                return pair == null ? null : pair.key();
            });
        } catch (Exception e) {
            log.warn("material equivalence judge failed: {}", e.getMessage());
        }
        return out;
    }

    private Map<String, Verdict> parseVerdicts(String raw, java.util.function.IntFunction<String> keyOf) {
        Map<String, Verdict> out = new LinkedHashMap<>();
        if (raw == null || raw.isBlank() || raw.startsWith("[LLM_UNAVAILABLE]")) return out;
        JsonNode root = parseJson(raw);
        if (root == null) {
            log.warn("equivalence: LLM 返回非 JSON，本次按不等价退化");
            return out;
        }
        JsonNode results = root.isArray() ? root : root.path("results");
        if (!results.isArray()) return out;
        for (JsonNode item : results) {
            String key = keyOf.apply(item.path("id").asInt(-1));
            if (key == null) continue;
            String verdict = item.path("verdict").asText("").trim().toUpperCase(Locale.ROOT);
            if (!EQUIVALENT.equals(verdict) && !NOT_EQUIVALENT.equals(verdict) && !UNCERTAIN.equals(verdict)) {
                verdict = UNCERTAIN;
            }
            out.put(key, new Verdict(verdict, item.path("reason").asText("").trim()));
        }
        return out;
    }

    private static JsonNode parseJson(String raw) {
        String s = raw.trim();
        int start = s.indexOf('{');
        int end = s.lastIndexOf('}');
        if (start >= 0 && end > start) {
            try {
                return new ObjectMapper().readTree(s.substring(start, end + 1));
            } catch (Exception ignore) {
                // 继续尝试数组形态
            }
        }
        start = s.indexOf('[');
        end = s.lastIndexOf(']');
        if (start >= 0 && end > start) {
            try {
                return new ObjectMapper().readTree(s.substring(start, end + 1));
            } catch (Exception ignore) {
                return null;
            }
        }
        return null;
    }

    private void persist(Pair pair, Verdict verdict) {
        RuleContentEquivalence row = new RuleContentEquivalence();
        row.setPairKey(pair.key());
        row.setMaterialName(pair.material());
        row.setContentA(pair.left());
        row.setContentB(pair.right());
        row.setVerdict(verdict.value());
        String rationale = verdict.reason();
        row.setRationale(rationale != null && rationale.length() > MAX_RATIONALE
                ? rationale.substring(0, MAX_RATIONALE) : rationale);
        row.setCreatedAt(LocalDateTime.now());
        insertRow(row);
    }

    /** 材料名等价与内容等价共用缓存表，按 pairKey 前缀（meq / ceq）隔离。 */
    private void persistMaterial(MaterialPair pair, Verdict verdict) {
        RuleContentEquivalence row = new RuleContentEquivalence();
        row.setPairKey(pair.key());
        row.setMaterialName(pair.left());
        row.setContentA(pair.left());
        row.setContentB(pair.right());
        row.setVerdict(verdict.value());
        String rationale = verdict.reason();
        row.setRationale(rationale != null && rationale.length() > MAX_RATIONALE
                ? rationale.substring(0, MAX_RATIONALE) : rationale);
        row.setCreatedAt(LocalDateTime.now());
        insertRow(row);
    }

    private void insertRow(RuleContentEquivalence row) {
        try {
            mapper.insert(row);
        } catch (DuplicateKeyException e) {
            log.debug("equivalence cache already exists key={}", row.getPairKey());
        } catch (Exception e) {
            log.warn("equivalence cache save failed key={} reason={}", row.getPairKey(), e.getMessage());
        }
    }

    private record Pair(String key, String material, String left, String right) {
    }

    private record MaterialPair(String key, String left, String right) {
    }

    private record Verdict(String value, String reason) {
        boolean equivalent() {
            return EQUIVALENT.equals(value);
        }
    }
}
