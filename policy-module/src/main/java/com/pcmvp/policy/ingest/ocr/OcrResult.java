package com.pcmvp.policy.ingest.ocr;

/**
 * 单页 OCR 结果。
 *
 * @param text       识别出的文本，可能为空（页面没有文字）
 * @param confidence 引擎给出的置信度 0~1，未提供时为 null —— 不猜一个数字出来
 * @param engine     引擎标识，写进 policy_source_file.ocr_engine 便于追溯
 */
public record OcrResult(String text, Double confidence, String engine) {

    public static OcrResult empty(String engine) {
        return new OcrResult("", null, engine);
    }
}
