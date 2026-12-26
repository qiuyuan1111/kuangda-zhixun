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

public class LocalReportFileStorage implements ReportFileStorage {

    private static final Logger log = LoggerFactory.getLogger(LocalReportFileStorage.class);

    private final Path root;

    public LocalReportFileStorage(String storageDir) {
        this.root = Paths.get(storageDir).toAbsolutePath().normalize();
    }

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
