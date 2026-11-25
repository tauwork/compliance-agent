package com.pcmvp.llm.usage;

import com.pcmvp.llm.LlmProperties;
import com.pcmvp.llm.usage.dto.DailyAggRow;
import com.pcmvp.llm.usage.dto.PurposeAggRow;
import com.pcmvp.llm.usage.dto.SummaryAggRow;
import com.pcmvp.llm.usage.dto.UsageDetailRow;
import com.pcmvp.llm.usage.dto.UserAggRow;
import com.pcmvp.llm.usage.mapper.LlmUsageMapper;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 用量看板聚合服务。
 *
 * 口径约定：
 * - token 来自真实 usage（prompt_tokens IS NOT NULL）；无采集行返回 NULL，不补 0、不估算。
 * - 调用次数 COUNT(*) 不受 token 条件限制，历史调用也计入。
 * - tokenSince = 第一条真实采集 token 的日期；该日期之前的 daily.tokens 固定为 null。
 * - 成本单价来自配置；未配置时 costCNY 返回 null，前端显示 —。
 * - byUser 不 join sys_user，只返回 userId + tokens + calls，名字由前端用 session.users 映射。
 */
@Service
public class LlmUsageService {

    private static final Map<String, String> PURPOSE_LABELS = Map.of(
            "decompose", "政策拆解",
            "chat", "对话助手",
            "analyze", "AI归因");

    private static final String UNKNOWN_PURPOSE = "未标注";
    private static final BigDecimal MILLION = BigDecimal.valueOf(1_000_000);

    private final LlmUsageMapper mapper;
    private final LlmProperties props;

    public LlmUsageService(LlmUsageMapper mapper, LlmProperties props) {
        this.mapper = mapper;
        this.props = props;
    }

    public Map<String, Object> usage(LocalDate from, LocalDate to, Long userId) {
        LocalDateTime fromTs = from.atStartOfDay();
        LocalDateTime toExclusive = to.plusDays(1).atStartOfDay();

        LocalDate tokenSince = mapper.tokenSince();
        SummaryAggRow summary = mapper.summary(fromTs, toExclusive, userId);
        if (summary == null) {
            summary = new SummaryAggRow();
        }

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("range", range(from, to));
        out.put("tokenSince", tokenSince);
        out.put("summary", summaryView(summary));
        out.put("daily", dailyView(from, to, tokenSince, userId, fromTs, toExclusive));
        out.put("byPurpose", purposeView(summary, fromTs, toExclusive, userId));
        out.put("byUser", userView(fromTs, toExclusive, userId));
        return out;
    }

    public List<UsageDetailRow> details(LocalDate from, LocalDate to, Long userId, int limit) {
        int safeLimit = Math.max(1, Math.min(limit, 5000));
        return mapper.details(from.atStartOfDay(), to.plusDays(1).atStartOfDay(), userId, safeLimit);
    }

    private Map<String, Object> range(LocalDate from, LocalDate to) {
        Map<String, Object> range = new LinkedHashMap<>();
        range.put("from", from.toString());
        range.put("to", to.toString());
        return range;
    }

    private Map<String, Object> summaryView(SummaryAggRow s) {
        Long totalTokens = s.getTotalTokens();
        Long promptTokens = s.getPromptTokens();
        Long completionTokens = s.getCompletionTokens();
        long callCount = s.getCallCount() == null ? 0L : s.getCallCount();
        long activeUsers = s.getActiveUsers() == null ? 0L : s.getActiveUsers();
        long recorded = s.getSuccessRecorded() == null ? 0L : s.getSuccessRecorded();

        Map<String, Object> summary = new LinkedHashMap<>();
        summary.put("totalTokens", totalTokens);
        summary.put("promptTokens", promptTokens);
        summary.put("completionTokens", completionTokens);
        summary.put("callCount", callCount);
        summary.put("successRate", recorded == 0 ? null
                : round4((s.getSuccessCount() == null ? 0L : s.getSuccessCount()) / (double) recorded));
        summary.put("costCNY", costOf(promptTokens, completionTokens));
        summary.put("activeUsers", activeUsers);
        summary.put("avgTokensPerUser", totalTokens == null || activeUsers == 0
                ? null : Math.round(totalTokens / (double) activeUsers));
        return summary;
    }

    private List<Map<String, Object>> dailyView(LocalDate from, LocalDate to, LocalDate tokenSince, Long userId,
                                                LocalDateTime fromTs, LocalDateTime toExclusive) {
        Map<LocalDate, DailyAggRow> rows = new HashMap<>();
        for (DailyAggRow row : mapper.daily(fromTs, toExclusive, userId)) {
            if (row.getDay() != null) {
                rows.put(row.getDay(), row);
            }
        }

        List<Map<String, Object>> daily = new ArrayList<>();
        for (LocalDate day = from; !day.isAfter(to); day = day.plusDays(1)) {
            DailyAggRow row = rows.get(day);
            // token 自 X 日起统计：X 之前（或尚无采集）固定 null，前端画断点而不是 0。
            boolean collected = tokenSince != null && !day.isBefore(tokenSince);
            Long tokens = collected && row != null ? row.getTokens() : null;
            Long promptTokens = collected && row != null ? row.getPromptTokens() : null;
            Long completionTokens = collected && row != null ? row.getCompletionTokens() : null;

            Map<String, Object> item = new LinkedHashMap<>();
            item.put("date", day.toString());
            item.put("tokens", tokens);
            item.put("promptTokens", promptTokens);
            item.put("completionTokens", completionTokens);
            item.put("calls", row == null || row.getCalls() == null ? 0L : row.getCalls());
            item.put("costCNY", costOf(promptTokens, completionTokens));
            daily.add(item);
        }
        return daily;
    }

    private List<Map<String, Object>> purposeView(SummaryAggRow summary, LocalDateTime fromTs,
                                                  LocalDateTime toExclusive, Long userId) {
        long totalTokens = summary.getTotalTokens() == null ? 0L : summary.getTotalTokens();
        List<Map<String, Object>> out = new ArrayList<>();
        for (PurposeAggRow row : mapper.byPurpose(fromTs, toExclusive, userId)) {
            String purpose = row.getPurpose();
            Long tokens = row.getTokens();
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("purpose", purpose == null ? "unknown" : purpose);
            item.put("label", purpose == null ? UNKNOWN_PURPOSE
                    : PURPOSE_LABELS.getOrDefault(purpose, purpose));
            item.put("tokens", tokens);
            item.put("calls", row.getCalls() == null ? 0L : row.getCalls());
            item.put("ratio", totalTokens <= 0 || tokens == null ? 0.0
                    : round4(tokens / (double) totalTokens));
            out.add(item);
        }
        return out;
    }

    private List<Map<String, Object>> userView(LocalDateTime fromTs, LocalDateTime toExclusive, Long userId) {
        List<Map<String, Object>> out = new ArrayList<>();
        for (UserAggRow row : mapper.byUser(fromTs, toExclusive, userId)) {
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("userId", row.getUserId());
            item.put("tokens", row.getTokens());
            item.put("calls", row.getCalls() == null ? 0L : row.getCalls());
            out.add(item);
        }
        return out;
    }

    /**
     * 成本 = 输入token/1e6 × 输入单价 + 输出token/1e6 × 输出单价。
     * 任一单价或任一 token 缺失 → null（未配置 / 未采集），前端显示 —，绝不硬编码价格、绝不显示 0.00。
     */
    private BigDecimal costOf(Long promptTokens, Long completionTokens) {
        BigDecimal promptPrice = props.getPromptPricePerMillion();
        BigDecimal completionPrice = props.getCompletionPricePerMillion();
        if (promptPrice == null || completionPrice == null
                || promptTokens == null || completionTokens == null) {
            return null;
        }
        BigDecimal promptCost = BigDecimal.valueOf(promptTokens)
                .multiply(promptPrice).divide(MILLION, 6, RoundingMode.HALF_UP);
        BigDecimal completionCost = BigDecimal.valueOf(completionTokens)
                .multiply(completionPrice).divide(MILLION, 6, RoundingMode.HALF_UP);
        return promptCost.add(completionCost).setScale(4, RoundingMode.HALF_UP);
    }

    private static double round4(double value) {
        return Math.round(value * 10000.0) / 10000.0;
    }
}
