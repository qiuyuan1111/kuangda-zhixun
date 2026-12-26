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

/**
 * OBS 私有桶报告存储实现。
 */
public class ObsReportFileStorage implements ReportFileStorage {

    private static final Logger log = LoggerFactory.getLogger(ObsReportFileStorage.class);
    private static final int OBS_NOT_FOUND_STATUS = 404;

    private final ObsClient obsClient;
    private final String bucket;

    /**
     * 创建 {@link ObsReportFileStorage} 实例并注入所需依赖。
     *
     * @param obsClient 入参 {@code obsClient}
     * @param bucket 入参 {@code bucket}
     */
    public ObsReportFileStorage(ObsClient obsClient, String bucket) {
        this.obsClient = obsClient;
        this.bucket = bucket;
    }

    /**
     * 将报告文件写入 OBS 私有桶，失败时返回 50301。
     *
     * @param objectKey 私有存储对象键
     * @param content 入参 {@code content}
     * @throws ApiException 业务校验、鉴权或状态冲突失败时抛出
     */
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

    /**
     * 读取 OBS 私有桶对象，404 视为不存在，其他失败返回 50301。
     *
     * @param objectKey 私有存储对象键
     * @return 处理结果或查询结果
     * @throws ApiException 业务校验、鉴权或状态冲突失败时抛出
     */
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
            if (e.getResponseCode() == OBS_NOT_FOUND_STATUS) {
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
