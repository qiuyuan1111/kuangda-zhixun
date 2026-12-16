package cn.edu.cumt.campus.resource.infrastructure.storage;

import cn.edu.cumt.campus.resource.domain.port.ObjectStoragePort;
import cn.edu.cumt.campus.resource.infrastructure.config.ResourceProperties;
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
public class LocalObjectStorageAdapter implements ObjectStoragePort {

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
                throw new IllegalArgumentException("非法对象路径: " + objectKey);
            }
            Files.createDirectories(target.getParent());
            Files.write(target, content);
            return new StoredObject(
                    properties.getStorage().getBucket(),
                    objectKey,
                    content.length,
                    sha256Hex(content)
            );
        } catch (IOException e) {
            throw new IllegalStateException("写入归档存储失败: " + objectKey, e);
        }
    }

    @Override
    public byte[] getObject(String objectKey) {
        try {
            Path root = Paths.get(properties.getStorage().getLocalRoot()).toAbsolutePath().normalize();
            Path target = root.resolve(objectKey).normalize();
            if (!target.startsWith(root) || !Files.exists(target)) {
                throw new IllegalArgumentException("归档文件不存在: " + objectKey);
            }
            return Files.readAllBytes(target);
        } catch (IOException e) {
            throw new IllegalStateException("读取归档文件失败: " + objectKey, e);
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
