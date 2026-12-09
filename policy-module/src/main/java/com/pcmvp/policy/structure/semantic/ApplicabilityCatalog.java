package com.pcmvp.policy.structure.semantic;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.io.DefaultResourceLoader;
import org.springframework.core.io.Resource;
import org.springframework.stereotype.Component;
import org.yaml.snakeyaml.Yaml;

import java.io.InputStream;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;

@Component
public class ApplicabilityCatalog {

    private final List<PolicyScope> policies;

    public ApplicabilityCatalog(
            @Value("${app.structure.applicability.file:classpath:applicability-policies.yml}") String location) {
        Resource resource = new DefaultResourceLoader().getResource(location);
        if (!resource.exists()) {
            throw new IllegalStateException("applicability file not found: " + location);
        }
        try (InputStream in = resource.getInputStream()) {
            File file = new Yaml().loadAs(in, File.class);
            List<PolicyScope> loaded = new ArrayList<>();
            if (file != null && file.getPolicies() != null) {
                for (Bean bean : file.getPolicies()) {
                    loaded.add(new PolicyScope(
                            bean.getPolicyId(),
                            bean.getName(),
                            bean.getAuthorityLevel(),
                            bean.getAuthorityRank(),
                            bean.getJurisdiction(),
                            bean.getCovers() == null ? List.of() : List.copyOf(bean.getCovers()),
                            bean.getSubjectScope() == null ? List.of() : List.copyOf(bean.getSubjectScope()),
                            bean.getPropertyScope() == null ? List.of() : List.copyOf(bean.getPropertyScope()),
                            bean.getTransactionScope() == null ? List.of() : List.copyOf(bean.getTransactionScope()),
                            parse(bean.getEffectDate()),
                            parse(bean.getExpireDate())));
                }
            }
            this.policies = List.copyOf(loaded);
        } catch (RuntimeException e) {
            throw e;
        } catch (Exception e) {
            throw new IllegalStateException("failed to load applicability from " + location, e);
        }
    }

    public List<PolicyScope> policies() {
        return policies;
    }

    private static LocalDate parse(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        return LocalDate.parse(raw);
    }

    public static class File {
        private List<Bean> policies = new ArrayList<>();

        public List<Bean> getPolicies() {
            return policies;
        }

        public void setPolicies(List<Bean> policies) {
            this.policies = policies;
        }
    }

    public static class Bean {
        private long policyId;
        private String name;
        private String authorityLevel;
        private int authorityRank;
        private String jurisdiction;
        private List<String> covers = new ArrayList<>();
        private List<String> subjectScope = new ArrayList<>();
        private List<String> propertyScope = new ArrayList<>();
        private List<String> transactionScope = new ArrayList<>();
        private String effectDate;
        private String expireDate;

        public long getPolicyId() {
            return policyId;
        }

        public void setPolicyId(long policyId) {
            this.policyId = policyId;
        }

        public String getName() {
            return name;
        }

        public void setName(String name) {
            this.name = name;
        }

        public String getAuthorityLevel() {
            return authorityLevel;
        }

        public void setAuthorityLevel(String authorityLevel) {
            this.authorityLevel = authorityLevel;
        }

        public int getAuthorityRank() {
            return authorityRank;
        }

        public void setAuthorityRank(int authorityRank) {
            this.authorityRank = authorityRank;
        }

        public String getJurisdiction() {
            return jurisdiction;
        }

        public void setJurisdiction(String jurisdiction) {
            this.jurisdiction = jurisdiction;
        }

        public List<String> getCovers() {
            return covers;
        }

        public void setCovers(List<String> covers) {
            this.covers = covers;
        }

        public List<String> getSubjectScope() {
            return subjectScope;
        }

        public void setSubjectScope(List<String> subjectScope) {
            this.subjectScope = subjectScope;
        }

        public List<String> getPropertyScope() {
            return propertyScope;
        }

        public void setPropertyScope(List<String> propertyScope) {
            this.propertyScope = propertyScope;
        }

        public List<String> getTransactionScope() {
            return transactionScope;
        }

        public void setTransactionScope(List<String> transactionScope) {
            this.transactionScope = transactionScope;
        }

        public String getEffectDate() {
            return effectDate;
        }

        public void setEffectDate(String effectDate) {
            this.effectDate = effectDate;
        }

        public String getExpireDate() {
            return expireDate;
        }

        public void setExpireDate(String expireDate) {
            this.expireDate = expireDate;
        }
    }
}
