package com.pcmvp.agent.service;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.io.DefaultResourceLoader;
import org.springframework.core.io.Resource;
import org.springframework.stereotype.Component;
import org.yaml.snakeyaml.Yaml;

import java.io.ByteArrayInputStream;
import java.io.InputStream;
import java.security.MessageDigest;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;

/**
 * 字段字典唯一数据源：字段指南渲染（prompt）、场景白名单、取值域校验、恒真阈值护栏
 * 全部由 field-guide.yml 派生，Java 侧不保留任何字段/取值副本。
 *
 * <p>漂移历史（阶段1修正，提交 64bd7f5，均为本类要结构上杜绝的形态）：
 * 指南承诺 entity_type=INST_PUBLIC 而校验拒绝、重拆草稿流失进 needs；白名单含 15 个
 * 指南从未介绍、全库 0 规则引用的死字段；asset 示例键名 clauseRef 与解析端 itemRef
 * 不一致、整条草稿被静默丢弃；isNumericField 与指南"数值"字段集合漂移。
 *
 * <p>缺失、非法或自相矛盾的配置在启动时 fail-fast（照 {@code SemanticLexiconRegistry} 模式），
 * 不留到拆解运行中才暴露。guaranteeee_rating（双 e）这类全链路一致的历史拼写原样保留，
 * 改名属跨层迁移，另立项。
 */
@Component
public class FieldGuideRegistry {

    private final FieldGuide guide;
    private final Map<String, Set<String>> fieldsByDomain = new LinkedHashMap<>();
    private final Map<String, FieldGuide.FieldEntry> fieldDefs = new HashMap<>();
    /** 构造期写入后不再变更（validateAndIndex 填充），故非 final。 */
    private Set<String> allFields;
    private final ObjectMapper json = new ObjectMapper();
    private final String contentHash;

    public FieldGuideRegistry(
            @Value("${app.agent.field-guide:classpath:field-guide.yml}") String location) {
        Resource resource = new DefaultResourceLoader().getResource(location);
        if (!resource.exists()) {
            throw new IllegalStateException("field guide not found: " + location);
        }
        byte[] bytes;
        try (InputStream in = resource.getInputStream()) {
            bytes = in.readAllBytes();
        } catch (Exception e) {
            throw new IllegalStateException("failed to read field guide from " + location, e);
        }
        FieldGuide loaded;
        try {
            loaded = new Yaml().loadAs(new ByteArrayInputStream(bytes), FieldGuide.class);
        } catch (RuntimeException e) {
            throw new IllegalStateException("failed to load field guide from " + location, e);
        }
        if (loaded == null || loaded.getDomains() == null || loaded.getDomains().isEmpty()) {
            throw new IllegalStateException("field guide is empty: " + location);
        }
        this.guide = loaded;
        this.contentHash = sha256Hex(bytes).substring(0, 12);
        validateAndIndex();
    }

    /** 场景字段白名单。未知场景回退全字段并集（与旧 allFields 语义一致）。 */
    public Set<String> fieldsFor(String scenario) {
        Set<String> fields = fieldsByDomain.get(scenario);
        return fields != null ? fields : allFields;
    }

    /** 字段的字典定义；未登记字段返回 null（校验侧按"无封闭取值域"处理）。 */
    public FieldGuide.FieldEntry fieldDef(String name) {
        return fieldDefs.get(name);
    }

    /** 字段是否参与恒真阈值护栏（阈值为 0 命中所有单据、非正数比较不可能成立）。 */
    public boolean isThresholdGuarded(String name) {
        FieldGuide.FieldEntry f = fieldDefs.get(name);
        return f != null && f.isThresholdGuard();
    }

    /**
     * 渲染场景字段指南，输出与旧 appendFieldGuide 逐字节一致
     * （基线由 FieldGuideSnapshotTest 锁定）：材料原语行 + 字段行 + 示例行/末尾空行。
     */
    public void render(StringBuilder sb, String scenario) {
        FieldGuide.Domain d = guide.getDomains().get(scenario);
        if (d == null) {
            throw new IllegalArgumentException("field-guide.yml 未定义场景：" + scenario);
        }
        sb.append(guide.getCommon().getMaterialPrimitive())
                .append(guide.getCommon().getMaterialSuffix()).append('\n');
        for (FieldGuide.FieldEntry f : d.getFields()) {
            sb.append("- ").append(String.join("/", f.getNames()))
                    .append('：').append(f.getGuide()).append('\n');
        }
        if (d.getExampleRule() != null) {
            try {
                sb.append("示例：").append(json.writeValueAsString(d.getExampleRule()));
            } catch (JsonProcessingException e) {
                throw new IllegalStateException("exampleRule 序列化失败：scenario=" + scenario, e);
            }
            sb.append("\n\n");
        } else {
            sb.append('\n');
        }
    }

    /** 只渲染场景的字段行（字段名：指南文案），供字段抽取类 prompt 复用同一份字典。 */
    public void renderFieldLines(StringBuilder sb, String scenario) {
        FieldGuide.Domain d = guide.getDomains().get(scenario);
        if (d == null) {
            throw new IllegalArgumentException("field-guide.yml 未定义场景：" + scenario);
        }
        for (FieldGuide.FieldEntry f : d.getFields()) {
            sb.append("- ").append(String.join("/", f.getNames()))
                    .append('：').append(f.getGuide()).append('\n');
        }
    }

    /** yml 内容哈希（前 12 位）。指南内容一变即变，供 prompt 追溯链使用。 */
    public String contentHash() {
        return contentHash;
    }

    // ------------------------------------------------------------------
    // 启动期 fail-fast 校验 + 索引构建
    // ------------------------------------------------------------------

    private void validateAndIndex() {
        FieldGuide.Common common = guide.getCommon();
        if (common == null || isBlank(common.getMaterialField())
                || isBlank(common.getMaterialPrimitive()) || isBlank(common.getMaterialSuffix())) {
            throw new IllegalStateException("field-guide.yml common 段缺少 materialField/materialPrimitive/materialSuffix");
        }
        for (Map.Entry<String, FieldGuide.Domain> e : guide.getDomains().entrySet()) {
            String domain = e.getKey();
            FieldGuide.Domain d = e.getValue();
            if (d == null || d.getFields() == null || d.getFields().isEmpty()) {
                throw new IllegalStateException("field-guide.yml 场景 " + domain + " 没有任何字段");
            }
            Set<String> names = new LinkedHashSet<>();
            names.add(common.getMaterialField());
            for (FieldGuide.FieldEntry f : d.getFields()) {
                if (f.getNames() == null || f.getNames().isEmpty() || isBlank(f.getGuide())) {
                    throw new IllegalStateException("场景 " + domain + " 存在缺少 names/guide 的字段行");
                }
                for (String name : f.getNames()) {
                    if (!name.matches("[a-z0-9_]+")) {
                        throw new IllegalStateException("字段名非法（须 [a-z0-9_]+）：" + name);
                    }
                    if (!names.add(name)) {
                        throw new IllegalStateException("场景 " + domain + " 字段重复：" + name);
                    }
                    FieldGuide.FieldEntry prev = fieldDefs.get(name);
                    if (prev != null && !sameDef(prev, f)) {
                        throw new IllegalStateException("字段 " + name + " 在多个场景声明不一致"
                                + "（values/rejectLabel/thresholdGuard 必须一致）");
                    }
                    if (f.hasValues() && isBlank(f.getRejectLabel())) {
                        throw new IllegalStateException("字段 " + name + " 声明了 values 但缺少 rejectLabel（拒绝文案）");
                    }
                    String resolvedType = f.resolvedType();
                    if (!Set.of("number", "bool", "enum", "string").contains(resolvedType)) {
                        throw new IllegalStateException("字段 " + name + " 的 type 非法：" + f.getType());
                    }
                    if (f.getUnknownValue() != null && !f.getUnknownValue().isBlank()) {
                        if (!f.hasValues() || !f.getValues().contains(f.getUnknownValue())) {
                            throw new IllegalStateException("字段 " + name + " 的 unknownValue 必须属于 values");
                        }
                    }
                    fieldDefs.put(name, f);
                }
            }
            fieldsByDomain.put(domain, Set.copyOf(names));
            validateExample(domain, d, names);
        }
        Set<String> all = new LinkedHashSet<>();
        for (Set<String> fields : fieldsByDomain.values()) {
            all.addAll(fields);
        }
        this.allFields = Set.copyOf(all);
    }

    /** 示例行自校验：真实字段名必须在域白名单内、声明了 values 的字段取值必须合法。 */
    private void validateExample(String domain, FieldGuide.Domain d, Set<String> names) {
        FieldGuide.ExampleRule ex = d.getExampleRule();
        if (ex == null) {
            return;
        }
        if (isBlank(ex.getItemRef()) || isBlank(ex.getName()) || isBlank(ex.getSeverity())
                || isBlank(ex.getEvidenceQuote())) {
            throw new IllegalStateException("场景 " + domain + " 的 exampleRule 缺少 itemRef/name/severity/evidenceQuote");
        }
        if (com.pcmvp.rule.service.RuleSeverity.normalize(ex.getSeverity()) == null) {
            throw new IllegalStateException("场景 " + domain + " 的 exampleRule severity 只能是红/黄：" + ex.getSeverity());
        }
        if (ex.getDsl() == null) {
            return;
        }
        for (Map<String, Object> c : ex.getDsl()) {
            String field = String.valueOf(c.get("field"));
            if (!field.matches("[a-z0-9_]+")) {
                continue; // 占位示例（如「字段名」）不做字典校验
            }
            if (!names.contains(field)) {
                throw new IllegalStateException("场景 " + domain + " 示例引用了未定义字段：" + field
                        + "（解析端只认示例键名的写法，示例错 = 草稿被静默丢弃）");
            }
            FieldGuide.FieldEntry def = fieldDefs.get(field);
            String op = String.valueOf(c.get("op"));
            if (def != null && def.hasValues() && ("eq".equals(op) || "neq".equals(op))
                    && !def.getValues().contains(String.valueOf(c.get("value")))) {
                throw new IllegalStateException("场景 " + domain + " 示例取值非法："
                        + field + "=" + c.get("value") + "，合法取值 " + def.getValues());
            }
        }
    }

    private static boolean sameDef(FieldGuide.FieldEntry a, FieldGuide.FieldEntry b) {
        return a.isThresholdGuard() == b.isThresholdGuard()
                && eq(a.getRejectLabel(), b.getRejectLabel())
                && eq(a.getValues(), b.getValues())
                && eq(a.resolvedType(), b.resolvedType())
                && eq(a.getUnknownValue(), b.getUnknownValue());
    }

    private static boolean eq(Object a, Object b) {
        return a == null ? b == null : a.equals(b);
    }

    private static boolean isBlank(String s) {
        return s == null || s.isBlank();
    }

    private static String sha256Hex(byte[] bytes) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            StringBuilder sb = new StringBuilder();
            for (byte b : md.digest(bytes)) {
                sb.append(String.format("%02x", b));
            }
            return sb.toString();
        } catch (Exception e) {
            throw new IllegalStateException("SHA-256 unavailable", e);
        }
    }
}
