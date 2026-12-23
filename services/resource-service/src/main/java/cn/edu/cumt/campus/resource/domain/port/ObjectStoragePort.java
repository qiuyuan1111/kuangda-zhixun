package cn.edu.cumt.campus.resource.domain.port;

/**
 * 私有对象存储端口，抽象本地模拟存储与华为云 OBS / S3 兼容存储。
 */
public interface ObjectStoragePort {

    /** 上传对象字节并返回存储元数据与校验摘要。 */
    StoredObject putObject(String objectKey, byte[] content);

    /** 按对象键读取字节内容。 */
    byte[] getObject(String objectKey);

    /** 按对象键删除对象（用于事务回滚补偿清理）。 */
    void deleteObject(String objectKey);

    record StoredObject(String bucket, String objectKey, long sizeBytes, String sha256) {
    }
}
