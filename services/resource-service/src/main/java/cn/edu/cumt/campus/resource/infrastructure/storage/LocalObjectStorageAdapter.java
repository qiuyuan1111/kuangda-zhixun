package cn.edu.cumt.campus.resource.infrastructure.storage;

import cn.edu.cumt.campus.resource.domain.exception.BizException;
import cn.edu.cumt.campus.resource.domain.exception.ErrorCode;
import cn.edu.cumt.campus.resource.domain.port.ObjectStoragePort;
import cn.edu.cumt.campus.resource.infrastructure.config.ResourceProperties;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;

/**
 * 私有对象存储本地适配器（模拟华为云 OBS 私有桶，防路径穿越，生产替换为 OBS SDK）。
 */
@Service
@ConditionalOnProperty(prefix = "campus.resource.storage", name = "type", havingValue = "local", matchIfMissing = true)
public class LocalObjectStorageAdapter implements ObjectStoragePort {

    private static final Logger log = LoggerFactory.getLogger(LocalObjectStorageAdapter.class);

    private final ResourceProperties properties;

    public LocalObjectStorageAdapter(ResourceProperties properties) {
        this.properties = properties;
    }

    @Override
    public StoredObject putObject(String objectKey, byte[] content) {
        try {
            Path root = Paths.get(properties.getStorage().getLocalRoot()).toAbsolutePath().normalize();
            Path target = root.resolve(objectKey).normalize();
            if (!target.startsWith(root)) {
                throw new BizException(ErrorCode.BAD_REQUEST, "非法对象存储路径");
            }
            Files.createDirectories(target.getParent());
            Files.write(target, content);
            return new StoredObject(
                    properties.getStorage().getBucket(),
                    objectKey,
                    content.length,
                    sha256Hex(content)
            );
        } catch (BizException ex) {
            throw ex;
        } catch (IOException e) {
            throw new IllegalStateException("写入归档存储失败: " + objectKey, e);
        }
    }

    @Override
    public byte[] getObject(String objectKey) {
        try {
            Path root = Paths.get(properties.getStorage().getLocalRoot()).toAbsolutePath().normalize();
            Path target = root.resolve(objectKey).normalize();
            if (!target.startsWith(root)) {
                throw new BizException(ErrorCode.BAD_REQUEST, "非法对象存储路径");
            }
            if (!Files.exists(target)) {
                throw new BizException(ErrorCode.NOT_FOUND, "归档文件不存在");
            }
            return Files.readAllBytes(target);
        } catch (BizException ex) {
            throw ex;
        } catch (IOException e) {
            throw new IllegalStateException("读取归档文件失败: " + objectKey, e);
        }
    }

    @Override
    public void deleteObject(String objectKey) {
        try {
            Path root = Paths.get(properties.getStorage().getLocalRoot()).toAbsolutePath().normalize();
            Path target = root.resolve(objectKey).normalize();
            if (target.startsWith(root)) {
                Files.deleteIfExists(target);
            }
        } catch (IOException ex) {
            log.warn("回滚清理本地归档文件失败 objectKey={}", objectKey, ex);
        }
    }

    public static String sha256Hex(byte[] bytes) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            return HexFormat.of().formatHex(md.digest(bytes));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
