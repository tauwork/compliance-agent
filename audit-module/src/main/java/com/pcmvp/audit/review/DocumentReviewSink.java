package com.pcmvp.audit.review;

/**
 * 预审和存量扫描落一笔审核记录。实现放在启动模块，避免审核模块反向依赖。
 * decisionViewJson 是本次判定视图的存档（可空），审核记录页点击可回看全貌。
 */
public interface DocumentReviewSink {

    void record(String reviewType, String externalNo, String name, String scenario,
                String reviewText, String result, String summary, String sourceRef, String decisionViewJson);
}
