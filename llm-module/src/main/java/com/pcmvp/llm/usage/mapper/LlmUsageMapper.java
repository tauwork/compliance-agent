package com.pcmvp.llm.usage.mapper;

import com.pcmvp.llm.usage.dto.DailyAggRow;
import com.pcmvp.llm.usage.dto.PurposeAggRow;
import com.pcmvp.llm.usage.dto.SummaryAggRow;
import com.pcmvp.llm.usage.dto.UsageDetailRow;
import com.pcmvp.llm.usage.dto.UserAggRow;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;

/**
 * 用量聚合查询。
 *
 * 口径（不可混用）：
 * - token 聚合一律只统计 prompt_tokens IS NOT NULL 的行；无采集行时 SUM 返回 NULL，不补 0。
 * - 调用次数 COUNT(*) 含改造前历史行（历史调用真实发生过）。
 * - 时间过滤为左闭右开 [from, toExclusive)，由 Service 把闭区间 to 转成 to+1 天。
 */
@Mapper
public interface LlmUsageMapper {

    /** 第一条真实采集 token 的日期；无采集数据时返回 NULL。不写死迁移日期。 */
    @Select("SELECT CAST(MIN(created_at) AS date) FROM llm_call_log WHERE prompt_tokens IS NOT NULL")
    LocalDate tokenSince();

    @Select("""
            <script>
            SELECT
              SUM(CASE WHEN prompt_tokens IS NOT NULL THEN total_tokens END) AS total_tokens,
              SUM(CASE WHEN prompt_tokens IS NOT NULL THEN prompt_tokens END) AS prompt_tokens,
              SUM(CASE WHEN prompt_tokens IS NOT NULL THEN completion_tokens END) AS completion_tokens,
              COUNT(*) AS call_count,
              SUM(CASE WHEN success = 1 THEN 1 ELSE 0 END) AS success_count,
              SUM(CASE WHEN success IS NOT NULL THEN 1 ELSE 0 END) AS success_recorded,
              COUNT(DISTINCT CASE WHEN user_id IS NOT NULL THEN user_id END) AS active_users
            FROM llm_call_log
            WHERE created_at &gt;= #{from} AND created_at &lt; #{toExclusive}
            <if test="userId != null">AND user_id = #{userId}</if>
            </script>
            """)
    SummaryAggRow summary(@Param("from") LocalDateTime from,
                          @Param("toExclusive") LocalDateTime toExclusive,
                          @Param("userId") Long userId);

    @Select("""
            <script>
            SELECT CAST(created_at AS date) AS day,
                   COUNT(*) AS calls,
                   SUM(CASE WHEN prompt_tokens IS NOT NULL THEN total_tokens END) AS tokens,
                   SUM(CASE WHEN prompt_tokens IS NOT NULL THEN prompt_tokens END) AS prompt_tokens,
                   SUM(CASE WHEN prompt_tokens IS NOT NULL THEN completion_tokens END) AS completion_tokens
            FROM llm_call_log
            WHERE created_at &gt;= #{from} AND created_at &lt; #{toExclusive}
            <if test="userId != null">AND user_id = #{userId}</if>
            GROUP BY CAST(created_at AS date)
            ORDER BY day
            </script>
            """)
    List<DailyAggRow> daily(@Param("from") LocalDateTime from,
                            @Param("toExclusive") LocalDateTime toExclusive,
                            @Param("userId") Long userId);

    @Select("""
            <script>
            SELECT purpose,
                   SUM(CASE WHEN prompt_tokens IS NOT NULL THEN total_tokens END) AS tokens,
                   COUNT(*) AS calls
            FROM llm_call_log
            WHERE created_at &gt;= #{from} AND created_at &lt; #{toExclusive}
            <if test="userId != null">AND user_id = #{userId}</if>
            GROUP BY purpose
            ORDER BY tokens DESC, calls DESC
            </script>
            """)
    List<PurposeAggRow> byPurpose(@Param("from") LocalDateTime from,
                                  @Param("toExclusive") LocalDateTime toExclusive,
                                  @Param("userId") Long userId);

    @Select("""
            <script>
            SELECT user_id,
                   SUM(CASE WHEN prompt_tokens IS NOT NULL THEN total_tokens END) AS tokens,
                   COUNT(*) AS calls
            FROM llm_call_log
            WHERE created_at &gt;= #{from} AND created_at &lt; #{toExclusive}
              AND user_id IS NOT NULL
            <if test="userId != null">AND user_id = #{userId}</if>
            GROUP BY user_id
            ORDER BY tokens DESC, calls DESC
            </script>
            """)
    List<UserAggRow> byUser(@Param("from") LocalDateTime from,
                            @Param("toExclusive") LocalDateTime toExclusive,
                            @Param("userId") Long userId);

    @Select("""
            <script>
            SELECT id, created_at, user_id, purpose, model,
                   prompt_tokens, completion_tokens, total_tokens, latency_ms, success
            FROM llm_call_log
            WHERE created_at &gt;= #{from} AND created_at &lt; #{toExclusive}
            <if test="userId != null">AND user_id = #{userId}</if>
            ORDER BY created_at DESC, id DESC
            LIMIT #{limit}
            </script>
            """)
    List<UsageDetailRow> details(@Param("from") LocalDateTime from,
                                 @Param("toExclusive") LocalDateTime toExclusive,
                                 @Param("userId") Long userId,
                                 @Param("limit") int limit);
}
