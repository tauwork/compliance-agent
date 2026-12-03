package com.pcmvp.agent.retrieval;

import com.pcmvp.policy.search.SearchParams;
import com.pcmvp.policy.search.SearchProperties;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 结构通道：条款号（第X条）/ 文号（…〔2024〕1号）精确匹配。
 * <p>只做精确/前缀召回，不做模糊打分。
 */
@Component
public class StructuredRecallChannel implements RecallChannel {

    private static final Pattern CLAUSE_NO = Pattern.compile("第[一二三四五六七八九十百零〇0-9]+条");
    private static final Pattern DOC_NO = Pattern.compile(
            "[\\u4e00-\\u9fa5A-Za-z]{2,24}[〔\\[（(]\\d{4}[〕\\]）)]\\d+号");

    private final JdbcTemplate jdbc;
    private final SearchProperties props;

    public StructuredRecallChannel(JdbcTemplate jdbc, SearchProperties props) {
        this.jdbc = jdbc;
        this.props = props;
    }

    @Override
    public String name() {
        return "structured";
    }

    @Override
    public List<Candidate> recall(SearchQuery q, int limit) {
        return recall(q, limit, SearchParams.of(props));
    }

    /**
     * 带参数版本：开关必须跟着档位走，否则 E2/E3 的 {@code structuredEnabled=false}
     * 到这里被单例读回来，三个档位跑的是同一套通道。
     *
     * <p>{@link RecallChannel} 接口没有 {@code SearchParams} 形参，也<b>不要</b>为它加：
     * 接口一加，所有通道（含未来第三方通道）都被迫接一个它们可能用不到的参数类型。
     * 这里用重载即可 —— {@code HybridRecallService} 持有的是具体类型，重载能被直接调到。
     */
    public List<Candidate> recall(SearchQuery q, int limit, SearchParams params) {
        if (!params.structuredEnabled() || q.policyIds().isEmpty()) {
            return List.of();
        }
        String clauseNo = extract(CLAUSE_NO, q.question());
        String docNo = extract(DOC_NO, q.question());
        if (clauseNo == null && docNo == null) {
            return List.of();
        }
        // 存量数据同时存在“第八条”和“第8条”，两种写法都要能精确命中
        List<String> variants = clauseVariants(clauseNo);
        String in = SqlSupport.in(q.policyIds().size());
        String sql = """
                SELECT DISTINCT c.id
                FROM policy_chunk c
                JOIN policy p ON p.id = c.policy_id
                LEFT JOIN clause cl ON cl.id = c.clause_id
                WHERE c.enabled
                  AND c.unit_type IN ('clause','table','preamble','paragraph')
                  AND c.policy_id IN (%s)
                  AND ((? IS NOT NULL AND cl.clause_no IN (?,?,?,?))
                       OR (? IS NOT NULL AND p.doc_no = ?))
                ORDER BY c.id
                LIMIT ?
                """.formatted(in);
        int max = Math.max(1, limit);
        List<Long> ids = jdbc.query(sql, ps -> {
            int i = 1;
            ps.setString(i++, clauseNo);
            for (int v = 0; v < 4; v++) {
                ps.setString(i++, v < variants.size() ? variants.get(v) : null);
            }
            ps.setString(i++, docNo);
            ps.setString(i++, docNo);
            for (Long id : q.policyIds()) ps.setLong(i++, id);
            ps.setInt(i, max);
        }, (rs, i) -> rs.getLong(1));
        List<Candidate> out = new ArrayList<>(ids.size());
        for (int i = 0; i < ids.size(); i++) {
            out.add(new Candidate(ids.get(i), name(), i + 1, 1.0));
        }
        return out;
    }

    private static String extract(Pattern p, String text) {
        if (text == null) return null;
        Matcher m = p.matcher(text);
        return m.find() ? m.group() : null;
    }

    private static List<String> clauseVariants(String clauseNo) {
        if (clauseNo == null) return List.of();
        List<String> out = new ArrayList<>();
        out.add(clauseNo);
        String body = clauseNo.replaceFirst("^第", "").replaceFirst("条$", "");
        int n = parseNumber(body);
        if (n > 0) {
            add(out, "第" + n + "条");
            add(out, "第" + chineseNumber(n) + "条");
        }
        return out;
    }

    private static void add(List<String> out, String v) {
        if (!out.contains(v)) out.add(v);
    }

    private static final String CN = "零一二三四五六七八九";

    private static int parseNumber(String s) {
        if (s == null || s.isBlank()) return -1;
        if (s.chars().allMatch(Character::isDigit)) {
            try {
                return Integer.parseInt(s);
            } catch (NumberFormatException e) {
                return -1;
            }
        }
        int total = 0;
        int cur = 0;
        for (char c : s.toCharArray()) {
            int d = CN.indexOf(c);
            if (d >= 0) {
                cur = d;
            } else if (c == '十') {
                total += (cur == 0 ? 1 : cur) * 10;
                cur = 0;
            } else if (c == '百') {
                total += (cur == 0 ? 1 : cur) * 100;
                cur = 0;
            } else {
                return -1;
            }
        }
        return total + cur;
    }

    private static String chineseNumber(int n) {
        if (n <= 0) return "";
        if (n < 10) return String.valueOf(CN.charAt(n));
        if (n < 20) return "十" + (n % 10 == 0 ? "" : CN.charAt(n % 10));
        if (n < 100) {
            return CN.charAt(n / 10) + "十" + (n % 10 == 0 ? "" : String.valueOf(CN.charAt(n % 10)));
        }
        if (n < 1000) {
            String rest = n % 100 == 0 ? "" : (n % 100 < 10 ? "零" + CN.charAt(n % 100) : chineseNumber(n % 100));
            return CN.charAt(n / 100) + "百" + rest;
        }
        return String.valueOf(n);
    }
}
