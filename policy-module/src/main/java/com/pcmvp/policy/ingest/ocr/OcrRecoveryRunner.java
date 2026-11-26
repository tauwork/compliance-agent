package com.pcmvp.policy.ingest.ocr;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.pcmvp.policy.domain.PolicySourceFile;
import com.pcmvp.policy.mapper.PolicySourceFileMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.concurrent.RejectedExecutionException;

/**
 * 启动补偿：进程重启会丢掉内存队列，但草稿的 ocr_state 还在。
 * <p>不补偿的话，用户看到的是"一直识别中，永远不动"的死状态；而这恰恰是异步设计最容易漏的一环。
 * running 是上次被杀掉的任务，先改回 queued 再入队，保证同一草稿不会被两个线程同时写。
 */
@Component
public class OcrRecoveryRunner implements ApplicationRunner {

    private static final Logger log = LoggerFactory.getLogger(OcrRecoveryRunner.class);
    private static final int LIMIT = 50;

    private final PolicySourceFileMapper fileMapper;
    private final PolicyOcrWorker worker;
    private final OcrEngine engine;

    public OcrRecoveryRunner(PolicySourceFileMapper fileMapper, PolicyOcrWorker worker, OcrEngine engine) {
        this.fileMapper = fileMapper;
        this.worker = worker;
        this.engine = engine;
    }

    @Override
    public void run(ApplicationArguments args) {
        if (!engine.available()) {
            // 没有配置 OCR 时不把历史草稿改成失败：配置补上后重启仍可续上
            log.info("ocr recovery skipped: engine unavailable");
            return;
        }
        List<PolicySourceFile> rows = fileMapper.selectList(new LambdaQueryWrapper<PolicySourceFile>()
                .isNull(PolicySourceFile::getPolicyId)
                .in(PolicySourceFile::getOcrState, PolicySourceFile.OCR_QUEUED, PolicySourceFile.OCR_RUNNING)
                .orderByAsc(PolicySourceFile::getId)
                .last("LIMIT " + LIMIT));
        if (rows.isEmpty()) {
            return;
        }
        int resubmitted = 0;
        for (PolicySourceFile row : rows) {
            if (PolicySourceFile.OCR_RUNNING.equals(row.getOcrState())) {
                fileMapper.update(null, new LambdaUpdateWrapper<PolicySourceFile>()
                        .eq(PolicySourceFile::getId, row.getId())
                        .eq(PolicySourceFile::getOcrState, PolicySourceFile.OCR_RUNNING)
                        .set(PolicySourceFile::getOcrState, PolicySourceFile.OCR_QUEUED)
                        .set(PolicySourceFile::getOcrPagesDone, 0));
            }
            try {
                worker.run(row.getId());
                resubmitted++;
            } catch (RejectedExecutionException e) {
                log.warn("ocr recovery paused: queue full, fileId={}", row.getId());
                break;
            }
        }
        log.info("ocr recovery resubmitted={} candidates={}", resubmitted, rows.size());
    }
}
