package cn.edu.cumt.campus.resource.domain.port;

import java.util.Optional;

public interface IdempotencyStore {

    <T> Optional<T> findExisting(String callerId, String apiEndpoint, String idempotencyKey,
                                 String requestHash, Class<T> responseType);

    void saveRecord(String callerId, String apiEndpoint, String idempotencyKey,
                    String requestHash, Object responseData);

    String canonicalHash(Object payload);
}
