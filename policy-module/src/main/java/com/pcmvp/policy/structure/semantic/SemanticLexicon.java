package com.pcmvp.policy.structure.semantic;

import java.util.ArrayList;
import java.util.List;

/** semantic-roles.yml 的根对象。字段名保持 camelCase。 */
public class SemanticLexicon {

    private int narrativeMaxChars = 12;

    private List<String> definitionPhrases = new ArrayList<>();
    private List<String> scopePhrases = new ArrayList<>();
    private List<String> conditionPhrases = new ArrayList<>();
    private List<String> openListPhrases = new ArrayList<>();
    private List<String> violationPhrases = new ArrayList<>();
    private List<String> obligationPhrases = new ArrayList<>();
    private List<String> permissionPhrases = new ArrayList<>();
    private List<String> procedurePhrases = new ArrayList<>();
    private List<String> inheritRoles = new ArrayList<>();
    private List<String> falseProvisoPhrases = new ArrayList<>();
    private List<String> allowedFields = new ArrayList<>();
    private List<RulePattern> rulePatterns = new ArrayList<>();
    private List<RuleTemplate> ruleTemplates = new ArrayList<>();
    private List<PredicateBinding> predicateBindings = new ArrayList<>();
    private List<String> introPhrases = new ArrayList<>();
    private String introEndChars = "：:";
    private List<String> subjectPhrases = new ArrayList<>();
    private List<String> documentMetaPhrases = new ArrayList<>();
    private List<DocumentKind> documentKinds = new ArrayList<>();
    private List<DslCompanionRule> dslCompanionRules = new ArrayList<>();
    private List<DslGroundRule> dslGroundRules = new ArrayList<>();
    private List<DslNameRule> dslNameRules = new ArrayList<>();
    private ClauseReferenceLexicon clauseReference = new ClauseReferenceLexicon();

    public ClauseReferenceLexicon getClauseReference() {
        return clauseReference;
    }

    public void setClauseReference(ClauseReferenceLexicon clauseReference) {
        this.clauseReference = clauseReference == null ? new ClauseReferenceLexicon() : clauseReference;
    }

    public List<DocumentKind> getDocumentKinds() {
        return documentKinds;
    }

    public void setDocumentKinds(List<DocumentKind> documentKinds) {
        this.documentKinds = documentKinds == null ? new ArrayList<>() : documentKinds;
    }

    /** 按规范名称或别名找出文件种类；找不到返回 null。 */
    public DocumentKind documentKind(String name) {
        if (name == null || name.isBlank()) {
            return null;
        }
        String wanted = name.trim();
        for (DocumentKind kind : documentKinds) {
            if (wanted.equals(kind.getName())) {
                return kind;
            }
        }
        for (DocumentKind kind : documentKinds) {
            for (String alias : kind.getAliases()) {
                if (alias != null && wanted.contains(alias)) {
                    return kind;
                }
            }
        }
        return null;
    }

    public int getNarrativeMaxChars() {
        return narrativeMaxChars;
    }

    public void setNarrativeMaxChars(int narrativeMaxChars) {
        this.narrativeMaxChars = narrativeMaxChars;
    }

    public List<String> getDefinitionPhrases() {
        return definitionPhrases;
    }

    public void setDefinitionPhrases(List<String> definitionPhrases) {
        this.definitionPhrases = definitionPhrases;
    }

    public List<String> getScopePhrases() {
        return scopePhrases;
    }

    public void setScopePhrases(List<String> scopePhrases) {
        this.scopePhrases = scopePhrases;
    }

    public List<String> getConditionPhrases() {
        return conditionPhrases;
    }

    public void setConditionPhrases(List<String> conditionPhrases) {
        this.conditionPhrases = conditionPhrases;
    }

    public List<String> getOpenListPhrases() {
        return openListPhrases;
    }

    public void setOpenListPhrases(List<String> openListPhrases) {
        this.openListPhrases = openListPhrases;
    }

    public List<String> getViolationPhrases() {
        return violationPhrases;
    }

    public void setViolationPhrases(List<String> violationPhrases) {
        this.violationPhrases = violationPhrases;
    }

    public List<String> getObligationPhrases() {
        return obligationPhrases;
    }

    public void setObligationPhrases(List<String> obligationPhrases) {
        this.obligationPhrases = obligationPhrases;
    }

    public List<String> getPermissionPhrases() {
        return permissionPhrases;
    }

    public void setPermissionPhrases(List<String> permissionPhrases) {
        this.permissionPhrases = permissionPhrases;
    }

    public List<String> getProcedurePhrases() {
        return procedurePhrases;
    }

    public void setProcedurePhrases(List<String> procedurePhrases) {
        this.procedurePhrases = procedurePhrases;
    }

    public List<String> getInheritRoles() {
        return inheritRoles;
    }

    public void setInheritRoles(List<String> inheritRoles) {
        this.inheritRoles = inheritRoles;
    }

    public List<String> getFalseProvisoPhrases() {
        return falseProvisoPhrases;
    }

    public void setFalseProvisoPhrases(List<String> falseProvisoPhrases) {
        this.falseProvisoPhrases = falseProvisoPhrases;
    }

    public List<String> getAllowedFields() {
        return allowedFields;
    }

    public void setAllowedFields(List<String> allowedFields) {
        this.allowedFields = allowedFields;
    }

    public List<RulePattern> getRulePatterns() {
        return rulePatterns;
    }

    public void setRulePatterns(List<RulePattern> rulePatterns) {
        this.rulePatterns = rulePatterns;
    }

    public List<RuleTemplate> getRuleTemplates() {
        return ruleTemplates;
    }

    public void setRuleTemplates(List<RuleTemplate> ruleTemplates) {
        this.ruleTemplates = ruleTemplates;
    }

    public List<String> getIntroPhrases() {
        return introPhrases;
    }

    public void setIntroPhrases(List<String> introPhrases) {
        this.introPhrases = introPhrases;
    }

    public String getIntroEndChars() {
        return introEndChars;
    }

    public void setIntroEndChars(String introEndChars) {
        this.introEndChars = introEndChars;
    }

    public List<String> getSubjectPhrases() {
        return subjectPhrases;
    }

    /** 文件自身说明类用语，只用于理由文案生成，不参与角色与处置判定。 */
    public List<String> getDocumentMetaPhrases() {
        return documentMetaPhrases;
    }

    public void setDocumentMetaPhrases(List<String> documentMetaPhrases) {
        this.documentMetaPhrases = documentMetaPhrases == null ? new ArrayList<>() : documentMetaPhrases;
    }

    public void setSubjectPhrases(List<String> subjectPhrases) {
        this.subjectPhrases = subjectPhrases;
    }

    public List<PredicateBinding> getPredicateBindings() {
        return predicateBindings;
    }

    public void setPredicateBindings(List<PredicateBinding> predicateBindings) {
        this.predicateBindings = predicateBindings;
    }

    public List<DslCompanionRule> getDslCompanionRules() {
        return dslCompanionRules;
    }

    public void setDslCompanionRules(List<DslCompanionRule> dslCompanionRules) {
        this.dslCompanionRules = dslCompanionRules == null ? new ArrayList<>() : dslCompanionRules;
    }

    public List<DslGroundRule> getDslGroundRules() {
        return dslGroundRules;
    }

    public void setDslGroundRules(List<DslGroundRule> dslGroundRules) {
        this.dslGroundRules = dslGroundRules == null ? new ArrayList<>() : dslGroundRules;
    }

    public List<DslNameRule> getDslNameRules() {
        return dslNameRules;
    }

    public void setDslNameRules(List<DslNameRule> dslNameRules) {
        this.dslNameRules = dslNameRules == null ? new ArrayList<>() : dslNameRules;
    }
}
