package cn.edu.cumt.campus.resource.domain.port;

import cn.edu.cumt.campus.resource.domain.model.CollectionScope;

import java.nio.file.Path;
import java.time.Instant;
import java.time.LocalDate;

public interface AcademicFetcher {

    String mode();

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
