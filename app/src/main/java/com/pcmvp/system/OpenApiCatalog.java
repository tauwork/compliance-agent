package com.pcmvp.system;

import java.util.List;

/** 对外可对接的业务接口。内部管理接口不放在这里。 */
public final class OpenApiCatalog {

    public record Endpoint(String group, String method, String path, String summary) {}

    public static final List<Endpoint> ENDPOINTS = List.of(
            new Endpoint("业务单据", "POST", "/api/precheck", "提交资产处置过程单据，并按对应审核场景做预审"),
            new Endpoint("业务单据", "POST", "/api/precheck/guarantee", "提交对外担保过程单据，并按对应审核场景做预审"),
            new Endpoint("业务单据", "POST", "/api/precheck/lease", "提交资产租赁过程单据，并按对应审核场景做预审"),
            new Endpoint("业务单据", "GET", "/api/review/documents", "查询正式单据或过程单据，用 stage=formal|process 区分"),
            new Endpoint("合规审核", "POST", "/api/inspections", "对已入库单据做存量扫描，scenario=all|asset|guarantee|lease"),
            new Endpoint("合规审核", "GET", "/api/review/records", "查询审核记录，type=precheck|stock_scan|manual"),
            new Endpoint("风险预警", "GET", "/api/risk-events", "查询预审和扫描产生的风险事件"),
            new Endpoint("风险预警", "GET", "/api/tickets", "查询整改单"),
            new Endpoint("政策法规", "GET", "/api/policies", "查询知识库中的政策"),
            new Endpoint("政策法规", "GET", "/api/rules", "查询规则集中已发布的规则"),
            new Endpoint("工作台", "POST", "/api/agent/chat", "向 AI 工作台提问，回答附知识库条款"),
            new Endpoint("工作台", "GET", "/api/stats/overview", "读取合规驾驶舱汇总")
    );

    private OpenApiCatalog() {}
}
