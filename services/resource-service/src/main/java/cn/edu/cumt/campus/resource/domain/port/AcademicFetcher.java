package cn.edu.cumt.campus.resource.domain.port;

import cn.edu.cumt.campus.resource.domain.model.CollectionScope;

import java.nio.file.Path;
import java.time.Instant;
import java.time.LocalDate;

/**
 * 教务系统空闲教室取数端口，屏蔽 mock、HTTP 直调与 Playwright 自动化采集差异。
 */
public interface AcademicFetcher {

    /** 返回适配器模式标识（如 mock、http、playwright）。 */
    String mode();

    /** 执行单任务取数并落盘原始 Excel 文件。 */
    FetchResult fetch(FetchRequest request);

    record FetchRequest(
            String taskId,
            LocalDate targetDate,
            CollectionScope scope,
            String academicBuildingCode,
            Path targetRawFilePath
    ) {
    }

    record FetchResult(
            Path rawFilePath,
            int expectedRowCount,
            Instant capturedAt
    ) {
    }
}
