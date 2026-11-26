package com.pcmvp.policy.ingest.model;

import java.util.List;

/**
 * 解析结果：归一化全文 + 保序块序列 + 元信息。
 * <p>text 与 blocks 必须一起持久化（policy_source_file.text_content / blocks_json）：
 * 确认入库可能发生在下一个 HTTP 请求，甚至容器重启之后。
 */
public record ParsedDocument(String text, List<DocBlock> blocks, DocMeta meta) {
}
