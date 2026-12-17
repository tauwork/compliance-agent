package com.pcmvp.policy.structure.semantic;

import com.pcmvp.policy.structure.parser.DocumentNode;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 确定性角色和 norm 抽取。
 *
 * <p>不切结构边界，不改编号，不用模型。但书只挂在主句上，不把主句角色改掉。
 * PROVISO 不是角色。禁止的角色名保持 VIOLATION，norm 的情态用 PROHIBITION。
 */
@Component
public class LeaseSemanticAnalyzer {

    public static final String PERMISSION = "PERMISSION";
    public static final String VIOLATION = "VIOLATION";
    public static final String OBLIGATION = "OBLIGATION";
    public static final String CONDITION = "CONDITION";
    public static final String PROCEDURE = "PROCEDURE";
    public static final String DEFINITION = "DEFINITION";
    public static final String OPEN_LIST = "OPEN_LIST";
    public static final String SCOPE = "SCOPE";
    public static final String NARRATIVE = "NARRATIVE";
    public static final String UNRESOLVED = "UNRESOLVED";

    public static final String PROHIBITION = "PROHIBITION";

    private static final List<String> ROLE_PRIORITY = List.of(
            VIOLATION, OBLIGATION, CONDITION, PERMISSION, PROCEDURE);

    private final SemanticLexicon lexicon;

    public LeaseSemanticAnalyzer(SemanticLexiconRegistry registry) {
        this.lexicon = registry.lexicon();
    }

    public SemanticResult analyze(List<DocumentNode> nodes) {
        Map<String, DocumentNode> byKey = new LinkedHashMap<>();
        for (DocumentNode node : nodes) {
            byKey.put(node.nodeKey(), node);
        }
        Map<String, String> roles = new HashMap<>();
        Map<String, Boolean> inherited = new HashMap<>();
        Map<String, String> reasons = new HashMap<>();
        for (DocumentNode node : nodes) {
            resolve(node, nodes, byKey, roles, inherited, reasons, new HashSet<>());
        }

        List<RoleAssignment> assignments = new ArrayList<>();
        List<NormRecord> norms = new ArrayList<>();
        List<RuleCandidate> rules = new ArrayList<>();
        List<String> gaps = new ArrayList<>();
        for (DocumentNode node : nodes) {
            String role = roles.get(node.nodeKey());
            List<NormRecord> nodeNorms = normsFor(node, role, byKey, nodes);
            boolean expect = !nodeNorms.isEmpty();
            assignments.add(new RoleAssignment(
                    node.policyId() == null ? 0L : node.policyId(),
                    node.nodeKey(),
                    role,
                    reasons.get(node.nodeKey()),
                    inherited.getOrDefault(node.nodeKey(), false),
                    expect));
            norms.addAll(nodeNorms);
            for (NormRecord norm : nodeNorms) {
                rules.addAll(rulesFor(norm, parentContext(node, byKey, nodes), gaps));
            }
        }
        attachInheritedPredicates(nodes, byKey, assignments, rules);
        return new SemanticResult(List.copyOf(assignments), List.copyOf(norms),
                List.copyOf(rules), List.copyOf(gaps));
    }

    /**
     * 列举子项自身没有「可以」，但同条引导句写了直接协议或单一来源时，仍绑定对应例外谓词。
     * 不要求子项先被打成 PERMISSION：引导句里同时出现「应当」时，子项原先会落成未识别或程序。
     */
    private void attachInheritedPredicates(List<DocumentNode> nodes, Map<String, DocumentNode> byKey,
                                           List<RoleAssignment> assignments, List<RuleCandidate> rules) {
        Map<String, RoleAssignment> byNode = new LinkedHashMap<>();
        for (RoleAssignment assignment : assignments) {
            byNode.put(assignment.nodeKey(), assignment);
        }
        for (DocumentNode node : nodes) {
            if (!DocumentNode.ITEM.equals(node.nodeType()) && !DocumentNode.SUBITEM.equals(node.nodeType())) {
                continue;
            }
            boolean already = rules.stream().anyMatch(rule -> node.nodeKey().equals(rule.nodeKey())
                    && RuleCandidate.PREDICATE.equals(rule.kind()));
            if (already) {
                continue;
            }
            String trigger = inheritedPredicateTrigger(node, byKey, nodes);
            if (trigger.isEmpty()) {
                continue;
            }
            String blob = compact(trigger);
            for (PredicateBinding binding : lexicon.getPredicateBindings()) {
                if (!matchesBinding(binding, blob)) {
                    continue;
                }
                rules.add(new RuleCandidate(node.nodeKey(), node.nodeKey() + "#ctx", RuleCandidate.PREDICATE,
                        binding.getCode(), binding.getCode(), null, null, null, binding.getCode()));
                RoleAssignment current = byNode.get(node.nodeKey());
                if (current != null && (UNRESOLVED.equals(current.role()) || PROCEDURE.equals(current.role()))) {
                    byNode.put(node.nodeKey(), new RoleAssignment(
                            current.policyId(), current.nodeKey(), PERMISSION,
                            "同条引导句给出合法情形，本项并入例外", true, current.normExpected()));
                }
                break;
            }
        }
        assignments.clear();
        assignments.addAll(byNode.values());
    }

    /** 父引导句，或同条里靠前、带「以下/下列/包括」的段落，含例外触发词时返回该段原文。 */
    private String inheritedPredicateTrigger(DocumentNode node, Map<String, DocumentNode> byKey,
                                             List<DocumentNode> ordered) {
        String parent = parentContext(node, byKey, ordered);
        if (matchesAnyBinding(parent)) {
            return parent;
        }
        int index = ordered.indexOf(node);
        for (int i = index - 1; i >= 0; i--) {
            DocumentNode prev = ordered.get(i);
            if (!sameClause(prev, node)) {
                break;
            }
            if (!DocumentNode.PARAGRAPH.equals(prev.nodeType())) {
                continue;
            }
            String text = prev.text() == null ? "" : prev.text();
            if (isLooseListIntro(text) && matchesAnyBinding(text)) {
                return text;
            }
            return "";
        }
        return "";
    }

    private boolean matchesAnyBinding(String text) {
        if (text == null || text.isBlank() || lexicon.getPredicateBindings() == null) {
            return false;
        }
        String blob = compact(text);
        for (PredicateBinding binding : lexicon.getPredicateBindings()) {
            if (matchesBinding(binding, blob)) {
                return true;
            }
        }
        return false;
    }

    /** 引导句不一定以冒号结尾，例如「有以下情形之一的，可以采用直接协议方式。」 */
    private boolean isLooseListIntro(String text) {
        String trimmed = text == null ? "" : text.trim();
        if (trimmed.isEmpty()) {
            return false;
        }
        if (isIntro(trimmed)) {
            return true;
        }
        return containsAny(compact(trimmed), lexicon.getIntroPhrases());
    }

    private String resolve(DocumentNode node, List<DocumentNode> ordered, Map<String, DocumentNode> byKey,
                           Map<String, String> roles, Map<String, Boolean> inherited,
                           Map<String, String> reasons, Set<String> stack) {
        if (roles.containsKey(node.nodeKey())) {
            return roles.get(node.nodeKey());
        }
        if (!stack.add(node.nodeKey())) {
            roles.put(node.nodeKey(), UNRESOLVED);
            reasons.put(node.nodeKey(), "父链成环");
            return UNRESOLVED;
        }
        String own = ownRole(node.text());
        String role;
        boolean fromParent = false;
        String reason;
        if (own != null) {
            role = own;
            reason = "本节点信号：" + own;
        } else if (node.parentKey() != null && byKey.containsKey(node.parentKey())) {
            String parentRole = resolve(byKey.get(node.parentKey()), ordered, byKey, roles, inherited, reasons, stack);
            if (lexicon.getInheritRoles() != null && lexicon.getInheritRoles().contains(parentRole)) {
                role = parentRole;
                fromParent = true;
                reason = "无自身情态，继承父节点 " + node.parentKey() + " 的 " + parentRole;
            } else {
                role = fallback(node.text());
                reason = "无自身情态，父节点角色 " + parentRole + " 不继承";
            }
        } else if (listHead(node, ordered) != null) {
            DocumentNode head = listHead(node, ordered);
            String parentRole = resolve(head, ordered, byKey, roles, inherited, reasons, stack);
            if (lexicon.getInheritRoles() != null && lexicon.getInheritRoles().contains(parentRole)) {
                role = parentRole;
                fromParent = true;
                reason = "无自身情态，继承同条列举引导 " + head.nodeKey() + " 的 " + parentRole;
            } else {
                role = fallback(node.text());
                reason = "无自身情态，列举引导角色 " + parentRole + " 不继承";
            }
        } else {
            role = fallback(node.text());
            reason = unresolvedReason(node.text(), role);
        }
        roles.put(node.nodeKey(), role);
        inherited.put(node.nodeKey(), fromParent);
        reasons.put(node.nodeKey(), reason);
        return role;
    }

    private String ownRole(String text) {
        String compact = compact(text);
        if (compact.isEmpty()) {
            return UNRESOLVED;
        }
        if (containsAny(compact, lexicon.getDefinitionPhrases())
                && !containsAny(compact, lexicon.getConditionPhrases())) {
            return DEFINITION;
        }
        if (containsAny(compact, lexicon.getConditionPhrases())) {
            return CONDITION;
        }
        if (containsAny(compact, lexicon.getOpenListPhrases())) {
            return OPEN_LIST;
        }
        List<String> found = new ArrayList<>();
        for (int[] span : sentences(text)) {
            String sentence = text.substring(span[0], span[1]);
            int proviso = findProviso(sentence);
            String main = proviso < 0 ? sentence : sentence.substring(0, proviso);
            String exc = proviso < 0 ? "" : sentence.substring(proviso);
            String mainRole = modalityRole(main);
            if (mainRole != null) {
                found.add(mainRole);
            } else if (compact(main).isEmpty()) {
                String excRole = modalityRole(exc);
                if (excRole != null) {
                    found.add(excRole);
                }
            }
        }
        if (!found.isEmpty()) {
            for (String candidate : ROLE_PRIORITY) {
                if (found.contains(candidate)) {
                    return candidate;
                }
            }
        }
        if (containsAny(compact, lexicon.getScopePhrases())) {
            return SCOPE;
        }
        return null;
    }

    private String fallback(String text) {
        String compact = compact(text);
        if (compact.isEmpty()) {
            return UNRESOLVED;
        }
        if (compact.length() <= lexicon.getNarrativeMaxChars()) {
            return NARRATIVE;
        }
        return UNRESOLVED;
    }

    /**
     * 兜底角色的识别依据按原文生成：引用命中的公文信号词，否则引用原文开头；
     * 固定模板句只留给原文空白的情况。
     */
    private String unresolvedReason(String text, String role) {
        String compact = compact(text);
        if (compact.isEmpty()) {
            return "原文为空，无法识别角色信号";
        }
        List<String> meta = phraseHits(compact, lexicon.getDocumentMetaPhrases());
        if (!meta.isEmpty()) {
            return "文件自身说明（命中「" + String.join("」「", meta) + "」），不含规范情态词";
        }
        String quote = preview(compact);
        if (NARRATIVE.equals(role)) {
            return "短标题「" + quote + "」，无规范情态词";
        }
        return "无规范情态词（应当/不得/可以），原文开头「" + quote + "」";
    }

    private static List<String> phraseHits(String compact, List<String> phrases) {
        List<String> out = new ArrayList<>();
        if (phrases == null) {
            return out;
        }
        for (String phrase : phrases) {
            if (phrase != null && !phrase.isEmpty() && compact.contains(phrase) && !out.contains(phrase)) {
                out.add(phrase);
            }
        }
        return out;
    }

    private static String preview(String compact) {
        return compact.length() > 24 ? compact.substring(0, 24) + "…" : compact;
    }

    private List<NormRecord> normsFor(DocumentNode node, String role, Map<String, DocumentNode> byKey,
                                       List<DocumentNode> ordered) {
        if (isNonNorm(role) || isIntro(node.text())) {
            return List.of();
        }
        String text = node.text() == null ? "" : node.text();
        String parentText = parentContext(node, byKey, ordered);
        List<NormRecord> out = new ArrayList<>();
        int seq = 1;
        for (int[] span : sentences(text)) {
            String sentence = text.substring(span[0], span[1]);
            if (compact(sentence).isEmpty()) {
                continue;
            }
            int proviso = findProviso(sentence);
            String main = proviso < 0 ? sentence : sentence.substring(0, proviso);
            String exc = proviso < 0 ? "" : sentence.substring(proviso);
            String mainRole = modalityRole(main);
            String excRole = exc.isEmpty() ? null : modalityRole(exc);
            String useRole = mainRole != null ? mainRole : (compact(main).isEmpty() ? excRole : null);
            boolean fromParent = false;
            if (useRole == null) {
                useRole = role;
                fromParent = true;
            }
            String modality = modalityOf(useRole);
            if (modality == null) {
                continue;
            }
            int localStart = span[0] + (compact(main).isEmpty() && proviso >= 0 ? proviso : 0);
            int localEnd = compact(main).isEmpty() && proviso >= 0 ? span[1] : span[0] + (proviso < 0 ? sentence.length() : proviso);
            if (localEnd <= localStart) {
                continue;
            }
            String evidence = text.substring(localStart, localEnd);
            String excModality = modalityOf(excRole);
            String exception = excModality == null ? "" : exc;
            out.add(build(node, seq++, modality, evidence, localStart, localEnd, exception,
                    fromParent ? parentText : ""));
            if (excModality != null && !excModality.equals(modality)) {
                int excStart = span[0] + proviso;
                String excEvidence = text.substring(excStart, span[1]);
                out.add(build(node, seq++, excModality, excEvidence, excStart, span[1], "", ""));
            }
        }
        return out;
    }

    private NormRecord build(DocumentNode node, int seq, String modality, String evidence,
                             int localStart, int localEnd, String exception, String inheritedContext) {
        int absStart = node.charStart() + localStart;
        int absEnd = node.charStart() + localEnd;
        String check = node.text().substring(localStart, localEnd);
        if (!check.equals(evidence)) {
            throw new IllegalStateException("evidence span broke invariant at " + node.nodeKey());
        }
        String compact = compact(evidence);
        String actionInput = inheritedContext.isEmpty() ? compact : compact(inheritedContext) + compact;
        return new NormRecord(
                node.policyId() == null ? 0L : node.policyId(),
                node.clauseId() == null ? 0L : node.clauseId(),
                node.nodeKey(),
                node.nodeKey() + "#" + seq,
                seq,
                modality,
                subject(compact),
                action(actionInput, modality),
                "",
                condition(evidence),
                exception,
                threshold(evidence),
                evidence,
                absStart,
                absEnd);
    }

    private List<RuleCandidate> rulesFor(NormRecord norm, String parentText, List<String> gaps) {
        List<RuleCandidate> out = new ArrayList<>();
        if (PERMISSION.equals(roleOfModality(norm.modality()))) {
            String blob = compact(norm.evidenceText()) + compact(parentText);
            for (PredicateBinding binding : lexicon.getPredicateBindings()) {
                if (matchesBinding(binding, blob)) {
                    out.add(new RuleCandidate(norm.nodeKey(), norm.normKey(), RuleCandidate.PREDICATE,
                            binding.getCode(), binding.getCode(), null, null, null, binding.getCode()));
                }
            }
            return out;
        }
        if (CONDITION.equals(roleOfModality(norm.modality())) || PROCEDURE.equals(roleOfModality(norm.modality()))) {
            out.add(new RuleCandidate(norm.nodeKey(), norm.normKey(), RuleCandidate.CHECKLIST,
                    "checklist", "核查清单", null, null, null, null));
            return out;
        }
        boolean fact = false;
        for (RulePattern pattern : lexicon.getRulePatterns()) {
            if (pattern.getModality() != null && !pattern.getModality().equals(norm.modality())) {
                continue;
            }
            String evidence = norm.evidenceText();
            if (pattern.getTextContains() != null
                    && !compact(evidence).contains(compact(pattern.getTextContains()))) {
                continue;
            }
            Matcher matcher = null;
            if (pattern.getTextRegex() != null && !pattern.getTextRegex().isBlank()) {
                matcher = Pattern.compile(pattern.getTextRegex()).matcher(evidence);
                if (!matcher.find()) {
                    continue;
                }
            }
            if (!allowed(pattern, gaps, norm.nodeKey())) {
                continue;
            }
            String value = pattern.getValue() == null ? "" : pattern.getValue();
            if (pattern.getValueGroup() != null && matcher != null) {
                int captured = Integer.parseInt(matcher.group(pattern.getValueGroup()));
                int scale = pattern.getValueScale() == null ? 1 : pattern.getValueScale();
                value = Integer.toString(captured * scale);
            }
            List<RuleDsl.Term> terms = new ArrayList<>();
            if (pattern.getConditions() != null && !pattern.getConditions().isEmpty()) {
                for (RuleCondition condition : pattern.getConditions()) {
                    terms.add(new RuleDsl.Term(condition.getField(), condition.getOp(), condition.getValue()));
                }
            } else {
                terms.add(new RuleDsl.Term(pattern.getField(), pattern.getOp(), value));
            }
            RuleDsl.Term first = terms.get(0);
            out.add(new RuleCandidate(norm.nodeKey(), norm.normKey(),
                    pattern.getKind() == null ? RuleCandidate.FACT : pattern.getKind(),
                    pattern.getCode(), pattern.getName(), first.field(), first.op(), first.value(), null,
                    pattern.getReviewRequired(), List.copyOf(terms)));
            fact = true;
        }
        if (!fact && (PROHIBITION.equals(norm.modality()) || OBLIGATION.equals(norm.modality()))) {
            gaps.add(norm.nodeKey() + " 有 " + norm.modality() + " norm，但没有落到白名单字段");
        }
        return out;
    }

    private static boolean matchesBinding(PredicateBinding binding, String blob) {
        if (binding.getTextContains() != null && blob.contains(compact(binding.getTextContains()))) {
            return true;
        }
        if (binding.getTextContainsAny() != null) {
            for (String phrase : binding.getTextContainsAny()) {
                if (phrase != null && !phrase.isEmpty() && blob.contains(compact(phrase))) {
                    return true;
                }
            }
        }
        return false;
    }

    private boolean allowed(RulePattern pattern, List<String> gaps, String nodeKey) {
        if (pattern.getConditions() != null && !pattern.getConditions().isEmpty()) {
            for (RuleCondition condition : pattern.getConditions()) {
                if (!fieldAllowed(condition.getField(), condition.getOp(), condition.getValue(), gaps, nodeKey, pattern.getCode())) {
                    return false;
                }
            }
            return true;
        }
        return fieldAllowed(pattern.getField(), pattern.getOp(), pattern.getValue(), gaps, nodeKey, pattern.getCode());
    }

    private boolean fieldAllowed(String field, String op, String value, List<String> gaps, String nodeKey, String code) {
        if (field == null || !lexicon.getAllowedFields().contains(field)) {
            gaps.add(nodeKey + " 模式 " + code + " 的字段不在 rule_field 白名单");
            return false;
        }
        if ("lt_field".equals(op) && (value == null || !lexicon.getAllowedFields().contains(value))) {
            gaps.add(nodeKey + " 模式 " + code + " 的比较字段不在白名单");
            return false;
        }
        return true;
    }

    /** 解析器只给子目挂父项。列举项没有 parent_key 时，继承同条里最近的「以下/下列」引导段。 */
    private DocumentNode listHead(DocumentNode node, List<DocumentNode> ordered) {
        if (node.parentKey() != null) {
            return null;
        }
        boolean item = DocumentNode.ITEM.equals(node.nodeType());
        boolean sub = DocumentNode.SUBITEM.equals(node.nodeType());
        if (!item && !sub) {
            return null;
        }
        int idx = ordered.indexOf(node);
        if (idx < 0) {
            return null;
        }
        for (int i = idx - 1; i >= 0; i--) {
            DocumentNode prev = ordered.get(i);
            if (!sameClause(node, prev)) {
                return null;
            }
            if (sub && DocumentNode.ITEM.equals(prev.nodeType())) {
                return prev;
            }
            if (DocumentNode.PARAGRAPH.equals(prev.nodeType())) {
                return isIntro(prev.text()) ? prev : null;
            }
        }
        return null;
    }

    private static boolean sameClause(DocumentNode left, DocumentNode right) {
        if (left.clauseId() != null && right.clauseId() != null) {
            return left.clauseId().equals(right.clauseId());
        }
        return left.clauseKey() != null && left.clauseKey().equals(right.clauseKey());
    }

    /** 上文文本：有父节点取父节点；列举项没有 parent_key 时，回退到同条最近的「以下/下列」引导段。 */
    public String parentContext(DocumentNode node, Map<String, DocumentNode> byKey, List<DocumentNode> ordered) {
        String text = parentText(node, byKey);
        if (!text.isEmpty()) {
            return text;
        }
        DocumentNode head = listHead(node, ordered);
        return head == null || head.text() == null ? "" : head.text();
    }

    private static String parentText(DocumentNode node, Map<String, DocumentNode> byKey) {
        if (node.parentKey() == null) {
            return "";
        }
        DocumentNode parent = byKey.get(node.parentKey());
        return parent == null || parent.text() == null ? "" : parent.text();
    }

    private String modalityRole(String raw) {
        String s = compact(raw);
        if (s.isEmpty()) {
            return null;
        }
        s = s.replaceAll("明确[^。；;]{0,24}不得", "明确");
        s = s.replaceAll("约定[^。；;]{0,24}不得", "约定");
        if (containsAny(s, lexicon.getViolationPhrases())) {
            return VIOLATION;
        }
        if (containsAny(s, lexicon.getObligationPhrases())) {
            return OBLIGATION;
        }
        if (containsAny(s, lexicon.getConditionPhrases())) {
            return CONDITION;
        }
        if (containsAny(s, lexicon.getPermissionPhrases())) {
            return PERMISSION;
        }
        if (containsAny(s, lexicon.getProcedurePhrases())) {
            return PROCEDURE;
        }
        return null;
    }

    private static String modalityOf(String role) {
        if (role == null) {
            return null;
        }
        return switch (role) {
            case VIOLATION -> PROHIBITION;
            case OBLIGATION -> OBLIGATION;
            case PERMISSION -> PERMISSION;
            case CONDITION -> CONDITION;
            case PROCEDURE -> PROCEDURE;
            default -> null;
        };
    }

    private static String roleOfModality(String modality) {
        if (PROHIBITION.equals(modality)) {
            return VIOLATION;
        }
        return modality;
    }

    private static boolean isNonNorm(String role) {
        return DEFINITION.equals(role) || SCOPE.equals(role) || OPEN_LIST.equals(role)
                || NARRATIVE.equals(role) || UNRESOLVED.equals(role);
    }

    private boolean isIntro(String text) {
        String trimmed = text == null ? "" : text.trim();
        if (trimmed.isEmpty()) {
            return false;
        }
        String endChars = lexicon.getIntroEndChars() == null ? "：:" : lexicon.getIntroEndChars();
        boolean endsWithDelim = false;
        for (int i = 0; i < endChars.length(); i++) {
            if (trimmed.charAt(trimmed.length() - 1) == endChars.charAt(i)) {
                endsWithDelim = true;
                break;
            }
        }
        if (!endsWithDelim) {
            return false;
        }
        String compact = compact(trimmed);
        return containsAny(compact, lexicon.getIntroPhrases());
    }

    private int findProviso(String sentence) {
        char[] chars = sentence.toCharArray();
        List<String> phrases = lexicon.getFalseProvisoPhrases();
        if (phrases != null) {
            for (String phrase : phrases) {
                if (phrase == null || phrase.isEmpty()) {
                    continue;
                }
                int from = 0;
                while (from <= sentence.length() - phrase.length()) {
                    int at = sentence.indexOf(phrase, from);
                    if (at < 0) {
                        break;
                    }
                    for (int k = 0; k < phrase.length(); k++) {
                        chars[at + k] = ' ';
                    }
                    from = at + phrase.length();
                }
            }
        }
        for (int i = 0; i < chars.length; i++) {
            if (chars[i] != '但') {
                continue;
            }
            if (i == 0 || isDelim(chars[i - 1])) {
                return i;
            }
        }
        return -1;
    }

    private static boolean isDelim(char ch) {
        return ch == '，' || ch == ',' || ch == '；' || ch == ';' || ch == '。'
                || ch == '：' || ch == ':' || ch == '\n' || ch == ' ' || ch == '、';
    }

    private static List<int[]> sentences(String text) {
        List<int[]> out = new ArrayList<>();
        if (text == null || text.isEmpty()) {
            return out;
        }
        int start = 0;
        for (int i = 0; i < text.length(); i++) {
            char ch = text.charAt(i);
            if (ch == '。' || ch == '；' || ch == ';') {
                out.add(new int[]{start, i + 1});
                start = i + 1;
            }
        }
        if (start < text.length()) {
            out.add(new int[]{start, text.length()});
        }
        return out;
    }

    private String subject(String compact) {
        for (String candidate : lexicon.getSubjectPhrases()) {
            if (candidate != null && !candidate.isEmpty() && compact.contains(candidate)) {
                return candidate;
            }
        }
        return "";
    }

    private String action(String compact, String modality) {
        int at = switch (modality) {
            case PROHIBITION -> indexOfAny(compact, lexicon.getViolationPhrases());
            case OBLIGATION -> indexOfAny(compact, lexicon.getObligationPhrases());
            case PERMISSION -> indexOfAny(compact, lexicon.getPermissionPhrases());
            default -> 0;
        };
        if (at < 0) {
            at = 0;
        }
        int end = Math.min(compact.length(), at + 40);
        return compact.substring(at, end);
    }

    private static int indexOfAny(String text, List<String> needles) {
        int best = -1;
        for (String needle : needles) {
            if (needle == null || needle.isEmpty()) continue;
            int at = text.indexOf(needle);
            if (at >= 0 && (best < 0 || at < best)) {
                best = at;
            }
        }
        return best;
    }

    private static String condition(String evidence) {
        int comma = evidence.indexOf('，');
        if (comma <= 0) {
            return "";
        }
        String head = evidence.substring(0, comma);
        return head.contains("的") ? head : "";
    }

    private static String threshold(String evidence) {
        Matcher matcher = Pattern.compile("(\\d+)\\s*(年|个月|个工作日|%|％)").matcher(evidence);
        if (!matcher.find()) {
            return "";
        }
        return matcher.group(1) + matcher.group(2);
    }

    private static String compact(String text) {
        return text == null ? "" : text.replaceAll("\\s+", "");
    }

    private static boolean containsAny(String compact, List<String> phrases) {
        if (phrases == null) {
            return false;
        }
        for (String phrase : phrases) {
            if (phrase != null && !phrase.isEmpty() && compact.contains(phrase)) {
                return true;
            }
        }
        return false;
    }
}
