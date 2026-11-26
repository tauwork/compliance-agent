package com.pcmvp.policy.ingest;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardCopyOption;

/**
 * 原文件落盘：{root}/{hash前2位}/{hash}.{ext}。
 * <p>文件名只由哈希和枚举扩展名组成，用户传入的文件名只留档，不参与路径拼接。
 * 先写临时文件再原子移动，避免解析线程读到写了一半的文件。
 */
@Component
public class SourceFileStorage {

    private static final Logger log = LoggerFactory.getLogger(SourceFileStorage.class);

    private final Path root;

    public SourceFileStorage(IngestProperties props) {
        this.root = Paths.get(props.getStoragePath()).toAbsolutePath().normalize();
    }

    public Path root() {
        return root;
    }

    /** 返回相对根目录的路径，统一用 '/' 分隔，便于跨平台入库 */
    public String save(byte[] bytes, String hash, String ext) {
        try {
            String dir = hash.substring(0, 2);
            Path target = root.resolve(dir).resolve(hash + "." + ext).normalize();
            if (!target.startsWith(root)) {
                throw new IllegalStateException("非法存储路径");
            }
            Files.createDirectories(target.getParent());
            Path tmp = Files.createTempFile(target.getParent(), "ingest-", ".tmp");
            Files.write(tmp, bytes);
            Files.move(tmp, target, StandardCopyOption.REPLACE_EXISTING);
            return dir + "/" + hash + "." + ext;
        } catch (IOException e) {
            throw new UncheckedIOException("原文件落盘失败", e);
        }
    }

    public Path resolve(String relativePath) {
        if (relativePath == null || relativePath.isBlank()) {
            throw new IllegalArgumentException("存储路径为空");
        }
        Path p = root.resolve(relativePath).normalize();
        if (!p.startsWith(root)) {
            throw new IllegalArgumentException("非法存储路径");
        }
        return p;
    }

    public byte[] read(String relativePath) {
        try {
            return Files.readAllBytes(resolve(relativePath));
        } catch (IOException e) {
            throw new UncheckedIOException("读取原文件失败", e);
        }
    }

    public void deleteQuietly(String relativePath) {
        if (relativePath == null || relativePath.isBlank()) {
            return;
        }
        try {
            Files.deleteIfExists(resolve(relativePath));
        } catch (Exception e) {
            log.warn("删除原文件失败 path={} reason={}", relativePath, e.getMessage());
        }
    }
}
