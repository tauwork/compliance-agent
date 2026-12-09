package com.pcmvp.policy.structure.semantic;

import com.pcmvp.policy.domain.Policy;
import com.pcmvp.policy.domain.PolicyLibrary;
import com.pcmvp.policy.mapper.PolicyLibraryMapper;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.io.DefaultResourceLoader;
import org.springframework.core.io.Resource;
import org.springframework.stereotype.Component;
import org.yaml.snakeyaml.Yaml;

import java.io.InputStream;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** 哪些政策用条内结构切 chunk / 条款项，以及用哪个解析 profile。 */
@Component
public class DocumentCutConfig {

    private final boolean all;
    private final String defaultProfile;
    private final List<String> libraries;
    private final List<Long> includePolicyIds;
    private final Map<Long, String> overrides;
    private final PolicyLibraryMapper librariesMapper;

    public DocumentCutConfig(
            @Value("${app.structure.cut.file:classpath:document-cut.yml}") String location,
            PolicyLibraryMapper librariesMapper) {
        this.librariesMapper = librariesMapper;
        Resource resource = new DefaultResourceLoader().getResource(location);
        if (!resource.exists()) {
            throw new IllegalStateException("document cut config not found: " + location);
        }
        try (InputStream in = resource.getInputStream()) {
            File file = new Yaml().loadAs(in, File.class);
            this.all = file != null && file.isAll();
            this.defaultProfile = file == null || file.getDefaultProfile() == null
                    ? "lease-default" : file.getDefaultProfile();
            this.libraries = file == null || file.getLibraries() == null
                    ? List.of() : List.copyOf(file.getLibraries());
            this.includePolicyIds = file == null || file.getIncludePolicyIds() == null
                    ? List.of() : List.copyOf(file.getIncludePolicyIds());
            Map<Long, String> map = new LinkedHashMap<>();
            if (file != null && file.getOverrides() != null) {
                for (Override override : file.getOverrides()) {
                    if (override.getPolicyId() != null && override.getProfile() != null) {
                        map.put(override.getPolicyId(), override.getProfile());
                    }
                }
            }
            this.overrides = Map.copyOf(map);
        } catch (RuntimeException e) {
            throw e;
        } catch (Exception e) {
            throw new IllegalStateException("failed to load document cut config from " + location, e);
        }
    }

    public boolean covers(Policy policy) {
        if (policy == null || policy.getId() == null) {
            return false;
        }
        if (all) {
            return true;
        }
        if (includePolicyIds.contains(policy.getId())) {
            return true;
        }
        if (policy.getLibraryId() == null || libraries.isEmpty()) {
            return false;
        }
        PolicyLibrary library = librariesMapper.selectById(policy.getLibraryId());
        return library != null && libraries.contains(library.getName());
    }

    /** 从 policy_library.scenario 取场景（asset/guarantee/lease），缺省 lease。 */
    public String scenarioFor(Policy policy) {
        if (policy == null || policy.getLibraryId() == null) {
            return "lease";
        }
        PolicyLibrary library = librariesMapper.selectById(policy.getLibraryId());
        return library != null && library.getScenario() != null ? library.getScenario() : "lease";
    }

    public String profileFor(Long policyId) {
        return overrides.getOrDefault(policyId, defaultProfile);
    }

    public String defaultProfile() {
        return defaultProfile;
    }

    public static class File {
        private boolean all;
        private String defaultProfile;
        private List<String> libraries = new ArrayList<>();
        private List<Long> includePolicyIds = new ArrayList<>();
        private List<Override> overrides = new ArrayList<>();

        public boolean isAll() {
            return all;
        }

        public void setAll(boolean all) {
            this.all = all;
        }

        public String getDefaultProfile() {
            return defaultProfile;
        }

        public void setDefaultProfile(String defaultProfile) {
            this.defaultProfile = defaultProfile;
        }

        public List<String> getLibraries() {
            return libraries;
        }

        public void setLibraries(List<String> libraries) {
            this.libraries = libraries;
        }

        public List<Long> getIncludePolicyIds() {
            return includePolicyIds;
        }

        public void setIncludePolicyIds(List<Long> includePolicyIds) {
            this.includePolicyIds = includePolicyIds;
        }

        public List<Override> getOverrides() {
            return overrides;
        }

        public void setOverrides(List<Override> overrides) {
            this.overrides = overrides;
        }
    }

    public static class Override {
        private Long policyId;
        private String profile;

        public Long getPolicyId() {
            return policyId;
        }

        public void setPolicyId(Long policyId) {
            this.policyId = policyId;
        }

        public String getProfile() {
            return profile;
        }

        public void setProfile(String profile) {
            this.profile = profile;
        }
    }
}
