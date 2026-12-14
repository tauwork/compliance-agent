package com.pcmvp.rule.service;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.io.DefaultResourceLoader;
import org.springframework.core.io.Resource;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ResponseStatusException;
import org.yaml.snakeyaml.Yaml;

import java.io.InputStream;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * decisionView 判定点目录：纯域词汇（18 个判定点、角色、主体分组、路径语义、点级适用条件）。
 * 配置里不出现 policyId、不出现规则 code；新政策、新规则进入系统，视图自动适配，零配置变更。
 */
@Component
public class DecisionViewCatalog {

    private final String scenario;
    private final Map<String, List<String>> subjectGroups;
    private final List<NamedCode> roles;
    private final List<NamedCode> points;
    private final Map<String, PathBean> paths;
    private final Map<String, ApplicabilityBean> pointApplicability;

    public DecisionViewCatalog(
            @Value("${app.rule.decision-view.file:classpath:lease-decision-view.yml}") String location) {
        Resource resource = new DefaultResourceLoader().getResource(location);
        if (!resource.exists()) {
            throw new IllegalStateException("decision view catalog not found: " + location);
        }
        try (InputStream in = resource.getInputStream()) {
            File file = new Yaml().loadAs(in, File.class);
            if (file == null || file.getScenario() == null || file.getPoints() == null || file.getPoints().isEmpty()) {
                throw new IllegalStateException("decision view catalog invalid: scenario/points required");
            }
            this.scenario = file.getScenario().trim();
            Map<String, List<String>> groups = new LinkedHashMap<>();
            if (file.getSubjectGroups() != null) {
                for (Map.Entry<String, GroupBean> e : file.getSubjectGroups().entrySet()) {
                    groups.put(e.getKey(), e.getValue() == null || e.getValue().getMatch() == null
                            ? List.of() : List.copyOf(e.getValue().getMatch()));
                }
            }
            this.subjectGroups = Map.copyOf(groups);
            this.roles = file.getRoles() == null ? List.of() : List.copyOf(file.getRoles());
            this.points = List.copyOf(file.getPoints());
            Map<String, PathBean> pathMap = new LinkedHashMap<>();
            if (file.getPaths() != null) {
                pathMap.putAll(file.getPaths());
            }
            this.paths = pathMap;
            Map<String, ApplicabilityBean> apps = new LinkedHashMap<>();
            if (file.getPointApplicability() != null) {
                apps.putAll(file.getPointApplicability());
            }
            this.pointApplicability = apps;
            validate();
        } catch (RuntimeException e) {
            throw e;
        } catch (Exception e) {
            throw new IllegalStateException("failed to load decision view catalog from " + location, e);
        }
    }

    /** 配置自洽校验：点级条件引用的判定点与路径必须存在于目录中。 */
    private void validate() {
        for (String code : pointApplicability.keySet()) {
            if (!isKnownPoint(code)) {
                throw new IllegalStateException("decision view catalog: pointApplicability 引用未知判定点 " + code);
            }
            ApplicabilityBean app = pointApplicability.get(code);
            if (app != null && app.getPaths() != null) {
                for (String path : app.getPaths()) {
                    if (!paths.containsKey(path)) {
                        throw new IllegalStateException("decision view catalog: " + code + " 引用未知路径 " + path);
                    }
                }
            }
        }
    }

    public String scenario() {
        return scenario;
    }

    /** 该业务场景的规则是否受本目录约束（发布归点校验的适用范围）。 */
    public boolean covers(String ruleScenario) {
        return scenario.equals(ruleScenario);
    }

    public Optional<String> subjectGroupOf(String subjectType) {
        if (subjectType == null || subjectType.isBlank()) {
            return Optional.empty();
        }
        for (Map.Entry<String, List<String>> e : subjectGroups.entrySet()) {
            if (e.getValue().contains(subjectType.trim())) {
                return Optional.of(e.getKey());
            }
        }
        return Optional.empty();
    }

    public List<NamedCode> points() {
        return points;
    }

    public List<NamedCode> roles() {
        return roles;
    }

    /** 路径按 yml 声明顺序返回（首个匹配即命中）。 */
    public Map<String, PathBean> paths() {
        return paths;
    }

    public ApplicabilityBean applicabilityOf(String pointCode) {
        return pointApplicability.get(pointCode);
    }

    public boolean isKnownPoint(String code) {
        return code != null && points.stream().anyMatch(p -> code.equals(p.getCode()));
    }

    public boolean isKnownRole(String code) {
        return code != null && roles.stream().anyMatch(r -> code.equals(r.getCode()));
    }

    /** 发布归点：判定点必选且必须在目录内；角色选填且必须在词汇内。 */
    public String requireKnownPoint(String point) {
        if (point == null || point.isBlank() || !isKnownPoint(point.trim())) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "发布前必须选择判定点（目录内）");
        }
        return point.trim();
    }

    public String normalizeRole(String role) {
        if (role == null || role.isBlank()) {
            return null;
        }
        String trimmed = role.trim();
        if (!isKnownRole(trimmed)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "未知的判定角色: " + trimmed);
        }
        return trimmed;
    }

    public static class NamedCode {
        private String code;
        private String name;

        public String getCode() { return code; }
        public void setCode(String code) { this.code = code; }
        public String getName() { return name; }
        public void setName(String name) { this.name = name; }
    }

    public static class GroupBean {
        private List<String> match = new ArrayList<>();

        public List<String> getMatch() { return match; }
        public void setMatch(List<String> match) { this.match = match; }
    }

    public static class PathBean {
        private String roleHit;
        private Map<String, List<Object>> factIn;
        private Map<String, Object> factEq;
        private Map<String, Object> factGte;

        public String getRoleHit() { return roleHit; }
        public void setRoleHit(String roleHit) { this.roleHit = roleHit; }
        public Map<String, List<Object>> getFactIn() { return factIn; }
        public void setFactIn(Map<String, List<Object>> factIn) { this.factIn = factIn; }
        public Map<String, Object> getFactEq() { return factEq; }
        public void setFactEq(Map<String, Object> factEq) { this.factEq = factEq; }
        public Map<String, Object> getFactGte() { return factGte; }
        public void setFactGte(Map<String, Object> factGte) { this.factGte = factGte; }
    }

    public static class ApplicabilityBean {
        private List<String> paths;
        private String roleRequired;
        private Map<String, Object> factEq;
        private List<String> documentTypes;

        public List<String> getPaths() { return paths; }
        public void setPaths(List<String> paths) { this.paths = paths; }
        public String getRoleRequired() { return roleRequired; }
        public void setRoleRequired(String roleRequired) { this.roleRequired = roleRequired; }
        public Map<String, Object> getFactEq() { return factEq; }
        public void setFactEq(Map<String, Object> factEq) { this.factEq = factEq; }
        public List<String> getDocumentTypes() { return documentTypes; }
        public void setDocumentTypes(List<String> documentTypes) { this.documentTypes = documentTypes; }
    }

    public static class File {
        private String scenario;
        private Map<String, GroupBean> subjectGroups = new LinkedHashMap<>();
        private List<NamedCode> roles = new ArrayList<>();
        private List<NamedCode> points = new ArrayList<>();
        private Map<String, PathBean> paths = new LinkedHashMap<>();
        private Map<String, ApplicabilityBean> pointApplicability = new LinkedHashMap<>();

        public String getScenario() { return scenario; }
        public void setScenario(String scenario) { this.scenario = scenario; }
        public Map<String, GroupBean> getSubjectGroups() { return subjectGroups; }
        public void setSubjectGroups(Map<String, GroupBean> subjectGroups) { this.subjectGroups = subjectGroups; }
        public List<NamedCode> getRoles() { return roles; }
        public void setRoles(List<NamedCode> roles) { this.roles = roles; }
        public List<NamedCode> getPoints() { return points; }
        public void setPoints(List<NamedCode> points) { this.points = points; }
        public Map<String, PathBean> getPaths() { return paths; }
        public void setPaths(Map<String, PathBean> paths) { this.paths = paths; }
        public Map<String, ApplicabilityBean> getPointApplicability() { return pointApplicability; }
        public void setPointApplicability(Map<String, ApplicabilityBean> pointApplicability) { this.pointApplicability = pointApplicability; }
    }
}
