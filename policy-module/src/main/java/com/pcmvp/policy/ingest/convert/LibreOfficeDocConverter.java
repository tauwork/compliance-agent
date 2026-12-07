package com.pcmvp.policy.ingest.convert;

import com.pcmvp.policy.ingest.IngestProperties;
import com.pcmvp.policy.ingest.model.DocumentParseException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;

/**
 * 调用容器内的 LibreOffice headless 把旧版 Word/RTF 转成 docx。
 * <p>刻意不在宿主机装 LibreOffice：镜像里装一次，同事拿源码 {@code docker compose up --build} 即可。
 * <p>三个约束：
 * <ul>
 *   <li>每次转换用独立 {@code UserInstallation}，避免多个进程抢同一个 profile；</li>
 *   <li>信号量限制并发，LibreOffice 冷启动吃内存，默认只跑 1 个；</li>
 *   <li>硬超时后强杀进程树，不能让一个畸形文件卡住上传请求。</li>
 * </ul>
 */
@Component
public class LibreOfficeDocConverter implements DocConverter {

    private static final Logger log = LoggerFactory.getLogger(LibreOfficeDocConverter.class);
    private static final int MAX_LOG_CHARS = 500;

    private final IngestProperties props;
    private final Semaphore permits;

    /** 解析到的可执行文件；找不到时保持 null，下次上传再试，避免启动阶段直接失败 */
    private volatile Path binary;

    public LibreOfficeDocConverter(IngestProperties props) {
        this.props = props;
        this.permits = new Semaphore(Math.max(1, props.getDocConvertConcurrency()), true);
    }

    @Override
    public byte[] toDocx(byte[] source, String originalName, String inputExt) {
        if (source == null || source.length == 0) {
            throw new DocumentParseException("旧版 Word 文件为空");
        }
        Path executable = executable();
        int timeout = Math.max(5, props.getDocConvertTimeoutSeconds());
        boolean acquired = false;
        Path work = null;
        try {
            acquired = permits.tryAcquire(timeout, TimeUnit.SECONDS);
            if (!acquired) {
                throw new DocumentParseException("旧版 Word 转换队列繁忙，请稍后重试或另存为 .docx 后上传");
            }
            work = createWorkDir();
            String ext = "rtf".equalsIgnoreCase(inputExt) ? "rtf" : "doc";
            Path input = work.resolve("source." + ext);
            Path output = work.resolve("source.docx");
            Path convertLog = work.resolve("convert.log");
            Files.write(input, source);

            ProcessBuilder pb = new ProcessBuilder(List.of(
                    executable.toString(),
                    "--headless",
                    "--norestore",
                    "--nolockcheck",
                    "--nodefault",
                    "--nofirststartwizard",
                    "-env:UserInstallation=" + work.resolve("profile").toUri(),
                    "--convert-to", "docx:Office Open XML Text",
                    "--outdir", work.toString(),
                    input.toString()));
            pb.redirectErrorStream(true);
            pb.redirectOutput(convertLog.toFile());
            // 不写用户 home；同时固定 headless 的显示后端，避免容器里找 X11
            pb.environment().put("HOME", work.toString());
            pb.environment().put("SAL_USE_VCLPLUGIN", "svp");

            Process process = pb.start();
            if (!process.waitFor(timeout, TimeUnit.SECONDS)) {
                kill(process);
                throw new DocumentParseException("旧版 Word 转换超时（" + timeout + " 秒），请另存为 .docx 后重试");
            }
            if (process.exitValue() != 0) {
                throw new DocumentParseException("旧版 Word 转换失败（LibreOffice 退出码 "
                        + process.exitValue() + "）：" + tail(convertLog));
            }

            if (!Files.isRegularFile(output)) {
                // 某些版本会按输入名改大小写，兜底找目录里唯一/第一个 docx
                try (var files = Files.list(work)) {
                    output = files
                            .filter(p -> p.getFileName().toString().toLowerCase(Locale.ROOT).endsWith(".docx"))
                            .findFirst()
                            .orElse(null);
                }
            }
            if (output == null || !Files.isRegularFile(output) || Files.size(output) == 0) {
                String logTail = tail(convertLog);
                throw new DocumentParseException("旧版 Word 转换失败：LibreOffice 没有生成 docx"
                        + (logTail.isBlank() ? "" : "（" + logTail + "）"));
            }
            byte[] docx = Files.readAllBytes(output);
            log.info("legacy word converted name={} inputBytes={} docxBytes={}",
                    originalName, source.length, docx.length);
            return docx;
        } catch (DocumentParseException e) {
            throw e;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new DocumentParseException("旧版 Word 转换被中断，请重试", e);
        } catch (Exception e) {
            throw new DocumentParseException("旧版 Word 转换失败：" + rootMessage(e), e);
        } finally {
            if (acquired) {
                permits.release();
            }
            deleteQuietly(work);
        }
    }

    private Path executable() {
        Path cached = binary;
        if (cached != null) {
            return cached;
        }
        Path resolved = resolveExecutable();
        if (resolved == null) {
            throw new DocumentParseException("未找到 LibreOffice（" + props.getSofficePath() + "）。"
                    + "Docker 镜像已内置；本机开发请用 Docker 运行，或配置 INGEST_SOFFICE_PATH");
        }
        binary = resolved;
        return resolved;
    }

    private Path resolveExecutable() {
        String configured = props.getSofficePath();
        if (configured == null || configured.isBlank()) {
            configured = "soffice";
        }
        Path direct = Paths.get(configured);
        if (direct.isAbsolute()) {
            return Files.isRegularFile(direct) ? direct : null;
        }
        String pathEnv = System.getenv("PATH");
        if (pathEnv == null || pathEnv.isBlank()) {
            return null;
        }
        String[] suffixes = isWindows()
                ? new String[]{"", ".exe", ".com", ".bat", ".cmd"}
                : new String[]{""};
        for (String dir : pathEnv.split(File.pathSeparator)) {
            if (dir.isBlank()) {
                continue;
            }
            for (String suffix : suffixes) {
                Path candidate = Paths.get(dir, configured + suffix);
                if (Files.isRegularFile(candidate)) {
                    return candidate;
                }
            }
        }
        return null;
    }

    private Path createWorkDir() throws IOException {
        String base = props.getDocConvertTempDir();
        if (base == null || base.isBlank()) {
            return Files.createTempDirectory("pcm-doc-");
        }
        Path root = Paths.get(base).toAbsolutePath().normalize();
        Files.createDirectories(root);
        return Files.createTempDirectory(root, "pcm-doc-");
    }

    private void kill(Process process) {
        process.descendants().forEach(ProcessHandle::destroyForcibly);
        process.destroyForcibly();
        try {
            process.waitFor(5, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    private String tail(Path logFile) {
        try {
            if (logFile == null || !Files.isRegularFile(logFile)) {
                return "";
            }
            String text = Files.readString(logFile, StandardCharsets.UTF_8)
                    .replaceAll("\\s+", " ").trim();
            if (text.length() <= MAX_LOG_CHARS) {
                return text;
            }
            return text.substring(text.length() - MAX_LOG_CHARS);
        } catch (Exception e) {
            return "日志读取失败";
        }
    }

    private void deleteQuietly(Path dir) {
        if (dir == null) {
            return;
        }
        try (var files = Files.walk(dir)) {
            files.sorted(Comparator.reverseOrder()).forEach(p -> {
                try {
                    Files.deleteIfExists(p);
                } catch (IOException ignored) {
                    // 临时目录清不掉不影响本次解析；留下一条 warn 即可
                }
            });
        } catch (Exception e) {
            log.warn("清理 LibreOffice 临时目录失败 dir={} reason={}", dir, e.getMessage());
        }
    }

    private boolean isWindows() {
        return System.getProperty("os.name", "").toLowerCase(Locale.ROOT).contains("win");
    }

    private String rootMessage(Throwable e) {
        Throwable cur = e;
        while (cur.getCause() != null && cur.getCause() != cur) {
            cur = cur.getCause();
        }
        String msg = cur.getMessage();
        return msg == null || msg.isBlank() ? cur.getClass().getSimpleName() : msg;
    }
}
