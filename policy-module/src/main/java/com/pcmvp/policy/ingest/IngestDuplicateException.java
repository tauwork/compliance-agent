package com.pcmvp.policy.ingest;

/**
 * 同一文件（同哈希、同解析器版本）已确认入库。
 * 用异常携带 policyId，让控制器能返回结构化 409 而不是一句无法处理的错误文本。
 */
public class IngestDuplicateException extends RuntimeException {

    private final Long policyId;
    private final Long fileId;

    public IngestDuplicateException(Long policyId, Long fileId) {
        super("该文件已入库");
        this.policyId = policyId;
        this.fileId = fileId;
    }

    public Long policyId() {
        return policyId;
    }

    public Long fileId() {
        return fileId;
    }
}
