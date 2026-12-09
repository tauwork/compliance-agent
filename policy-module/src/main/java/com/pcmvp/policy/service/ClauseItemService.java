package com.pcmvp.policy.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.pcmvp.policy.domain.Clause;
import com.pcmvp.policy.domain.ClauseItem;
import com.pcmvp.policy.mapper.ClauseItemMapper;
import com.pcmvp.policy.mapper.ClauseMapper;
import com.pcmvp.policy.structure.semantic.LeaseDocumentCutter;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 条内分项。
 *
 * <p>把“第X条”拆成款/项/句，并给每一项标语义角色：
 * 例外型列举（可以）、违规型列举（下列行为之一）、义务、条件、程序、定义、开放列举。
 * 规则生成以 item 为单位，例外型 item 不再生成命中规则。
 */
@Service
public class ClauseItemService {

    private static final Logger log = LoggerFactory.getLogger(ClauseItemService.class);

    private static final Pattern CN_SECTION = Pattern.compile("[（(]([一二三四五六七八九十]{1,3})[）)]");
    private static final Pattern AR_ITEM = Pattern.compile("(?m)(?:^|\\n|[：:])\\s*(\\d{1,2})[.、]\\s*");

    private final ClauseMapper clauseMapper;
    private final ClauseItemMapper itemMapper;
    private final LeaseDocumentCutter cutter;

    public ClauseItemService(ClauseMapper clauseMapper, ClauseItemMapper itemMapper, LeaseDocumentCutter cutter) {
        this.clauseMapper = clauseMapper;
        this.itemMapper = itemMapper;
        this.cutter = cutter;
    }

    private record Draft(String itemKey, String itemNo, int seq, String text, String role,
                         String reason, String parentKey) {
    }
    /** 租赁政策走结构节点投影，不清空。其他政策仍按旧切分重建。 */
    @Transactional
    public List<ClauseItem> rebuild(Long policyId) {
        if (cutter.covers(policyId)) {
            cutter.cut(policyId);
            return list(policyId);
        }
        itemMapper.delete(new LambdaQueryWrapper<ClauseItem>().eq(ClauseItem::getPolicyId, policyId));
        List<Clause> clauses = clauseMapper.selectList(new LambdaQueryWrapper<Clause>()
                .eq(Clause::getPolicyId, policyId)
                .eq(Clause::getStatus, "active")
                .orderByAsc(Clause::getId));
        List<ClauseItem> all = new ArrayList<>();
        for (Clause clause : clauses) {
            all.addAll(persist(clause, split(clause)));
        }
        log.info("clause items rebuilt policyId={} clauses={} items={}", policyId, clauses.size(), all.size());
        return all;
    }

    public List<ClauseItem> list(Long policyId) {
        return itemMapper.selectList(new LambdaQueryWrapper<ClauseItem>()
                .eq(ClauseItem::getPolicyId, policyId)
                .eq(ClauseItem::getStatus, "active")
                .orderByAsc(ClauseItem::getClauseId)
                .orderByAsc(ClauseItem::getSeq));
    }

    private List<ClauseItem> persist(Clause clause, List<Draft> drafts) {
        Map<String, Long> ids = new LinkedHashMap<>();
        List<ClauseItem> out = new ArrayList<>();
        for (Draft d : drafts) {
            ClauseItem item = new ClauseItem();
            item.setPolicyId(clause.getPolicyId());
            item.setClauseId(clause.getId());
            item.setItemKey(d.itemKey());
            item.setItemNo(d.itemNo());
            item.setSeq(d.seq());
            item.setItemText(d.text());
            item.setRole(d.role());
            item.setRoleReason(d.reason());
            item.setPageNo(clause.getPageNo());
            item.setStatus("active");
            item.setParentId(d.parentKey() == null ? null : ids.get(d.parentKey()));
            itemMapper.insert(item);
            ids.put(d.itemKey(), item.getId());
            out.add(item);
        }
        return out;
    }

    /** 包级可见，便于单测。 */
    List<Draft> split(Clause clause) {
        String raw = clause.getContent() == null ? "" : clause.getContent().replace("\r", "").trim();
        if (raw.isEmpty()) {
            return List.of();
        }
        String key = clauseKey(clause);
        List<Draft> drafts = new ArrayList<>();
        List<Segment> sections = segments(raw, CN_SECTION);
        if (sections.size() >= 2) {
            String intro = raw.substring(0, sections.get(0).start()).trim();
            String introRole = introRole(intro);
            if (!intro.isBlank()) {
                drafts.add(new Draft(key + "-0", "0", 0, clean(intro), introRole == null ? ClauseItem.OBLIGATION : introRole,
                        "引导句", null));
            }
            int sectionSeq = 0;
            for (Segment section : sections) {
                sectionSeq++;
                String sectionText = section.text();
                List<Segment> items = segments(sectionText, AR_ITEM);
                String sectionIntro = items.isEmpty() ? "" : sectionText.substring(0, items.get(0).start()).trim();
                String role = introRole != null ? introRole : inferRole(sectionIntro.isBlank() ? sectionText : sectionIntro, null);
                if (items.size() >= 2) {
                    String parentKey = key + "-" + sectionSeq;
                    if (!sectionIntro.isBlank()) {
                        drafts.add(new Draft(parentKey, "（" + cn(sectionSeq) + "）", drafts.size(),
                                clean(sectionIntro), role, "列举引导句", null));
                    }
                    int itemSeq = 0;
                    for (Segment item : items) {
                        itemSeq++;
                        String text = clean(item.body());
                        if (text.isBlank()) continue;
                        boolean last = itemSeq == items.size();
                        if (last) {
                            int dot = text.indexOf('。');
                            if (dot > 0 && dot < text.length() - 1) {
                                String rest = text.substring(dot + 1).trim();
                                if (rest.contains("不得") || rest.contains("禁止") || rest.contains("严禁")) {
                                    drafts.add(new Draft(parentKey + "-" + itemSeq,
                                            "（" + cn(sectionSeq) + "）" + itemSeq, drafts.size(),
                                            text.substring(0, dot + 1), role, "继承列举角色",
                                            sectionIntro.isBlank() ? null : parentKey));
                                    drafts.add(new Draft(parentKey + "-tail",
                                            "（" + cn(sectionSeq) + "）后段", drafts.size(), rest,
                                            inferRole(rest, null), "列举后的独立禁止句",
                                            sectionIntro.isBlank() ? null : parentKey));
                                    continue;
                                }
                            }
                        }
                        drafts.add(new Draft(parentKey + "-" + itemSeq,
                                "（" + cn(sectionSeq) + "）" + itemSeq, drafts.size(), text,
                                role, "继承列举角色", sectionIntro.isBlank() ? null : parentKey));
                    }
                } else {
                    String text = clean(section.body());
                    if (text.isBlank()) continue;
                    drafts.add(new Draft(key + "-" + sectionSeq, "（" + cn(sectionSeq) + "）",
                            drafts.size(), text, role, "按款切分", null));
                }
            }
            return drafts;
        }

        List<Segment> numbered = segments(raw, AR_ITEM);
        if (numbered.size() >= 2) {
            String intro = raw.substring(0, numbered.get(0).start()).trim();
            String role = introRole(intro);
            if (!intro.isBlank()) {
                drafts.add(new Draft(key + "-0", "0", 0, clean(intro),
                        role == null ? ClauseItem.OBLIGATION : role, "引导句", null));
            }
            int i = 0;
            for (Segment item : numbered) {
                i++;
                String text = clean(item.body());
                if (text.isBlank()) continue;
                drafts.add(new Draft(key + "-" + i, String.valueOf(i), drafts.size(), text,
                        role == null ? inferRole(text, null) : role, "按项切分", null));
            }
            return drafts;
        }

        List<Segment> sentences = sentences(raw);
        if (sentences.size() >= 2) {
            int i = 0;
            for (Segment sentence : sentences) {
                i++;
                String text = clean(sentence.text());
                if (text.length() < 6) continue;
                drafts.add(new Draft(key + "-" + i, "第" + i + "句", drafts.size(), text,
                        inferRole(text, null), "按句切分", null));
            }
            if (!drafts.isEmpty()) return drafts;
        }

        drafts.add(new Draft(key + "-1", "全文", 0, clean(raw), inferRole(raw, null), "未再细分", null));
        return drafts;
    }

    private record Segment(String source, int start, int end, int markerEnd) {
        String text() {
            return source.substring(start, end);
        }

        String body() {
            return source.substring(markerEnd, end);
        }
    }

    private List<Segment> segments(String text, Pattern pattern) {
        List<Segment> out = new ArrayList<>();
        Matcher m = pattern.matcher(text);
        List<int[]> marks = new ArrayList<>();
        while (m.find()) {
            marks.add(new int[]{m.start(), m.end()});
        }
        for (int i = 0; i < marks.size(); i++) {
            int end = i + 1 < marks.size() ? marks.get(i + 1)[0] : text.length();
            out.add(new Segment(text, marks.get(i)[0], end, marks.get(i)[1]));
        }
        return out;
    }

    private List<Segment> sentences(String text) {
        List<Segment> out = new ArrayList<>();
        int start = 0;
        for (int i = 0; i < text.length(); i++) {
            char ch = text.charAt(i);
            if (ch == '。' || ch == '；' || ch == ';') {
                int end = i + 1;
                out.add(new Segment(text, start, end, start));
                start = end;
            }
        }
        if (start < text.length()) {
            out.add(new Segment(text, start, text.length(), start));
        }
        return out;
    }

    private static String clauseKey(Clause clause) {
        String no = clause.getClauseNo() == null ? String.valueOf(clause.getId()) : clause.getClauseNo();
        return no.replaceAll("[\\s第条]", "");
    }

    private static String clean(String text) {
        return text == null ? "" : text.replaceAll("[\\s\\u3000]+", " ").trim();
    }

    private static String cn(int n) {
        String[] digits = {"零", "一", "二", "三", "四", "五", "六", "七", "八", "九", "十"};
        if (n <= 10) return digits[n];
        if (n < 20) return "十" + digits[n - 10];
        return String.valueOf(n);
    }

    private static String introRole(String intro) {
        if (intro == null || intro.isBlank()) return null;
        String s = intro.replaceAll("\\s+", "");
        if (s.contains("本办法所称") || s.contains("是指")) return ClauseItem.DEFINITION;
        // “合同的内容应包括但不限于下列条款”是必备条款清单（条件），不是开放列举。
        if (s.contains("应当包括") || s.contains("应包括") || s.contains("应当具备")) {
            return ClauseItem.CONDITION;
        }
        if (s.contains("包括但不限于")) return ClauseItem.OPEN_LIST;
        if (s.contains("可以") && (s.contains("情形") || s.contains("方式"))) return ClauseItem.PERMISSION;
        if (s.contains("下列行为") || s.contains("下列情形") || s.contains("之一")) return ClauseItem.VIOLATION;
        if (s.contains("应当具备") || s.contains("条件")) return ClauseItem.CONDITION;
        return null;
    }

    private static String inferRole(String text, String parentRole) {
        if (text == null) return ClauseItem.OBLIGATION;
        String s = text.replaceAll("\\s+", "");
        if (s.contains("应当包括") || s.contains("应包括") || s.contains("应当具备")) {
            return ClauseItem.CONDITION;
        }
        if (s.contains("本办法所称") || s.contains("是指") || s.contains("包括但不限于")) {
            return ClauseItem.DEFINITION;
        }
        if (parentRole != null) {
            return parentRole;
        }
        if (s.contains("报批") || s.contains("备案") || s.contains("审批") || s.contains("公示")
                || s.contains("征询") || s.contains("会议") || s.contains("申请") || s.contains("程序")) {
            return ClauseItem.PROCEDURE;
        }
        if (s.contains("不得") || s.contains("禁止") || s.contains("严禁") || s.contains("未经")) {
            return ClauseItem.VIOLATION;
        }
        if (s.contains("应当") || s.contains("须") || s.contains("必须")) {
            return ClauseItem.OBLIGATION;
        }
        if (s.contains("可以")) {
            return ClauseItem.PERMISSION;
        }
        return ClauseItem.OBLIGATION;
    }
}
