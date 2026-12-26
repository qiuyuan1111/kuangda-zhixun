package cn.edu.cumt.campus.governance.infrastructure.storage;

import cn.edu.cumt.campus.governance.domain.ApiException;
import cn.edu.cumt.campus.governance.domain.ErrorCode;
import cn.edu.cumt.campus.governance.domain.port.ReportFileStorage;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardCopyOption;
import java.util.Optional;

/**
 * 本地私有目录报告存储实现，校验对象键防路径穿越。
 */
public class LocalReportFileStorage implements ReportFileStorage {

    private static final Logger log = LoggerFactory.getLogger(LocalReportFileStorage.class);

    private final Path root;

    /**
     * 创建 {@link LocalReportFileStorage} 实例并注入所需依赖。
     *
     * @param storageDir 入参 {@code storageDir}
     */
    public LocalReportFileStorage(String storageDir) {
        this.root = Paths.get(storageDir).toAbsolutePath().normalize();
    }

    /**
     * 将报告文件原子写入本地私有目录，防止对象键路径穿越。
     *
     * @param objectKey 私有存储对象键
     * @param content 入参 {@code content}
     * @throws ApiException 业务校验、鉴权或状态冲突失败时抛出
     */
    @Override
    public void store(String objectKey, byte[] content) {
        Path target = resolve(objectKey);
        try {
            Files.createDirectories(root);
            Path temp = Files.createTempFile(root, "report-", ".tmp");
            try {
                Files.write(temp, content);
                try {
                    Files.move(temp, target, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
                } catch (IOException atomicNotSupported) {
                    Files.move(temp, target, StandardCopyOption.REPLACE_EXISTING);
                }
            } finally {
                Files.deleteIfExists(temp);
            }
        } catch (IOException e) {
            log.error("report local storage write failed errorClass={}", e.getClass().getSimpleName());
            throw new ApiException(ErrorCode.INTERNAL_ERROR);
        }
    }

    /**
     * 读取本地私有目录中的报告文件，不存在时返回空 Optional。
     *
     * @param objectKey 私有存储对象键
     * @return 处理结果或查询结果
     * @throws ApiException 业务校验、鉴权或状态冲突失败时抛出
     */
    @Override
    public Optional<byte[]> load(String objectKey) {
        Path target = resolve(objectKey);
        if (!Files.exists(target)) {
            return Optional.empty();
        }
        try {
            return Optional.of(Files.readAllBytes(target));
        } catch (IOException e) {
            log.error("report local storage read failed errorClass={}", e.getClass().getSimpleName());
            throw new ApiException(ErrorCode.INTERNAL_ERROR);
        }
    }

    private Path resolve(String objectKey) {
        Path target = root.resolve(objectKey).normalize();
        if (!target.startsWith(root)) {
            throw new ApiException(ErrorCode.BAD_REQUEST);
        }
        return target;
    }
}
