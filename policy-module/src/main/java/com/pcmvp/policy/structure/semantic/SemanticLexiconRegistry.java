package com.pcmvp.policy.structure.semantic;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.io.DefaultResourceLoader;
import org.springframework.core.io.Resource;
import org.springframework.stereotype.Component;
import org.yaml.snakeyaml.Yaml;

import java.io.InputStream;

/** 加载语义信号。缺失或空文件直接失败，避免静默退回“全部当义务”。 */
@Component
public class SemanticLexiconRegistry {

    private final SemanticLexicon lexicon;

    public SemanticLexiconRegistry(
            @Value("${app.structure.semantic.lexicon:classpath:semantic-roles.yml}") String location) {
        Resource resource = new DefaultResourceLoader().getResource(location);
        if (!resource.exists()) {
            throw new IllegalStateException("semantic lexicon not found: " + location);
        }
        try (InputStream in = resource.getInputStream()) {
            SemanticLexicon loaded = new Yaml().loadAs(in, SemanticLexicon.class);
            if (loaded == null) {
                throw new IllegalStateException("semantic lexicon is empty: " + location);
            }
            this.lexicon = loaded;
        } catch (RuntimeException e) {
            throw e;
        } catch (Exception e) {
            throw new IllegalStateException("failed to load semantic lexicon from " + location, e);
        }
    }

    public SemanticLexicon lexicon() {
        return lexicon;
    }
}
