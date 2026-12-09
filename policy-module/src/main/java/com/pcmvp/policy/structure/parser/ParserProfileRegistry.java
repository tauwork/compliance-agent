package com.pcmvp.policy.structure.parser;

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

/**
 * 解析 profile 注册表。
 *
 * <p>内置 5 个租赁 profile 兜底；启动时从 {@code app.structure.parser.profiles-file}
 * 读取 YAML，同名 code 覆盖内置。新增编号体例只改 YAML，不改 Java。
 */
@Component
public class ParserProfileRegistry {

    private final Map<String, ParserProfile> profiles = new LinkedHashMap<>();
    private final String defaultCode;

    public ParserProfileRegistry(
            @Value("${app.structure.parser.profiles-file:classpath:parser-profiles.yml}") String location,
            @Value("${app.structure.parser.default-profile:lease-default}") String defaultCode) {
        this.defaultCode = defaultCode == null || defaultCode.isBlank() ? "lease-default" : defaultCode;
        addBuiltins();
        load(location);
        if (!profiles.containsKey(this.defaultCode)) {
            throw new IllegalStateException("default parser profile not found: " + this.defaultCode
                    + ", available=" + profiles.keySet());
        }
    }

    public ParserProfile resolve(String code) {
        String key = code == null || code.isBlank() ? defaultCode : code;
        ParserProfile p = profiles.get(key);
        if (p == null) {
            throw new IllegalArgumentException("unknown parser profile: " + key
                    + ", available=" + profiles.keySet());
        }
        return p;
    }

    public ParserProfile defaultProfile() {
        return resolve(defaultCode);
    }

    public String defaultCode() {
        return defaultCode;
    }

    public List<String> codes() {
        return new ArrayList<>(profiles.keySet());
    }

    private void addBuiltins() {
        for (ParserProfile p : List.of(
                ParserProfile.leaseDefault(),
                ParserProfile.leaseNumericParen(),
                ParserProfile.leaseCircled(),
                ParserProfile.leaseArticleItem(),
                ParserProfile.leaseCombined())) {
            profiles.put(p.getCode(), p);
        }
    }

    private void load(String location) {
        if (location == null || location.isBlank()) {
            return;
        }
        Resource resource = new DefaultResourceLoader().getResource(location);
        if (!resource.exists()) {
            return;
        }
        try (InputStream in = resource.getInputStream()) {
            ProfileFile file = new Yaml().loadAs(in, ProfileFile.class);
            if (file == null || file.getProfiles() == null) {
                return;
            }
            for (ParserProfile p : file.getProfiles()) {
                if (p == null || p.getCode() == null || p.getCode().isBlank()) {
                    continue;
                }
                profiles.put(p.getCode(), p);
            }
        } catch (Exception e) {
            throw new IllegalStateException("failed to load parser profiles from " + location, e);
        }
    }

    /** YAML 根对象。 */
    public static class ProfileFile {

        private String defaultProfile;

        private List<ParserProfile> profiles = new ArrayList<>();

        public String getDefaultProfile() {
            return defaultProfile;
        }

        public void setDefaultProfile(String defaultProfile) {
            this.defaultProfile = defaultProfile;
        }

        public List<ParserProfile> getProfiles() {
            return profiles;
        }

        public void setProfiles(List<ParserProfile> profiles) {
            this.profiles = profiles == null ? new ArrayList<>() : profiles;
        }
    }
}
