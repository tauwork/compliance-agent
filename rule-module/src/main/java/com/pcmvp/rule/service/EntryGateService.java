package com.pcmvp.rule.service;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.io.DefaultResourceLoader;
import org.springframework.core.io.Resource;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ResponseStatusException;
import org.yaml.snakeyaml.Yaml;

import java.io.InputStream;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 通用入口门禁：读取 entry-requirements.yml 的声明式域配置，
 * 按条件匹配上下文、校验必传附件槽位。预审提交与单据审核入口共用。
 *
 * <p>门禁只认配置中的 field 条件与槽位 key，不出现任何业务字段名特判，
 * 配置里不出现政策 ID、条款号、规则 code。
 */
@Component
public class EntryGateService {

    /** 附件槽位定义。 */
    public record Slot(String key, String label) {
    }

    private record Requirement(String id, List<Map<String, Object>> when,
                               List<String> requireSlots, String message) {
    }

    private record ScenarioConfig(List<Slot> slots, List<Requirement> requirements) {
    }

    private final Map<String, ScenarioConfig> scenarios = new LinkedHashMap<>();

    public EntryGateService(
            @Value("${app.rule.entry-requirements.file:classpath:entry-requirements.yml}") String location) {
        Resource resource = new DefaultResourceLoader().getResource(location);
        if (!resource.exists()) {
            throw new IllegalStateException("entry requirements not found: " + location);
        }
        Object root;
        try (InputStream in = resource.getInputStream()) {
            root = new Yaml().load(in);
        } catch (Exception e) {
            throw new IllegalStateException("failed to load entry requirements from " + location, e);
        }
        if (!(root instanceof Map<?, ?> map) || map.isEmpty()) {
            throw new IllegalStateException("entry requirements is empty: " + location);
        }
        for (Map.Entry<?, ?> e : map.entrySet()) {
            String scenario = String.valueOf(e.getKey());
            scenarios.put(scenario, parseScenario(scenario, e.getValue()));
        }
    }

    /** 场景声明的槽位清单；未配置场景返回空列表。 */
    public List<Slot> slots(String scenario) {
        ScenarioConfig cfg = scenarios.get(scenario);
        return cfg == null ? List.of() : cfg.slots();
    }

    /** 该场景是否声明了某个合法槽位。 */
    public boolean isKnownSlot(String scenario, String slot) {
        if (slot == null || slot.isBlank()) return false;
        for (Slot s : slots(scenario)) {
            if (s.key().equals(slot)) return true;
        }
        return false;
    }

    /** 预审提交等缺少事务上下文的入口：校验前先确认槽位合法。 */
    public void requireKnownSlots(String scenario, List<String> slotKeys) {
        if (slotKeys == null) return;
        for (String key : slotKeys) {
            if (key == null || key.isBlank()) continue;
            if (!isKnownSlot(scenario, key)) {
                throw new ResponseStatusException(org.springframework.http.HttpStatus.BAD_REQUEST,
                        "不支持的附件槽位：" + key);
            }
        }
    }

    /**
     * 按配置校验入口准入：when 条件全部匹配上下文的条目，要求 availableSlots 包含其全部 requireSlots。
     *
     * @return 违规提示列表；空表示通过
     */
    public List<String> check(String scenario, Map<String, Object> context, Set<String> availableSlots) {
        ScenarioConfig cfg = scenarios.get(scenario);
        if (cfg == null) return List.of();
        Set<String> have = availableSlots == null ? Set.of() : availableSlots;
        Map<String, Object> ctx = context == null ? Map.of() : context;
        List<String> violations = new ArrayList<>();
        for (Requirement req : cfg.requirements()) {
            if (!matchesAll(req.when(), ctx)) continue;
            boolean missing = false;
            for (String slot : req.requireSlots()) {
                if (!have.contains(slot)) {
                    missing = true;
                    break;
                }
            }
            if (missing) {
                violations.add(req.message());
            }
        }
        return violations;
    }

    private ScenarioConfig parseScenario(String scenario, Object raw) {
        if (!(raw instanceof Map<?, ?> map)) {
            throw new IllegalStateException("entry requirements scenario " + scenario + " 格式非法");
        }
        List<Slot> slots = new ArrayList<>();
        Set<String> slotKeys = new LinkedHashSet<>();
        Object slotsRaw = map.get("slots");
        if (!(slotsRaw instanceof List<?> slotList) || slotList.isEmpty()) {
            throw new IllegalStateException("entry requirements scenario " + scenario + " 缺少 slots");
        }
        for (Object o : slotList) {
            if (!(o instanceof Map<?, ?> sm)) {
                throw new IllegalStateException("entry requirements scenario " + scenario + " 槽位格式非法");
            }
            String key = str(sm.get("key"));
            String label = str(sm.get("label"));
            if (key.isBlank() || label.isBlank()) {
                throw new IllegalStateException("entry requirements scenario " + scenario + " 槽位缺少 key/label");
            }
            if (!slotKeys.add(key)) {
                throw new IllegalStateException("entry requirements scenario " + scenario + " 槽位重复：" + key);
            }
            slots.add(new Slot(key, label));
        }
        List<Requirement> requirements = new ArrayList<>();
        Object reqsRaw = map.get("entryRequirements");
        if (reqsRaw instanceof List<?> reqList) {
            for (Object o : reqList) {
                if (!(o instanceof Map<?, ?> rm)) {
                    throw new IllegalStateException("entry requirements scenario " + scenario + " 准入条格式非法");
                }
                String id = str(rm.get("id"));
                String message = str(rm.get("message"));
                if (message.isBlank()) {
                    throw new IllegalStateException("entry requirements " + scenario + "/" + id + " 缺少 message");
                }
                List<Map<String, Object>> when = new ArrayList<>();
                if (rm.get("when") instanceof List<?> whenList) {
                    for (Object w : whenList) {
                        if (!(w instanceof Map<?, ?> wm)) {
                            throw new IllegalStateException("entry requirements " + scenario + "/" + id + " when 格式非法");
                        }
                        Map<String, Object> cond = new LinkedHashMap<>();
                        wm.forEach((k, v) -> cond.put(String.valueOf(k), v));
                        if (str(cond.get("field")).isBlank() || str(cond.get("op")).isBlank()) {
                            throw new IllegalStateException("entry requirements " + scenario + "/" + id + " when 缺少 field/op");
                        }
                        when.add(cond);
                    }
                }
                List<String> requireSlots = new ArrayList<>();
                if (rm.get("requireSlots") instanceof List<?> slotListReq) {
                    for (Object s : slotListReq) {
                        String key = str(s);
                        if (!slotKeys.contains(key)) {
                            throw new IllegalStateException("entry requirements " + scenario + "/" + id
                                    + " 引用未声明槽位：" + key);
                        }
                        requireSlots.add(key);
                    }
                }
                if (requireSlots.isEmpty()) {
                    throw new IllegalStateException("entry requirements " + scenario + "/" + id + " 缺少 requireSlots");
                }
                requirements.add(new Requirement(id, when, requireSlots, message));
            }
        }
        return new ScenarioConfig(List.copyOf(slots), List.copyOf(requirements));
    }

    private static boolean matchesAll(List<Map<String, Object>> when, Map<String, Object> context) {
        for (Map<String, Object> cond : when) {
            if (!matches(cond, context)) return false;
        }
        return true;
    }

    private static boolean matches(Map<String, Object> cond, Map<String, Object> context) {
        String field = String.valueOf(cond.get("field"));
        String op = String.valueOf(cond.get("op"));
        Object expected = cond.get("value");
        Object actual = context.get(field);
        if (actual == null) return false;
        try {
            return switch (op) {
                case "eq" -> eq(actual, expected);
                case "neq" -> !eq(actual, expected);
                case "gt" -> cmp(actual, expected) > 0;
                case "gte" -> cmp(actual, expected) >= 0;
                case "lt" -> cmp(actual, expected) < 0;
                case "lte" -> cmp(actual, expected) <= 0;
                case "in" -> expected instanceof List<?> vals && vals.stream().anyMatch(x -> eq(actual, x));
                case "not_in" -> expected instanceof List<?> vals && vals.stream().noneMatch(x -> eq(actual, x));
                default -> throw new IllegalStateException("不支持的准入条件算子: " + op);
            };
        } catch (RuntimeException e) {
            return false;
        }
    }

    private static boolean eq(Object a, Object b) {
        if (a instanceof Number x && b instanceof Number y) {
            return x.doubleValue() == y.doubleValue();
        }
        return a != null && a.equals(b);
    }

    private static int cmp(Object a, Object b) {
        if (a instanceof Number x && b instanceof Number y) {
            return Double.compare(x.doubleValue(), y.doubleValue());
        }
        if (a instanceof Comparable<?> && b != null && a.getClass() == b.getClass()) {
            @SuppressWarnings("unchecked")
            Comparable<Object> c = (Comparable<Object>) a;
            return c.compareTo(b);
        }
        throw new IllegalArgumentException("不可比较的类型: " + a + " vs " + b);
    }

    private static String str(Object v) {
        return v == null ? "" : String.valueOf(v).trim();
    }
}
