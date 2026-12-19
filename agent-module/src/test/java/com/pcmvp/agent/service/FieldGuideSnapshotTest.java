package com.pcmvp.agent.service;

import com.pcmvp.policy.structure.semantic.SemanticLexiconRegistry;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * prompt 字节级基线：字段指南改由 field-guide.yml 渲染后，输出必须与旧
 * appendFieldGuide（阶段1修正后的基线，提交 64bd7f5/9e4c385）逐字节一致——
 * prompt 文本变化会直接改变 LLM 拆解结果，回归成本失控。
 * 有意修改指南文案时：更新对应基线（内容哈希自动并入 prompt_version，
 * 见 DecomposeService.rulePromptVersion）；Java 侧 prompt 骨架变更才需
 * bump DecomposeService.RULE_PROMPT_VERSION。
 */
class FieldGuideSnapshotTest {

    private final DecomposeService service = new DecomposeService(
            null, null, null, null, null, null, null, null, null, null,
            null, null, null, null, null, null, null, null, null, null,
            null, new SemanticLexiconRegistry("classpath:semantic-roles.yml"),
            new FieldGuideRegistry("classpath:field-guide.yml"));

    private final FieldGuideRegistry registry = new FieldGuideRegistry("classpath:field-guide.yml");

    private String guide(String scenario) {
        StringBuilder sb = new StringBuilder();
        service.appendFieldGuide(sb, scenario);
        return sb.toString();
    }

    @Test
    void leaseGuideIsByteIdenticalToBaseline() {
        assertEquals(LEASE_BASELINE, guide("lease"));
    }

    @Test
    void guaranteeGuideIsByteIdenticalToBaseline() {
        assertEquals(GUARANTEE_BASELINE, guide("guarantee"));
    }

    @Test
    void assetGuideIsByteIdenticalToBaseline() {
        assertEquals(ASSET_BASELINE, guide("asset"));
    }

    @Test
    void contentHashIsTwelveHexAndStable() {
        assertTrue(registry.contentHash().matches("[0-9a-f]{12}"), registry.contentHash());
        assertEquals(registry.contentHash(), new FieldGuideRegistry("classpath:field-guide.yml").contentHash());
    }

    private static final String LEASE_BASELINE = """
            - declaration_material：申报材料核对区数据行，材料名写进 value 而不是字段名。op 只能用 submitted（该材料未提交时命中）或 stated（材料未写明 content 指定内容时命中，需同时给 content）
            - lease_method：字符串，是否公开招租（招租路径），只能取「PUBLIC」（公开招租）或「NON_PUBLIC」（非公开招租）；只表达是否公开招租，不表达公开招标/竞价/竞争性谈判等具体交易方式（具体方式由 lease_trade_method 承载）
            - lease_trade_method：字符串，交易方式（承租人选择方式），只能取 OPEN_BIDDING(公开招标)/AUCTION(竞价)/COMPETITIVE_NEGOTIATION(竞争性谈判)/SINGLE_SOURCE_NEGOTIATION(单一来源谈判)/DIRECT_AGREEMENT(直接协议)/OTHER(其他法定方式)；规则条件可用 in/not_in 表达允许的方式集合；事实侧只填本次实际确定采用的一个方式，材料仅罗列可选方式未确定时留空；与 lease_method（是否公开招租）相互独立，不要互相推导；规则口径：竞争强度由高到低 OPEN_BIDDING > AUCTION > COMPETITIVE_NEGOTIATION > SINGLE_SOURCE_NEGOTIATION，DIRECT_AGREEMENT 仅在符合其合法适用情形时允许；就高不就低，条款允许集合内或更高竞争强度的方式不判违规，只有采用条款未允许且竞争性更低的方式（SINGLE_SOURCE_NEGOTIATION / DIRECT_AGREEMENT）才作为违规命中方向；命中条件使用 SINGLE_SOURCE_NEGOTIATION 或 DIRECT_AGREEMENT 时必须同时引用对应的合法性派生字段（single_source_lawfulness / direct_agreement_lawfulness），合法例外无法自动确认，只生成一条 reviewRequired=true 的规则并填写 checkHint 提示人工核查，不得引用任何证明材料字段；“招租方案/交易方案应当明确交易方式”属于材料/文件应载明事项，用 declaration_material 的 submitted/stated 表达，不得用 lease_trade_method eq OTHER 表达
            - single_source_lawfulness：字符串，派生结论，取 LAWFUL/UNVERIFIED；LAWFUL 表示可由事实自动确认属于合法情形，UNVERIFIED 表示无法自动确认合法、需人工核查是否属于政策规定的适用情形；判断单一来源谈判是否属于合法例外时优先用它；命中条件涉及 lease_trade_method=SINGLE_SOURCE_NEGOTIATION 时必须同时加该字段条件；只生成一条 reviewRequired=true 的规则：lawfulness eq UNVERIFIED 并填写 checkHint 提示人工核查例外情形，不得生成 UNLAWFUL 规则，禁止用 neq LAWFUL / not_in [LAWFUL]
            - direct_agreement_lawfulness：字符串，派生结论，取 LAWFUL/UNVERIFIED；LAWFUL 表示可由事实自动确认属于合法情形，UNVERIFIED 表示无法自动确认合法、需人工核查是否属于政策规定的适用情形；判断直接协议是否属于合法例外时优先用它；命中条件涉及 lease_trade_method=DIRECT_AGREEMENT 时必须同时加该字段条件；只生成一条 reviewRequired=true 的规则：lawfulness eq UNVERIFIED 并填写 checkHint 提示人工核查例外情形，不得生成 UNLAWFUL 规则，禁止用 neq LAWFUL / not_in [LAWFUL]
            - nonpublic_reason：字符串，非公开理由，只能取 R1(公益/国计民生)、R2(同层级)、R3(下属单位)、R4(6个月以内)、R5(涉密)、R6(政府同意)、UNSPECIFIED
            - nonpublic_support：字符串，非公开证明材料，取 COMPLETE 或 MISSING
            - nonpublic_lawfulness：字符串，派生结论，取 LAWFUL/UNLAWFUL/UNVERIFIED；判断非公开是否合法时优先用它；命中条件用到 lease_method 且规则名含「公开招租/非公开」时，必须同时加 nonpublic_lawfulness 条件（非公开可能属于法定例外，只看招租方式会误报）；必须拆成两条互斥规则：lawfulness eq UNLAWFUL 为红灯，lawfulness eq UNVERIFIED 为黄灯并填写 checkHint，禁止用 neq LAWFUL / not_in [LAWFUL] 把确定违规与无法核验混成一条
            - entity_type：字符串，取 GENERAL(普通行政事业单位)/INST_PUBLIC(非参公事业单位)/UNHOOKED(未脱钩经营实体)/INST_ENTERPRISE(事业单位出资企业)；仅当条款义务是特殊主体的审批/决策要求（规则同时引用 investor_approval_no/supervisor_approval_no/city_approval_no 等审批字段）时才用作主体条件，一般主体范围限定由政策适用范围承载，不要写成 entity_type 条件
            - lease_term_months：数值，本次租赁合同（含续租合同）约定的租赁期限（月）。5 年填 60，10 年填 120
            - extension_months：数值，原合同延续执行期限（月）
            - monthly_rent：数值，月租金（万元/月）
            - appraised_rent：数值，评估租金/评估价（万元/月）
            - deposit_amount：数值，押金/履约保证金（万元）
            - rent_arrears：数值，拖欠租金金额（万元）
            - rent_adjust_clause：布尔，合同是否约定每年调整租金
            - sublease_clause：布尔，合同是否明确不得转租；规则口径：命中条件为 sublease_clause eq false 时必须同时引用转租分租例外证明 sublease_support（neq COMPLETE，核验是否属于允许转租的例外情形）与租赁合同是否明确禁止虚增面积、违法加收水电和燃气费等行为的 declaration_material stated 条件，合并为一条 reviewRequired=true 的规则并填写 checkHint 提示人工核验例外情形，不得拆成多条或省略任一条件
            - sublease_support：字符串，同意承租人转租、分租的适用情形证明材料，取 COMPLETE(已提供且符合相应适用情形) 或 MISSING(未提供或不符合)；与具体条款列举情形无关的通用证明；判断是否属于允许转租的合法例外时使用
            - supervisor_approval_no：字符串，主管部门批复/审批文号，空串表示缺失
            - fiscal_filing_no：字符串，财政部门备案号，空串表示缺失
            - investor_approval_no：字符串，出资单位/指定管理人审批文号，空串表示缺失
            - city_approval_no：字符串，市政府/区政府同意文号，空串表示缺失
            - lease_area_sqm：数值，本次租赁合同（含续租合同）约定的出租面积（㎡）
            - annual_rent：数值，年租金（万元）
            - property_status：字符串，NORMAL/SEIZED/DANGEROUS/DISPUTE/COOWNER_REFUSED/OFFICE
            - funding_source：字符串，FISCAL_RENTED(财政资金租入)/FINANCE_LEASE(融资租入)/OWN/OTHER
            - coowner_consent：布尔，共有人是否同意
            - property_use：字符串，物业用途：OFFICE(办公)/COMMERCIAL(商业)/RESIDENTIAL(住宅)/OTHER(工业、仓储、物流等)；条款按用途类别对面积等阈值分档时，每档规则必须同时加 property_use 条件——列举档用 in 列出该档类别，其余档用 not_in 排除已列举类别，否则不同用途类别的单据会互相误报
            - platform_type：拟退役过渡字段，规则 DSL 不得引用；「是否经公共资源交易平台公开招租」由 lease_method（PUBLIC/NON_PUBLIC）承载
            - bid_base_type：字符串，GUIDE(指导价)/APPRAISAL(评估底价)/LAST_CONTRACT(上一轮合同)
            - appraisal_filing_no：字符串，评估报告备案号
            - bidder_count：数值，符合条件的意向承租人数量（报名且经资格审查通过的人数）；报名人数/意向承租人数/符合条件的意向承租人数量为同一口径
            - public_notice_days：数值，公示天数
            - original_base_rent：数值，原招租底价（万元/月）
            - price_cut_ratio：数值，单次降价幅度（0.10 表示 10%）
            - cumulative_price_cut：数值，累计降价幅度
            - price_below_explanation：布尔，低于评估价是否有书面说明
            - decision_meeting：字符串，PARTY_GROUP(党组会)/OFFICE_MEETING(办公会)/OTHER
            - sublease_occurred：布尔，是否实际发生转租
            - public_welfare_terms：布尔，合同是否量化公益内容/考核条款
            - annual_filing_no：字符串，公益考核年度备案号
            - contract_end_date：字符串，合同到期日（yyyy-MM-dd）
            - days_to_expiry：数值，距到期天数
            - special_case_note：布尔，租期超过5年是否有特殊情况说明
            - internal_decision_no：字符串，特殊主体内部决策文号
            - change_type：字符串，AREA/PRICE/TERM/OTHER
            - reapproval_no：字符串，变更重新审批号
            - internal_decision_done：字符串，出租前内部决策是否履行，取 DONE/NOT_DONE/UNKNOWN
            - ownership_proof_type：字符串，权属材料类型，取 CERT(权证)/COMMITMENT(承诺函)/NONE(都没有)
            - office_affairs_opinion_no：字符串，事业单位办公用房出租的机关事务管理部门意见文号，空串表示缺失
            - qualification_conditions：布尔，是否对承租方设置资格条件
            - legal_review_no：字符串，资格条件的法制机构意见文号，空串表示缺失
            - property_coowned：布尔，物业是否为共有产权；共有人同意规则需先满足该条件
            - nonpublic_tenant_proof：布尔，非公开招租是否提供意向承租方主体证明（法人证明/营业执照/身份证复印件）
            - nonpublic_intent_agreement：布尔，非公开招租是否提供意向协议
            - is_renewal：布尔，本次签订的合同本身是否为续租/续签合同（合同名称、首部或背景明确为续租/续签，或承接上一轮/原租赁合同的，填 true；明确为新签首轮合同填 false）；合同中仅约定「租赁期满后续租」的通用条款不代表本次是续租，不得据此填 true；无法判断则省略该字段；条款明确只适用于续租/续签情形时，规则必须以该字段 eq true 作为前置条件
            - original_lease_area_sqm：数值，原租赁合同（上一轮租赁合同）约定的出租面积（㎡）；只从原租赁合同/上一轮租赁合同读取，不得取本次租赁合同面积
            - original_lease_term_months：数值，原租赁合同（上一轮租赁合同）约定的出租期限（月，1年填12）；只从原租赁合同/上一轮租赁合同读取，不得取本次租赁合同期限
            - has_rent_free_clause：布尔，本次租赁合同是否约定了免租期（含免租期、装修期免租等变相免租安排）；有约定填 true，明确没有约定填 false，无法判断则省略该字段
            - third_party_assessment_status：字符串枚举，本次租赁事项涉及的由具有相应资质的第三方机构出具评估/鉴证/检测报告（如续租价格评估报告）的核验状态：QUALIFIED(已提供对应报告，且能确认由具有相应资质的第三方机构出具并对本事项作出评估或确定)/NOT_PROVIDED(本次申报未提供对应报告，无论合同正文是否提及已评估)/UNQUALIFIED(已提供但明确不合格：非对应类型报告、出具机构不具备相应资质、或未针对本事项作出评估)/UNVERIFIABLE(已提供报告，但无法判断机构资质或报告是否针对本事项)。续租等需要第三方评估的场景下必须从四态中选择一个输出，拿不准必须填 UNVERIFIABLE，不得省略；只有明确判断才填 QUALIFIED/UNQUALIFIED
            示例：{"itemRef":"<itemKey>","name":"规则名","reviewRequired":false,"evidenceQuote":"逐字摘自该项原文的依据片段","dsl":[{"field":"字段名","op":"eq","value":"取值"}]}

            """;

    private static final String GUARANTEE_BASELINE = """
            - declaration_material：申报材料核对区数据行，材料名写进 value 而不是字段名。op 只能用 submitted（该材料未提交时命中）或 stated（材料未写明 content 指定内容时命中，需同时给 content）
            - balance_ratio：数值，担保余额占净资产比例（如 0.5）
            - guarantee_amount：数值，担保金额（万元）
            - guaranteeee_rating：字符串，被担保方评级
            - counter_guarantee：布尔，是否落实反担保
            - is_holding_sub：布尔，是否控股子企业
            - resolution_no：字符串，决议文号，空串表示缺失
            - exemption：布尔

            """;

    private static final String ASSET_BASELINE = """
            - declaration_material：申报材料核对区数据行，材料名写进 value 而不是字段名。op 只能用 submitted（该材料未提交时命中）或 stated（材料未写明 content 指定内容时命中，需同时给 content）
            - disposal_mode：字符串枚举，只能取「进场挂牌转让」或「非公开协议转让」
            - exemption：布尔
            - book_value/appraised_value/listing_price/deal_price：数值（万元）
            - resolution_no：字符串，空串表示缺失
            - days_since_assessment：数值（天数）
            - deal_discount：数值（成交价/挂牌价比值，如 0.9）
            示例：{"itemRef":"<itemKey>","name":"非公开协议转让未经审批","reviewRequired":false,"evidenceQuote":"应当进场公开转让","dsl":[{"field":"disposal_mode","op":"eq","value":"非公开协议转让"},{"field":"exemption","op":"eq","value":false}]}

            """;
}
