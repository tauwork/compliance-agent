package com.pcmvp.agent.chat;

/**
 * 一条召回依据（chunk / 回退 clause / QA）。
 * <p>clauseId 是引用去重的依据；前言/表格等没有父条款时按 chunkId 去重。
 */
public record ChatHit(
        Long policyId,
        String policyTitle,
        Long clauseId,
        String clauseNo,
        Long chunkId,
        Long qaId,
        Integer partNo,
        String unitType,
        String heading,
        Integer page,
        String content,
        double score) {

    /** 引用展示标签：第X条（第n部分/表格）或 表格/前言/段落/问答。 */
    public String label() {
        if ("qa".equals(unitType)) {
            return clauseNo == null || clauseNo.isBlank() ? "问答" : clauseNo + "（问答）";
        }
        if (clauseNo != null && !clauseNo.isBlank()) {
            StringBuilder sb = new StringBuilder(clauseNo);
            int part = partNo == null ? 1 : partNo;
            if (part > 1) {
                sb.append("（第").append(part).append("部分）");
            }
            if ("table".equals(unitType)) {
                sb.append("（表格）");
            }
            return sb.toString();
        }
        if ("table".equals(unitType)) {
            return heading == null || heading.isBlank() ? "表格" : "表格：" + heading;
        }
        if ("preamble".equals(unitType)) {
            return "前言";
        }
        if ("paragraph".equals(unitType)) {
            return heading == null || heading.isBlank() ? "段落" : "段落：" + heading;
        }
        if ("qa".equals(unitType)) {
            return "问答";
        }
        return heading == null ? "" : heading;
    }
}
