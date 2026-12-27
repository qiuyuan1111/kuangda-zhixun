package cn.edu.cumt.campus.governance.infrastructure.storage;

import cn.edu.cumt.campus.governance.domain.ApiException;
import cn.edu.cumt.campus.governance.domain.ErrorCode;
import com.obs.services.ObsClient;
import com.obs.services.exception.ObsException;
import com.obs.services.model.ObsObject;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.io.ByteArrayInputStream;
import java.io.InputStream;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * ObsReportFileStorageTest 自动化测试类。
 */
@DisplayName("OBS 私有桶报告存储适配器单元测试")
class ObsReportFileStorageTest {

    @Test
    @DisplayName("上传到配置的私有桶与对象键，下载读取对象流")
    void storesAndLoadsFromPrivateBucket() throws Exception {
        ObsClient client = mock(ObsClient.class);
        ObsReportFileStorage storage = new ObsReportFileStorage(client, "campus-private-bucket");
        byte[] content = "docx-bytes".getBytes(java.nio.charset.StandardCharsets.UTF_8);
        storage.store("RPT-1.docx", content);
        ArgumentCaptor<InputStream> stream = ArgumentCaptor.forClass(InputStream.class);
        verify(client).putObject(eq("campus-private-bucket"), eq("RPT-1.docx"), stream.capture());
        assertArrayEquals(content, stream.getValue().readAllBytes());

        ObsObject object = new ObsObject();
        object.setObjectContent(new ByteArrayInputStream(content));
        when(client.getObject("campus-private-bucket", "RPT-1.docx")).thenReturn(object);
        Optional<byte[]> loaded = storage.load("RPT-1.docx");
        assertTrue(loaded.isPresent());
        assertArrayEquals(content, loaded.get());
    }

    @Test
    @DisplayName("对象不存在返回空，上传/读取服务异常映射为依赖服务不可用")
    void mapsObsErrors() {
        ObsClient client = mock(ObsClient.class);
        ObsReportFileStorage storage = new ObsReportFileStorage(client, "campus-private-bucket");
        ObsException notFound = new ObsException("not found");
        notFound.setResponseCode(404);
        when(client.getObject("campus-private-bucket", "missing.docx")).thenThrow(notFound);
        assertTrue(storage.load("missing.docx").isEmpty());

        ObsException serverError = new ObsException("obs unavailable");
        serverError.setResponseCode(503);
        when(client.getObject("campus-private-bucket", "other.docx")).thenThrow(serverError);
        ApiException loadError = assertThrows(ApiException.class, () -> storage.load("other.docx"));
        assertEquals(ErrorCode.DEPENDENCY_UNAVAILABLE, loadError.errorCode());

        when(client.putObject(
                eq("campus-private-bucket"), eq("RPT-2.docx"),
                org.mockito.ArgumentMatchers.any(InputStream.class)))
                .thenThrow(serverError);
        ApiException storeError = assertThrows(ApiException.class,
                () -> storage.store("RPT-2.docx", new byte[]{1}));
        assertEquals(ErrorCode.DEPENDENCY_UNAVAILABLE, storeError.errorCode());
    }
}
