package com.pcmvp.policy.ingest.ocr;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.EnableAsync;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;

import java.util.concurrent.ThreadPoolExecutor;

/**
 * OCR 专用线程池。
 * <p>刻意做小且用 AbortPolicy：一页 OCR 可能几十秒，队列无限增长只会让用户等一小时才看到"失败"。
 * 队列满时直接拒绝，由业务层返回"队列繁忙"，比默默排队更诚实。
 */
@Configuration
@EnableAsync
public class OcrAsyncConfig {

    public static final String EXECUTOR = "policyOcrExecutor";

    @Bean(name = EXECUTOR)
    public ThreadPoolTaskExecutor policyOcrExecutor() {
        ThreadPoolTaskExecutor executor = new ThreadPoolTaskExecutor();
        executor.setCorePoolSize(2);
        executor.setMaxPoolSize(2);
        executor.setQueueCapacity(10);
        executor.setKeepAliveSeconds(60);
        executor.setThreadNamePrefix("policy-ocr-");
        executor.setRejectedExecutionHandler(new ThreadPoolExecutor.AbortPolicy());
        // 关机时不阻塞：跑到一半的任务会被中断，启动补偿会把它重新入队
        executor.setWaitForTasksToCompleteOnShutdown(false);
        executor.setAwaitTerminationSeconds(5);
        return executor;
    }
}
