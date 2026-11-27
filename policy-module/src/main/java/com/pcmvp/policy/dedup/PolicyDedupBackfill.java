package com.pcmvp.policy.dedup;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.stereotype.Component;

/**
 * 启动时回填存量政策的正文指纹。
 * <p>只处理 content_hash / content_simhash 为空的行，重复启动无副作用；
 * 不放在 Flyway 里是因为归一化规则由 Java 定义，SQL 无法复用同一套逻辑。
 */
@Component
public class PolicyDedupBackfill implements ApplicationRunner {

    private static final Logger log = LoggerFactory.getLogger(PolicyDedupBackfill.class);

    private final PolicyDedupService dedupService;

    public PolicyDedupBackfill(PolicyDedupService dedupService) {
        this.dedupService = dedupService;
    }

    @Override
    public void run(ApplicationArguments args) {
        try {
            dedupService.backfill(false);
        } catch (RuntimeException e) {
            // 回填失败不能让应用起不来：去重是增强能力，不是启动前置条件
            log.warn("policy dedup fingerprint backfill failed: {}", e.getMessage());
        }
    }
}
