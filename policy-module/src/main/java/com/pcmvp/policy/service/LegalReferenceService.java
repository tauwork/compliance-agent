package com.pcmvp.policy.service;

import com.pcmvp.policy.domain.ClauseItem;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 外部法律引用识别。
 *
 * <p>“不得违反《中华人民共和国合同法》的规定”不是可判定条件，而是外部规范引用。
 * 这里只记录引用、法名、条号、是否已废止；默认不生成规则。
 */
@Service
public class LegalReferenceService {

    private static final Logger log = LoggerFactory.getLogger(LegalReferenceService.class);

    private static final Pattern LAW = Pattern.compile("《([^》]{2,64})》");
    private static final Pattern ARTICLE = Pattern.compile("第[一二三四五六七八九十百零\\d]{1,8}条(?:第[一二三四五六七八九十\\d]{1,4}款)?");

    private final JdbcTemplate jdbc;

    public LegalReferenceService(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @Transactional
    public int extract(Long policyId, List<ClauseItem> items) {
        jdbc.update("DELETE FROM legal_reference WHERE policy_id = ?", policyId);
        if (items == null || items.isEmpty()) return 0;
        int count = 0;
        for (ClauseItem item : items) {
            String text = item.getItemText() == null ? "" : item.getItemText();
            Matcher m = LAW.matcher(text);
            while (m.find()) {
                String lawName = m.group(1).trim();
                String article = null;
                Matcher am = ARTICLE.matcher(text.substring(m.end()));
                if (am.find()) article = am.group();
                Map<String, Object> law = lookup(lawName);
                String status;
                String note = null;
                Long lawId = null;
                if (law == null) {
                    status = "UNRESOLVED";
                    note = "法律未入库，需人工确认";
                } else {
                    lawId = ((Number) law.get("id")).longValue();
                    String lawStatus = String.valueOf(law.get("status"));
                    if ("REPEALED".equals(lawStatus)) {
                        status = "OUTDATED";
                        note = "引用法律已废止" + (law.get("replacement") == null
                                ? "" : "，替代：" + law.get("replacement"));
                    } else {
                        status = "RESOLVED";
                    }
                }
                jdbc.update("""
                        INSERT INTO legal_reference
                          (policy_id, clause_id, item_id, raw_text, law_name, law_article,
                           relation_type, status, external_law_id, note)
                        VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                        """, policyId, item.getClauseId(), item.getId(), m.group(), lawName, article,
                        relation(text), status, lawId, note);
                count++;
            }
        }
        log.info("legal references extracted policyId={} refs={}", policyId, count);
        return count;
    }

    public List<Map<String, Object>> list(Long policyId) {
        return jdbc.queryForList("""
                SELECT r.id, r.clause_id, r.item_id, r.raw_text, r.law_name, r.law_article,
                       r.status, r.note, r.external_law_id,
                       l.status AS law_status, l.replacement,
                       i.item_no, i.role
                FROM legal_reference r
                LEFT JOIN external_law l ON l.id = r.external_law_id
                LEFT JOIN clause_item i ON i.id = r.item_id
                WHERE r.policy_id = ?
                ORDER BY r.clause_id, i.seq
                """, policyId);
    }

    private Map<String, Object> lookup(String lawName) {
        String shortName = lawName.replace("中华人民共和国", "").replace("《", "").replace("》", "").trim();
        List<Map<String, Object>> rows = jdbc.queryForList("""
                SELECT id, status, replacement FROM external_law
                WHERE name = ? OR short_name = ? OR replace(name, '中华人民共和国', '') = ?
                LIMIT 1
                """, lawName, shortName, shortName);
        return rows.isEmpty() ? null : rows.get(0);
    }

    private static String relation(String text) {
        if (text.contains("不得违反")) return "NOT_VIOLATE";
        if (text.contains("依照") || text.contains("根据") || text.contains("按照")) return "APPLY";
        if (text.contains("符合")) return "COMPLY";
        return "REFER";
    }
}
