package com.pcmvp.policy.structure.semantic;

import java.util.ArrayList;
import java.util.List;

/**
 * 规则模板：按条款号 / 项号前缀 / 文本关键词 / 角色 匹配 clause_item，产出一条规则草稿。
 *
 * <p>匹配条件全部可选，多个条件同时给出时取 AND。
 * name 支持 {itemNo} 占位符，运行时替换为实际项号。
 * 新政策只改 semantic-roles.yml 的 ruleTemplates，不改 Java。
 */
public class RuleTemplate {

    /** 匹配条件（全部可选，AND 关系） */
    private String clauseNo;
    private String itemNoPrefix;
    private String roleMatch;
    private String clauseContentContains;
    private String textContains;
    private List<String> textContainsAny = new ArrayList<>();

    /** 产出 */
    private String name;
    private String severity;
    private List<TemplateCondition> dsl = new ArrayList<>();

    // ---- 匹配 ----

    public boolean matches(String clauseNo, String clauseContent, String itemNo, String itemRole, String itemText) {
        if (this.clauseNo != null && !this.clauseNo.equals(clauseNo)) {
            return false;
        }
        if (this.itemNoPrefix != null && (itemNo == null || !itemNo.startsWith(this.itemNoPrefix))) {
            return false;
        }
        if (this.roleMatch != null && !this.roleMatch.equals(itemRole)) {
            return false;
        }
        if (this.clauseContentContains != null
                && (clauseContent == null || !clauseContent.contains(this.clauseContentContains))) {
            return false;
        }
        String compactText = itemText == null ? "" : itemText.replaceAll("\\s+", "");
        if (this.textContains != null && !compactText.contains(this.textContains)) {
            return false;
        }
        if (!this.textContainsAny.isEmpty()) {
            boolean any = false;
            for (String s : this.textContainsAny) {
                if (compactText.contains(s)) {
                    any = true;
                    break;
                }
            }
            if (!any) {
                return false;
            }
        }
        return true;
    }

    /** name 里的 {itemNo} 替换为实际项号。 */
    public String resolvedName(String itemNo) {
        if (name == null) {
            return "";
        }
        return name.replace("{itemNo}", itemNo == null ? "" : itemNo.trim());
    }

    // ---- getters / setters ----

    public String getClauseNo() {
        return clauseNo;
    }

    public void setClauseNo(String clauseNo) {
        this.clauseNo = clauseNo;
    }

    public String getItemNoPrefix() {
        return itemNoPrefix;
    }

    public void setItemNoPrefix(String itemNoPrefix) {
        this.itemNoPrefix = itemNoPrefix;
    }

    public String getRoleMatch() {
        return roleMatch;
    }

    public void setRoleMatch(String roleMatch) {
        this.roleMatch = roleMatch;
    }

    public String getClauseContentContains() {
        return clauseContentContains;
    }

    public void setClauseContentContains(String clauseContentContains) {
        this.clauseContentContains = clauseContentContains;
    }

    public String getTextContains() {
        return textContains;
    }

    public void setTextContains(String textContains) {
        this.textContains = textContains;
    }

    public List<String> getTextContainsAny() {
        return textContainsAny;
    }

    public void setTextContainsAny(List<String> textContainsAny) {
        this.textContainsAny = textContainsAny;
    }

    public String getName() {
        return name;
    }

    public void setName(String name) {
        this.name = name;
    }

    public String getSeverity() {
        return severity;
    }

    public void setSeverity(String severity) {
        if (severity == null || severity.isBlank()) {
            this.severity = severity;
            return;
        }
        String normalized = com.pcmvp.rule.service.RuleSeverity.normalize(severity);
        if (normalized == null) {
            throw new IllegalArgumentException("规则模板级别只能是红/黄：" + severity);
        }
        this.severity = normalized;
    }

    public List<TemplateCondition> getDsl() {
        return dsl;
    }

    public void setDsl(List<TemplateCondition> dsl) {
        this.dsl = dsl;
    }
}
