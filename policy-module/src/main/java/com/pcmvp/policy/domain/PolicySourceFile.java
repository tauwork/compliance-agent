package com.pcmvp.policy.domain;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.time.LocalDate;
import java.time.LocalDateTime;

/**
 * 政策原始文件与解析草稿。
 * <p>草稿阶段 policy_id 为空，确认入库后回填；哈希与解析状态只在这里维护，policy 表不重复存。
 * text_content 与 blocks_json 成对保存，确认入库时即使跨请求也能重建分片与锚点。
 */
@Getter
@Setter
@NoArgsConstructor
@TableName("policy_source_file")
public class PolicySourceFile {

    /** 解析状态：解析中 */
    public static final String STATUS_PARSING = "parsing";
    /** 解析状态：可直接确认 */
    public static final String STATUS_READY = "ready";
    /** 解析状态：需人工校对后才能确认 */
    public static final String STATUS_NEEDS_REVIEW = "needs_review";
    /** 解析状态：解析失败（文件损坏、编码异常等，重试有意义） */
    public static final String STATUS_FAILED = "failed";
    /**
     * 解析状态：暂不支持（含扫描页的文件在 OCR 未启用时一律落到这里）。
     * <p>刻意与 failed 区分：failed 是对用户说"这次没成功，可以再试"，
     * unsupported 是对用户说"这条路现在走不通，请换粘贴全文"。
     * 混用会让用户反复点重试，以为是系统故障。
     */
    public static final String STATUS_UNSUPPORTED = "unsupported";
    /** 解析状态：已确认入库 */
    public static final String STATUS_CONFIRMED = "confirmed";

    /** OCR 状态：无需 OCR（文本层直接可读） */
    public static final String OCR_NONE = "none";
    /** OCR 状态：已入队 */
    public static final String OCR_QUEUED = "queued";
    /** OCR 状态：识别中 */
    public static final String OCR_RUNNING = "running";
    /** OCR 状态：识别完成 */
    public static final String OCR_DONE = "done";
    /** OCR 状态：识别失败 */
    public static final String OCR_FAILED = "failed";

    @TableId(type = IdType.AUTO)
    private Long id;

    private Long policyId;

    private Long libraryId;

    private String fileHash;

    private String parserVersion;

    private String originalName;

    private String mimeType;

    private Long sizeBytes;

    private String storagePath;

    private String sourceType;

    private String parseStatus;

    private Integer pageCount;

    private Integer charCount;

    /** 条款号命中率 0~1，null 表示文本里没有任何条款号候选 */
    private java.math.BigDecimal clauseHintRatio;

    private java.math.BigDecimal ocrConfidence;

    /** none/queued/running/done/failed。与 parseStatus 分离，前端据此显示进度 */
    private String ocrState;

    private String ocrEngine;

    private Integer ocrPagesTotal;

    private Integer ocrPagesDone;

    /** OCR 完成后的质量提示：页级缺字、置信度低等，不阻断入库但提示人工校对 */
    private String ocrMessage;

    private LocalDateTime ocrStartedAt;

    private LocalDateTime ocrFinishedAt;

    private String draftTitle;

    private String draftDocNo;

    private String draftIssuer;

    private LocalDate draftEffectDate;

    private LocalDate draftExpireDate;

    private String textContent;

    private String blocksJson;

    private String errorMessage;

    private LocalDateTime createdAt;

    private LocalDateTime updatedAt;
}
