package cn.edu.cumt.campus.resource.infrastructure.fetcher;

import cn.edu.cumt.campus.resource.domain.port.AcademicFetcher;
import cn.edu.cumt.campus.resource.infrastructure.excel.AcademicExcelProcessor;
import cn.edu.cumt.campus.resource.infrastructure.persistence.entity.ClassroomEntity;
import cn.edu.cumt.campus.resource.infrastructure.persistence.repository.ClassroomRepository;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.nio.file.Files;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * 开发与联调期样表采集器（支持 0 间空表、真实台账多间教室、以及故障/缺页注入验收测试）。
 */
@Component
public class MockSampleAcademicFetcher implements AcademicFetcher {

    public enum FaultMode {
        NONE,
        ALWAYS_TIMEOUT,
        FAIL_ONCE_THEN_SUCCEED,
        TRUNCATED_ROWS,
        ZERO_EMPTY_LIST
    }

    private final AcademicExcelProcessor excelProcessor;
    private final ClassroomRepository classroomRepository;

    private volatile FaultMode faultMode = FaultMode.NONE;
    private final AtomicInteger invocationCounter = new AtomicInteger(0);

    public MockSampleAcademicFetcher(AcademicExcelProcessor excelProcessor,
                                     ClassroomRepository classroomRepository) {
        this.excelProcessor = excelProcessor;
        this.classroomRepository = classroomRepository;
    }

    @Override
    public String mode() {
        return "mock";
    }

    public void setFaultMode(FaultMode faultMode) {
        this.faultMode = faultMode;
    }

    public void resetCounter() {
        this.invocationCounter.set(0);
    }

    public int getInvocationCount() {
        return this.invocationCounter.get();
    }

    @Override
    public FetchResult fetch(FetchRequest request) {
        int callNo = invocationCounter.incrementAndGet();

        if (faultMode == FaultMode.ALWAYS_TIMEOUT) {
            throw new IllegalStateException("模拟教务系统查询超时（无文件返回）");
        }
        if (faultMode == FaultMode.FAIL_ONCE_THEN_SUCCEED && callNo == 1) {
            throw new IllegalStateException("模拟首次查询超时（等待原条件复查一次）");
        }

        List<AcademicExcelProcessor.SampleRoomRow> sampleRows = new ArrayList<>();
        if (faultMode != FaultMode.ZERO_EMPTY_LIST) {
            List<ClassroomEntity> rooms = classroomRepository.findByBuildingIdAndVenueCategory(
                    request.scope().buildingId(), request.scope().venueCategory());
            for (ClassroomEntity room : rooms) {
                sampleRows.add(new AcademicExcelProcessor.SampleRoomRow(
                        room.getAcademicVenueName(), "110", "40", room.getFloorNo()));
            }
        }

        int expectedCount = sampleRows.size();
        List<AcademicExcelProcessor.SampleRoomRow> exportRows = sampleRows;
        if (faultMode == FaultMode.TRUNCATED_ROWS && sampleRows.size() > 1) {
            // 模拟分页截断：页面显示总数 N，但导出的 Excel 少了若干行（TC-A-023）
            exportRows = sampleRows.subList(0, sampleRows.size() - 1);
        }

        byte[] bytes = excelProcessor.buildStandardSampleWorkbook(
                request.scope().campus(),
                request.academicBuildingCode(),
                request.scope().venueCategory(),
                exportRows
        );
        try {
            Files.createDirectories(request.targetRawFilePath().getParent());
            Files.write(request.targetRawFilePath(), bytes);
        } catch (IOException e) {
            throw new IllegalStateException("写入 Mock 教务原件失败", e);
        }

        return new FetchResult(request.targetRawFilePath(), expectedCount, Instant.now());
    }
}
