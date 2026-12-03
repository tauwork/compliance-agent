package com.pcmvp.policy.search;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

/**
 * 检索层开关矩阵（§6）。
 * <p>环境变量：SEARCH_MODE / SEARCH_LEXICAL_ENABLED / SEARCH_SEMANTIC_ENABLED /
 * SEARCH_STRUCTURED_ENABLED / FUSION_MODE / RERANK_ENABLED / GATE_MODE。
 *
 * <p><b>本类只持有 env 原始值，不做任何语义判断</b>：是否 hybrid、是否做融合、
 * 归一化后的门禁模式是什么，一律去 {@link SearchParams}（写 {@code SearchParams.of(this).xxx()}）。
 * <b>不要在这里加回派生方法</b>——在这里加一份，就与 {@code SearchParams} 形成两份实现
 * （校验侧放行、运行侧不认的那类静默失效）；而让它反向委托 {@code SearchParams} 会成环，
 * 因为 {@code SearchParams.of()} 已经依赖本类。详见 getter 前那段说明。
 */
@Component
@ConfigurationProperties(prefix = "app.search")
public class SearchProperties {

    /** legacy：A 阶段行为；hybrid：通道 + RRF + rerank + gate。 */
    private String mode = "legacy";

    private boolean lexicalEnabled = true;
    private boolean semanticEnabled = true;
    private boolean structuredEnabled = true;

    /** off / rrf */
    private String fusionMode = "rrf";

    private boolean rerankEnabled = true;

    /** off / shadow / on */
    private String gateMode = "shadow";

    private double gateThreshold = 0.35;
    private boolean gateRequireIntentUnmatchable = true;

    private int rrfK = 60;
    private int topK = 60;
    private int lexicalTopK = 100;
    private int semanticTopK = 60;
    private int structuredTopK = 20;
    private int rerankTopK = 15;

    /** 语义查询的过采样：k_parts = k_sem × partsPerChunkFactor × 2 */
    private int partsPerChunkFactor = 2;

    /** bge-zh 系列 query 侧指令前缀；passage 不加。 */
    private String queryPrefix = "为这个句子生成表示以用于检索相关文章：";

    /** HNSW 会话参数：ef_search 必须 >= 期望返回条数。 */
    private int hnswEfSearch = 200;
    private String hnswIterativeScan = "relaxed_order";

    /** 默认维度；模型配置里 dim 为空时兜底。 */
    private int defaultDim = 1024;

    private int defaultMaxTokens = 512;

    private int embeddingBatchSize = 32;

    /** Worker 轮询间隔与启动延迟（毫秒）。 */
    private long workerDelayMs = 15_000;
    private long workerInitialDelayMs = 20_000;
    private boolean workerEnabled = true;

    /** 启动时补齐 search_text（只补空值，不重写已有值）。 */
    private boolean textBackfillOnStartup = true;

    /** 可选 jieba 用户词典；词典变更后需调用 /api/search/text/backfill?dryRun=false 全量重建。 */
    private String userDict = "";

    /** 测试/离线环境的 TEI 兜底地址；模型配置里有值优先用配置。 */
    private String embeddingBaseUrl = "";
    private String rerankBaseUrl = "";

    /**
     * {@code hybrid()} / {@code fusionRrf()} / {@code normalizedGateMode()} 已删除，<b>不要加回来</b>。
     *
     * <p>本类只持有<b>环境配置的原始字符串</b>，不持有语义。三个语义判断都在
     * {@link SearchParams}（{@code hybrid()} / {@code fusionRrf()} / {@code normalizedGateMode()}），
     * 需要判断时写 {@code SearchParams.of(props).xxx()}。
     *
     * <p>为什么删而不是"让它委托 {@code SearchParams}"——那会成环：
     * {@code SearchParams.of(SearchProperties)} 已经让 {@code SearchParams → SearchProperties} 成立，
     * 反向再依赖一次，为了消除一份重复造出一个环，代价比重复本身大。
     * 而且 {@code SearchParams} 是"语义"的定义方，{@code SearchProperties} 是被依赖方，
     * 让被依赖方去调依赖方，读代码的人会立刻怀疑生命周期。
     *
     * <p>这三个方法当年各只有一到零个调用点（{@code SearchModelService} 一处），
     * 留着不会有人用，只会成为下一次"这份实现看起来在用"的误判素材。
     */
    public String getMode() {
        return mode;
    }

    public void setMode(String mode) {
        this.mode = mode;
    }

    public boolean isLexicalEnabled() {
        return lexicalEnabled;
    }

    public void setLexicalEnabled(boolean lexicalEnabled) {
        this.lexicalEnabled = lexicalEnabled;
    }

    public boolean isSemanticEnabled() {
        return semanticEnabled;
    }

    public void setSemanticEnabled(boolean semanticEnabled) {
        this.semanticEnabled = semanticEnabled;
    }

    public boolean isStructuredEnabled() {
        return structuredEnabled;
    }

    public void setStructuredEnabled(boolean structuredEnabled) {
        this.structuredEnabled = structuredEnabled;
    }

    public String getFusionMode() {
        return fusionMode;
    }

    public void setFusionMode(String fusionMode) {
        this.fusionMode = fusionMode;
    }

    public boolean isRerankEnabled() {
        return rerankEnabled;
    }

    public void setRerankEnabled(boolean rerankEnabled) {
        this.rerankEnabled = rerankEnabled;
    }

    public String getGateMode() {
        return gateMode;
    }

    public void setGateMode(String gateMode) {
        this.gateMode = gateMode;
    }

    public double getGateThreshold() {
        return gateThreshold;
    }

    public void setGateThreshold(double gateThreshold) {
        this.gateThreshold = gateThreshold;
    }

    public boolean isGateRequireIntentUnmatchable() {
        return gateRequireIntentUnmatchable;
    }

    public void setGateRequireIntentUnmatchable(boolean gateRequireIntentUnmatchable) {
        this.gateRequireIntentUnmatchable = gateRequireIntentUnmatchable;
    }

    public int getRrfK() {
        return rrfK;
    }

    public void setRrfK(int rrfK) {
        this.rrfK = rrfK;
    }

    public int getTopK() {
        return topK;
    }

    public void setTopK(int topK) {
        this.topK = topK;
    }

    public int getLexicalTopK() {
        return lexicalTopK;
    }

    public void setLexicalTopK(int lexicalTopK) {
        this.lexicalTopK = lexicalTopK;
    }

    public int getSemanticTopK() {
        return semanticTopK;
    }

    public void setSemanticTopK(int semanticTopK) {
        this.semanticTopK = semanticTopK;
    }

    public int getStructuredTopK() {
        return structuredTopK;
    }

    public void setStructuredTopK(int structuredTopK) {
        this.structuredTopK = structuredTopK;
    }

    public int getRerankTopK() {
        return rerankTopK;
    }

    public void setRerankTopK(int rerankTopK) {
        this.rerankTopK = rerankTopK;
    }

    public int getPartsPerChunkFactor() {
        return partsPerChunkFactor;
    }

    public void setPartsPerChunkFactor(int partsPerChunkFactor) {
        this.partsPerChunkFactor = partsPerChunkFactor;
    }

    public String getQueryPrefix() {
        return queryPrefix;
    }

    public void setQueryPrefix(String queryPrefix) {
        this.queryPrefix = queryPrefix;
    }

    public int getHnswEfSearch() {
        return hnswEfSearch;
    }

    public void setHnswEfSearch(int hnswEfSearch) {
        this.hnswEfSearch = hnswEfSearch;
    }

    public String getHnswIterativeScan() {
        return hnswIterativeScan;
    }

    public void setHnswIterativeScan(String hnswIterativeScan) {
        this.hnswIterativeScan = hnswIterativeScan;
    }

    public int getDefaultDim() {
        return defaultDim;
    }

    public void setDefaultDim(int defaultDim) {
        this.defaultDim = defaultDim;
    }

    public int getDefaultMaxTokens() {
        return defaultMaxTokens;
    }

    public void setDefaultMaxTokens(int defaultMaxTokens) {
        this.defaultMaxTokens = defaultMaxTokens;
    }

    public int getEmbeddingBatchSize() {
        return embeddingBatchSize;
    }

    public void setEmbeddingBatchSize(int embeddingBatchSize) {
        this.embeddingBatchSize = embeddingBatchSize;
    }

    public long getWorkerDelayMs() {
        return workerDelayMs;
    }

    public void setWorkerDelayMs(long workerDelayMs) {
        this.workerDelayMs = workerDelayMs;
    }

    public long getWorkerInitialDelayMs() {
        return workerInitialDelayMs;
    }

    public void setWorkerInitialDelayMs(long workerInitialDelayMs) {
        this.workerInitialDelayMs = workerInitialDelayMs;
    }

    public boolean isWorkerEnabled() {
        return workerEnabled;
    }

    public void setWorkerEnabled(boolean workerEnabled) {
        this.workerEnabled = workerEnabled;
    }

    public boolean isTextBackfillOnStartup() {
        return textBackfillOnStartup;
    }

    public void setTextBackfillOnStartup(boolean textBackfillOnStartup) {
        this.textBackfillOnStartup = textBackfillOnStartup;
    }

    public String getUserDict() {
        return userDict;
    }

    public void setUserDict(String userDict) {
        this.userDict = userDict;
    }

    public String getEmbeddingBaseUrl() {
        return embeddingBaseUrl;
    }

    public void setEmbeddingBaseUrl(String embeddingBaseUrl) {
        this.embeddingBaseUrl = embeddingBaseUrl;
    }

    public String getRerankBaseUrl() {
        return rerankBaseUrl;
    }

    public void setRerankBaseUrl(String rerankBaseUrl) {
        this.rerankBaseUrl = rerankBaseUrl;
    }
}
