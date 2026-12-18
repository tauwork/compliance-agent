package com.pcmvp.rule.service;

import com.fasterxml.jackson.databind.JsonNode;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/**
 * 规则严格度比较：只看 DSL 语义、条件覆盖和等级，不读取政策名、条款号或具体阈值。
 *
 * <p>判定口径：对“违规命中规则”而言，触发范围更宽、等级更高、例外更少 = 更严。
 * 当前 DSL 是 AND；同一义务的多个 OR 分支由多条 rule 承载，本类逐分支比较。
 */
public final class RuleStrictness {

    public enum Relation {
        STRICTER, LOOSER, EQUAL, INCOMPARABLE
    }

    private RuleStrictness() {
    }

    public static Relation compare(String leftDsl, Boolean leftReviewRequired, String rightDsl, Boolean rightReviewRequired) {
        return compare(leftDsl, leftReviewRequired, rightDsl, rightReviewRequired, null);
    }

    /** 带内容等价扩展的严格度比较：仅合并判定传入等价解析器，其余调用保持严格文本相等。 */
    public static Relation compare(String leftDsl, Boolean leftReviewRequired, String rightDsl,
                                   Boolean rightReviewRequired, ContentEquivalence equivalence) {
        List<Cond> left = parse(leftDsl);
        List<Cond> right = parse(rightDsl);
        if (left.isEmpty() || right.isEmpty()) return Relation.INCOMPARABLE;
        boolean leftCovers = covers(left, right, equivalence);
        boolean rightCovers = covers(right, left, equivalence);
        int ls = reviewScore(leftReviewRequired);
        int rs = reviewScore(rightReviewRequired);
        if (leftCovers && rightCovers) {
            if (ls == rs) return Relation.EQUAL;
            return ls > rs ? Relation.STRICTER : Relation.LOOSER;
        }
        if (leftCovers) {
            return ls >= rs ? Relation.STRICTER : Relation.INCOMPARABLE;
        }
        if (rightCovers) {
            return ls <= rs ? Relation.LOOSER : Relation.INCOMPARABLE;
        }
        return Relation.INCOMPARABLE;
    }

    public static boolean atLeastAsStrict(String candidateDsl, Boolean candidateReviewRequired,
                                          String baselineDsl, Boolean baselineReviewRequired) {
        Relation relation = compare(candidateDsl, candidateReviewRequired, baselineDsl, baselineReviewRequired);
        return relation == Relation.STRICTER || relation == Relation.EQUAL;
    }

    /** A 的触发范围是否包含 B。 */
    public static boolean covers(List<Cond> a, List<Cond> b) {
        return covers(a, b, null);
    }

    public static boolean covers(List<Cond> a, List<Cond> b, ContentEquivalence equivalence) {
        if (a == null || b == null || a.isEmpty() || b.isEmpty()) return false;
        for (Cond ac : a) {
            boolean implied = false;
            for (Cond bc : b) {
                if (implies(bc, ac, equivalence)) {
                    implied = true;
                    break;
                }
            }
            if (!implied) return false;
        }
        return true;
    }

    /** stronger 条件是否蕴含 weaker 条件。 */
    public static boolean implies(Cond stronger, Cond weaker) {
        return implies(stronger, weaker, null);
    }

    public static boolean implies(Cond stronger, Cond weaker, ContentEquivalence equivalence) {
        if (!Objects.equals(stronger.field, weaker.field)) return false;
        if ("submitted".equals(stronger.op) || "submitted".equals(weaker.op)
                || "stated".equals(stronger.op) || "stated".equals(weaker.op)) {
            return impliesMaterial(stronger, weaker, equivalence);
        }
        if ("lt_field".equals(stronger.op) || "lt_field".equals(weaker.op)) {
            return "lt_field".equals(stronger.op) && "lt_field".equals(weaker.op)
                    && Objects.equals(stronger.value, weaker.value);
        }
        if (isSetOp(stronger.op) || isSetOp(weaker.op)) {
            return impliesSet(stronger, weaker);
        }
        if ("eq".equals(stronger.op) || "eq".equals(weaker.op) || "neq".equals(stronger.op) || "neq".equals(weaker.op)) {
            return impliesEq(stronger, weaker);
        }
        return impliesRange(stronger, weaker);
    }

    private static boolean impliesMaterial(Cond stronger, Cond weaker, ContentEquivalence equivalence) {
        if (!Objects.equals(stronger.op, weaker.op)) return false;
        String leftMaterial = stronger.value == null ? "" : String.valueOf(stronger.value).trim();
        String rightMaterial = weaker.value == null ? "" : String.valueOf(weaker.value).trim();
        boolean sameMaterial = leftMaterial.equals(rightMaterial);
        if (!sameMaterial) {
            if (equivalence == null || leftMaterial.isEmpty() || rightMaterial.isEmpty()) return false;
            if (!equivalence.materialEquivalent(leftMaterial, rightMaterial)) return false;
        }
        if ("submitted".equals(stronger.op)) return true;
        if (Objects.equals(stronger.content, weaker.content)) return true;
        if (equivalence == null) return false;
        String material = sameMaterial ? leftMaterial
                : (leftMaterial.compareTo(rightMaterial) <= 0 ? leftMaterial : rightMaterial);
        String left = stronger.content == null ? "" : stronger.content.trim();
        String right = weaker.content == null ? "" : weaker.content.trim();
        if (material.isEmpty() || left.isEmpty() || right.isEmpty()) return false;
        return equivalence.equivalent(material, left, right);
    }

    private static boolean impliesSet(Cond stronger, Cond weaker) {
        if ("in".equals(stronger.op) && "in".equals(weaker.op)) {
            return weaker.values().containsAll(stronger.values());
        }
        if ("in".equals(stronger.op) && "not_in".equals(weaker.op)) {
            return stronger.values().stream().noneMatch(weaker.values()::contains);
        }
        if ("not_in".equals(stronger.op) && "not_in".equals(weaker.op)) {
            return stronger.values().containsAll(weaker.values());
        }
        if ("not_in".equals(stronger.op) && "in".equals(weaker.op)) {
            return weaker.values().stream().noneMatch(stronger.values()::contains);
        }
        return false;
    }

    private static boolean impliesEq(Cond stronger, Cond weaker) {
        if ("eq".equals(stronger.op)) {
            Object v = stronger.value;
            if ("eq".equals(weaker.op)) return Objects.equals(v, weaker.value);
            if ("neq".equals(weaker.op)) return !Objects.equals(v, weaker.value);
            if ("in".equals(weaker.op)) return weaker.values().contains(v);
            if ("not_in".equals(weaker.op)) return !weaker.values().contains(v);
            if (isRangeOp(weaker.op)) return numericCoversPoint(v, weaker.op, weaker.value);
        }
        if ("neq".equals(stronger.op)) {
            return "neq".equals(weaker.op) && Objects.equals(stronger.value, weaker.value);
        }
        return false;
    }

    private static boolean impliesRange(Cond stronger, Cond weaker) {
        if (!isRangeOp(stronger.op) || !isRangeOp(weaker.op)) return false;
        Double s = number(stronger.value);
        Double w = number(weaker.value);
        if (s == null || w == null) return Objects.equals(stronger.value, weaker.value);
        return switch (weaker.op) {
            case "gte" -> switch (stronger.op) {
                case "gte", "gt", "eq" -> s >= w;
                case "neq" -> false;
                default -> false;
            };
            case "gt" -> switch (stronger.op) {
                case "gt" -> s >= w;
                case "gte", "eq" -> s > w;
                default -> false;
            };
            case "lte" -> switch (stronger.op) {
                case "lte", "eq" -> s <= w;
                case "lt" -> s < w;
                default -> false;
            };
            case "lt" -> switch (stronger.op) {
                case "lt" -> s <= w;
                case "lte", "eq" -> s < w;
                default -> false;
            };
            default -> false;
        };
    }

    private static boolean numericCoversPoint(Object value, String op, Object bound) {
        Double v = number(value);
        Double b = number(bound);
        if (v == null || b == null) return false;
        return switch (op) {
            case "gte" -> v >= b;
            case "gt" -> v > b;
            case "lte" -> v <= b;
            case "lt" -> v < b;
            default -> false;
        };
    }

    private static boolean isRangeOp(String op) {
        return "gt".equals(op) || "gte".equals(op) || "lt".equals(op) || "lte".equals(op);
    }

    private static boolean isSetOp(String op) {
        return "in".equals(op) || "not_in".equals(op);
    }

    /** 确定违规（false）= 3，需人工复核（true）= 2；null 保守按 2。 */
    private static int reviewScore(Boolean reviewRequired) {
        if (Boolean.FALSE.equals(reviewRequired)) return 3;
        return 2;
    }

    private static Double number(Object value) {
        if (value instanceof Number n) return n.doubleValue();
        if (value == null) return null;
        try {
            return Double.parseDouble(String.valueOf(value));
        } catch (Exception ignore) {
            return null;
        }
    }

    public static List<Cond> parse(String dsl) {
        List<Cond> out = new ArrayList<>();
        for (JsonNode c : RuleMergeKey.conditions(dsl)) {
            out.add(new Cond(
                    c.path("field").asText(""),
                    c.path("op").asText(""),
                    jsonValue(c.path("value")),
                    c.path("content").asText("")));
        }
        return out;
    }

    private static Object jsonValue(JsonNode value) {
        if (value == null || value.isMissingNode() || value.isNull()) return null;
        if (value.isNumber()) return value.numberValue();
        if (value.isBoolean()) return value.booleanValue();
        if (value.isArray()) {
            List<Object> out = new ArrayList<>();
            value.forEach(v -> out.add(jsonValue(v)));
            return out;
        }
        return value.asText();
    }

    public record Cond(String field, String op, Object value, String content) {
        @SuppressWarnings("unchecked")
        public List<Object> values() {
            return value instanceof List<?> list ? (List<Object>) list : List.of();
        }
    }
}
