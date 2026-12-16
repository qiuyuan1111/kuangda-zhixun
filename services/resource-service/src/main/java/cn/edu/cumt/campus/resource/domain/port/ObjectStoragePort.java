package cn.edu.cumt.campus.resource.domain.port;

public interface ObjectStoragePort {

    StoredObject putObject(String objectKey, byte[] content);

    byte[] getObject(String objectKey);

    record StoredObject(String bucket, String objectKey, long sizeBytes, String sha256) {
    }
}
