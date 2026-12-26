package cn.edu.cumt.campus.governance.infrastructure.storage;

import cn.edu.cumt.campus.governance.domain.ApiException;
import cn.edu.cumt.campus.governance.domain.ErrorCode;
import cn.edu.cumt.campus.governance.domain.port.ReportFileStorage;
import com.obs.services.ObsClient;
import com.obs.services.exception.ObsException;
import com.obs.services.model.ObsObject;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.Optional;

public class ObsReportFileStorage implements ReportFileStorage {

    private static final Logger log = LoggerFactory.getLogger(ObsReportFileStorage.class);

    private final ObsClient obsClient;
    private final String bucket;

    public ObsReportFileStorage(ObsClient obsClient, String bucket) {
        this.obsClient = obsClient;
        this.bucket = bucket;
    }

    @Override
    public void store(String objectKey, byte[] content) {
        try {
            obsClient.putObject(bucket, objectKey, new ByteArrayInputStream(content));
        } catch (ObsException e) {
            log.error("report obs put failed responseCode={} errorCode={}",
                    e.getResponseCode(), e.getErrorCode());
            throw new ApiException(ErrorCode.DEPENDENCY_UNAVAILABLE);
        }
    }

    @Override
    public Optional<byte[]> load(String objectKey) {
        try {
            ObsObject object = obsClient.getObject(bucket, objectKey);
            if (object == null || object.getObjectContent() == null) {
                return Optional.empty();
            }
            try (InputStream input = object.getObjectContent()) {
                return Optional.of(input.readAllBytes());
            }
        } catch (ObsException e) {
            if (e.getResponseCode() == 404) {
                return Optional.empty();
            }
            log.error("report obs get failed responseCode={} errorCode={}",
                    e.getResponseCode(), e.getErrorCode());
            throw new ApiException(ErrorCode.DEPENDENCY_UNAVAILABLE);
        } catch (IOException e) {
            log.error("report obs read failed errorClass={}", e.getClass().getSimpleName());
            throw new ApiException(ErrorCode.DEPENDENCY_UNAVAILABLE);
        }
    }
}
