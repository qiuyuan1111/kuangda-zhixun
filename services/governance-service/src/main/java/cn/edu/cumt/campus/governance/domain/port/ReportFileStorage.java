package cn.edu.cumt.campus.governance.domain.port;

import java.util.Optional;

public interface ReportFileStorage {

    void store(String objectKey, byte[] content);

    Optional<byte[]> load(String objectKey);
}
