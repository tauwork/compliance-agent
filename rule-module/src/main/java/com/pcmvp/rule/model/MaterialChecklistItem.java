package com.pcmvp.rule.model;

import java.util.List;

/**
 * 申报材料核对模板行：由 published 规则 dsl（field=declaration_material）聚合而来。
 * 材料名/内容名逐字来自条款原文，是数据不是字段。
 *
 * @param materialName 材料名（规则 value，逐字原文）
 * @param required     是否无条件必交（false 表示规则带前置条件，如"公开招租的，提供底价依据"）
 * @param contents     该材料应写明的内容清单（stated 规则的 content，逐字原文）
 * @param source       published | draft（draft 仅预发/演示口径，includeDrafts=true 时出现）
 */
public record MaterialChecklistItem(String materialName, boolean required, List<String> contents, String source) {
}
