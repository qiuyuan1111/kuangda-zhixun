package cn.edu.cumt.campus.resource.application;

import cn.edu.cumt.campus.resource.domain.model.CollectionScope;
import cn.edu.cumt.campus.resource.infrastructure.excel.AcademicExcelProcessor;
import cn.edu.cumt.campus.resource.domain.port.AcademicFetcher;
import cn.edu.cumt.campus.resource.infrastructure.config.ResourceProperties;
import cn.edu.cumt.campus.resource.infrastructure.persistence.entity.AcademicCalendarEntity;
import cn.edu.cumt.campus.resource.infrastructure.persistence.entity.BuildingEntity;
import cn.edu.cumt.campus.resource.infrastructure.persistence.entity.CollectionTaskEntity;
import cn.edu.cumt.campus.resource.infrastructure.persistence.repository.AcademicCalendarRepository;
import cn.edu.cumt.campus.resource.infrastructure.persistence.repository.BuildingRepository;
import cn.edu.cumt.campus.resource.infrastructure.persistence.repository.CollectionTaskRepository;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/**
 * 每日教务采集双阶段编排引擎（FR-A-014 / FR-A-015 / BR-A-015 / BR-A-017 / BR-A-018 / BR-A-019 / BR-A-020）。
 * 严格分离“取数阶段”与“上传阶段”，支持失败复查 1 次、兜底告警、以及断网/重启后仅从上传阶段就地续传。
 */
@Service
public class CollectionOrchestrator {

    private static final Logger log = LoggerFactory.getLogger(CollectionOrchestrator.class);
    private static final ZoneId CAMPUS_ZONE = ZoneId.of("Asia/Shanghai");
    private static final DateTimeFormatter ROUND_DATE_FMT = DateTimeFormatter.ofPattern("yyyyMMdd");
    private static final String COLLECTOR_OPERATOR_ID = "collector-svc-01";
    private static final String COLLECTOR_ROLE = "COLLECTOR_SVC";

    private final ResourceProperties properties;
    private final AcademicCalendarRepository calendarRepository;
    private final BuildingRepository buildingRepository;
    private final CollectionTaskRepository taskRepository;
    private final CollectionTaskUseCase taskService;
    private final NoticeUploadUseCase noticeUploadService;
    private final AcademicExcelProcessor excelProcessor;
    private final Map<String, AcademicFetcher> fetchersByMode;
    private final ObjectMapper objectMapper;

    /** 可注入模拟上传中断故障（供 TC-A-024 自动化验收测试使用） */
    private volatile boolean simulateUploadFailure = false;

    public CollectionOrchestrator(ResourceProperties properties,
                                         AcademicCalendarRepository calendarRepository,
                                         BuildingRepository buildingRepository,
                                         CollectionTaskRepository taskRepository,
                                         CollectionTaskUseCase taskService,
                                         NoticeUploadUseCase noticeUploadService,
                                         AcademicExcelProcessor excelProcessor,
                                         List<AcademicFetcher> fetchers,
                                         ObjectMapper objectMapper) {
        this.properties = properties;
        this.calendarRepository = calendarRepository;
        this.buildingRepository = buildingRepository;
        this.taskRepository = taskRepository;
        this.taskService = taskService;
        this.noticeUploadService = noticeUploadService;
        this.excelProcessor = excelProcessor;
        this.objectMapper = objectMapper;
        this.fetchersByMode = new HashMap<>();
        for (AcademicFetcher f : fetchers) {
            this.fetchersByMode.put(f.mode(), f);
        }
    }

    public void setSimulateUploadFailure(boolean simulateUploadFailure) {
        this.simulateUploadFailure = simulateUploadFailure;
    }

    public record RoundSummary(
            String roundId,
            LocalDate targetDate,
            int totalTasks,
            int parsedCount,
            int fetchFailedCount,
            int uploadFailedCount
    ) {
    }

    public record UploadManifest(
            String taskId,
            String roundId,
            String targetDate,
            String capturedAt,
            CollectionScope scope,
            Integer expectedRowCount,
            String uploadIdempotencyKey,
            String rawFilePath,
            String annotatedFilePath,
            String annotatedFilename
    ) {
    }

    /**
     * 执行单日一轮全量采集（5 栋楼 × 5 个双节段 = 25 项，BR-A-015）。
     */
    public RoundSummary executeRoundForDate(LocalDate targetDate, String roundId, String triggerMode) {
        Optional<AcademicCalendarEntity> calOpt = calendarRepository.findByCalendarDate(targetDate);
        if (calOpt.isEmpty() || !calOpt.get().isCollectionEnabled()) {
            log.info("日期 {} 无校历或未启用采集，跳过本轮 roundId={}", targetDate, roundId);
            return new RoundSummary(roundId, targetDate, 0, 0, 0, 0);
        }
        AcademicCalendarEntity cal = calOpt.get();
        ResourceProperties.Collector cfg = properties.getCollector();
        Map<String, BuildingEntity> buildingMap = new HashMap<>();
        for (BuildingEntity b : buildingRepository.findByBuildingIdIn(cfg.getBuildingIds())) {
            buildingMap.put(b.getBuildingId(), b);
        }
        if (!buildingMap.isEmpty()) {
            resolveFetcher().prepareSessionForRound();
        }

        int total = 0;
        int parsed = 0;
        int fetchFailed = 0;
        int uploadFailed = 0;
        OffsetDateTime scheduledAt = OffsetDateTime.now(CAMPUS_ZONE);

        for (String buildingId : cfg.getBuildingIds()) {
            BuildingEntity building = buildingMap.get(buildingId);
            if (building == null) {
                log.warn("未找到楼栋台账 buildingId={}，跳过", buildingId);
                continue;
            }
            String buildingCode = building.getAcademicBuildingCode() != null
                    ? building.getAcademicBuildingCode() : buildingId;

            for (String periodPair : cfg.getPeriodPairs()) {
                total++;
                String compactPair = periodPair.replace("-", "");
                String taskId = buildTaskId(roundId, buildingId, compactPair);
                CollectionScope scope = new CollectionScope(
                        cal.getTermCode(),
                        cfg.getCampus(),
                        cal.getAcademicWeek(),
                        cal.getWeekday(),
                        buildingId,
                        cfg.getVenueCategory(),
                        CollectionScope.parsePeriodPair(periodPair)
                );

                String finalStage = executeSingleTask(taskId, roundId, triggerMode, targetDate,
                        scope, buildingCode, scheduledAt);
                if ("PARSED".equals(finalStage)) {
                    parsed++;
                } else if ("FETCH_FAILED".equals(finalStage)) {
                    fetchFailed++;
                } else if ("UPLOAD_FAILED".equals(finalStage)) {
                    uploadFailed++;
                }
            }
        }
        log.info("采集轮次完成 roundId={} targetDate={} total={} parsed={} fetchFailed={} uploadFailed={}",
                roundId, targetDate, total, parsed, fetchFailed, uploadFailed);
        return new RoundSummary(roundId, targetDate, total, parsed, fetchFailed, uploadFailed);
    }

    /**
     * 单任务完整双阶段执行（登记 -> 取数[最多复查1次] -> 校验与副本落盘 -> 上传）。
     */
    public String executeSingleTask(String taskId, String roundId, String triggerMode,
                                    LocalDate targetDate, CollectionScope scope,
                                    String academicBuildingCode, OffsetDateTime scheduledAt) {
        String traceId = UUID.randomUUID().toString();

        // 阶段 0：筛选前登记任务（BR-A-017）
        taskService.registerTask(new CollectionTaskUseCase.CreateTaskRequest(
                taskId, roundId, triggerMode, "ACADEMIC_EXCEL", targetDate, scope, scheduledAt
        ), COLLECTOR_OPERATOR_ID, COLLECTOR_ROLE, traceId);

        CollectionTaskEntity task = taskRepository.findByTaskId(taskId).orElseThrow();
        String uploadIdemKey = task.getUploadIdempotencyKey();

        // 阶段 1：取数（首次失败/缺页按原条件复查 1 次，BR-A-017 / BR-A-019）
        AcademicFetcher fetcher = resolveFetcher();
        Path taskDir = Paths.get(properties.getCollector().getWorkDir(), targetDate.toString(), taskId);
        Path rawPath = taskDir.resolve("raw.xlsx");

        AcademicFetcher.FetchResult fetchResult = null;
        Exception lastFetchEx = null;
        for (int attempt = 1; attempt <= 2; attempt++) {
            String stage = (attempt == 1) ? "FETCHING" : "FETCH_RETRYING";
            taskService.reportStage(taskId, new CollectionTaskUseCase.ReportStageRequest(
                    stage, attempt, null, null, uploadIdemKey, null, null
            ), COLLECTOR_OPERATOR_ID, COLLECTOR_ROLE, traceId);

            try {
                AcademicFetcher.FetchResult candidate = fetcher.fetch(new AcademicFetcher.FetchRequest(
                        taskId, targetDate, scope, academicBuildingCode, rawPath
                ));
                byte[] rawBytes = Files.readAllBytes(candidate.rawFilePath());
                AcademicExcelProcessor.ParsedWorkbook parsed = excelProcessor.parseOriginal(rawBytes);
                excelProcessor.verifyExpectedRowCount(parsed, candidate.expectedRowCount());
                fetchResult = candidate;
                break;
            } catch (Exception ex) {
                lastFetchEx = ex;
                log.warn("取数尝试失败 taskId={} attempt={}/2 reason={}", taskId, attempt, ex.getMessage());
            }
        }

        if (fetchResult == null) {
            // 复查一次仍失败 -> 幂等触发历史复用或 SOURCE_UNAVAILABLE 并向 E 告警（FR-A-015）
            taskService.reportStage(taskId, new CollectionTaskUseCase.ReportStageRequest(
                    "FETCH_FAILED", 2, null, null, uploadIdemKey,
                    "ACADEMIC_FETCH_FAILED",
                    lastFetchEx != null ? truncate(lastFetchEx.getMessage(), 500) : "取数失败"
            ), COLLECTOR_OPERATOR_ID, COLLECTOR_ROLE, traceId);
            return "FETCH_FAILED";
        }

        // 生成带“查询信息”工作表的副本并持久化上传清单（BR-A-018 / BR-A-020）
        String periodPair = scope.toPeriodPair();
        OffsetDateTime capturedLocal = fetchResult.capturedAt().atZone(CAMPUS_ZONE).toOffsetDateTime();
        AcademicExcelProcessor.QueryInfoMeta meta = new AcademicExcelProcessor.QueryInfoMeta(
                taskId, targetDate.toString(), scope.term(), scope.week(), scope.weekday(),
                scope.campus(), scope.buildingId(), academicBuildingCode,
                scope.venueCategory(), periodPair, capturedLocal.toString(),
                fetchResult.expectedRowCount()
        );
        String annotatedFilename = meta.buildAnnotatedFilename();
        Path annotatedPath = taskDir.resolve(annotatedFilename);
        try {
            byte[] rawBytes = Files.readAllBytes(fetchResult.rawFilePath());
            byte[] annotatedBytes = excelProcessor.buildAnnotatedCopy(rawBytes, meta);
            Files.write(annotatedPath, annotatedBytes);

            UploadManifest manifest = new UploadManifest(
                    taskId, roundId, targetDate.toString(), capturedLocal.toString(),
                    scope, fetchResult.expectedRowCount(), uploadIdemKey,
                    fetchResult.rawFilePath().toAbsolutePath().toString(),
                    annotatedPath.toAbsolutePath().toString(),
                    annotatedFilename
            );
            Files.writeString(taskDir.resolve("upload_manifest.json"), objectMapper.writeValueAsString(manifest));
        } catch (IOException e) {
            throw new IllegalStateException("持久化采集原件副本与上传清单失败: " + taskId, e);
        }

        // 阶段 2：上传（仅操作本地已落盘文件与固定幂等键，BR-A-020）
        return executeUploadFromLocalManifest(taskId, taskDir.resolve("upload_manifest.json"), traceId);
    }

    /**
     * 服务重启或定时续传扫描：仅对处于 UPLOADING / UPLOAD_FAILED 的任务从本地落盘文件续传，
     * 绝不重新查询教务系统（BR-A-020 / TC-A-024）。
     */
    public int resumePendingUploads() {
        List<CollectionTaskEntity> pending = taskRepository.findByStageIn(List.of("UPLOADING", "UPLOAD_FAILED"));
        int resumed = 0;
        for (CollectionTaskEntity task : pending) {
            Path manifestPath = Paths.get(
                    properties.getCollector().getWorkDir(),
                    task.getTargetDate().toString(),
                    task.getTaskId(),
                    "upload_manifest.json"
            );
            if (!Files.exists(manifestPath)) {
                log.warn("待续传任务缺少本地清单，需人工补传 taskId={}", task.getTaskId());
                continue;
            }
            String stage = executeUploadFromLocalManifest(task.getTaskId(), manifestPath, UUID.randomUUID().toString());
            if ("PARSED".equals(stage)) {
                resumed++;
            }
        }
        return resumed;
    }

    private String executeUploadFromLocalManifest(String taskId, Path manifestPath, String traceId) {
        CollectionTaskEntity task = taskRepository.findByTaskId(taskId).orElseThrow();
        int nextUploadAttempt = task.getUploadAttemptCount() + 1;

        try {
            UploadManifest manifest = objectMapper.readValue(Files.readString(manifestPath), UploadManifest.class);
            taskService.reportStage(taskId, new CollectionTaskUseCase.ReportStageRequest(
                    "UPLOADING", null, nextUploadAttempt, manifest.expectedRowCount(),
                    manifest.uploadIdempotencyKey(), null, null
            ), COLLECTOR_OPERATOR_ID, COLLECTOR_ROLE, traceId);

            if (simulateUploadFailure) {
                throw new IllegalStateException("模拟上传网络中断或回执丢失（TC-A-024）");
            }

            byte[] rawBytes = Files.readAllBytes(Paths.get(manifest.rawFilePath()));
            byte[] annotatedBytes = Files.readAllBytes(Paths.get(manifest.annotatedFilePath()));

            noticeUploadService.uploadAndIngest(new NoticeUploadUseCase.UploadCommand(
                    rawBytes,
                    taskId + "_raw.xlsx",
                    "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet",
                    annotatedBytes,
                    manifest.annotatedFilename(),
                    "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet",
                    "ACADEMIC_EXCEL",
                    LocalDate.parse(manifest.targetDate()),
                    OffsetDateTime.parse(manifest.capturedAt()),
                    manifest.scope(),
                    manifest.taskId(),
                    manifest.roundId(),
                    manifest.expectedRowCount(),
                    manifest.uploadIdempotencyKey(),
                    COLLECTOR_OPERATOR_ID,
                    COLLECTOR_ROLE,
                    traceId
            ));
            return "PARSED";
        } catch (Exception ex) {
            log.error("上传阶段失败（保持原件待续传，不重查教务）taskId={} attempt={} reason={}",
                    taskId, nextUploadAttempt, ex.getMessage());
            taskService.reportStage(taskId, new CollectionTaskUseCase.ReportStageRequest(
                    "UPLOAD_FAILED", null, nextUploadAttempt, null,
                    task.getUploadIdempotencyKey(), "UPLOAD_TRANSPORT_ERROR",
                    truncate(ex.getMessage(), 500)
            ), COLLECTOR_OPERATOR_ID, COLLECTOR_ROLE, traceId);
            return "UPLOAD_FAILED";
        }
    }

    private AcademicFetcher resolveFetcher() {
        String mode = properties.getCollector().getFetcherMode();
        AcademicFetcher fetcher = fetchersByMode.get(mode);
        if (fetcher == null) {
            throw new IllegalStateException("未知的采集适配器模式: " + mode);
        }
        return fetcher;
    }

    public static String buildRoundId(LocalDate runDate, int hour, boolean nextDayPrefetch) {
        String base = runDate.format(ROUND_DATE_FMT) + "-" + String.format("%02d00", hour);
        return nextDayPrefetch ? base + "-NEXT" : base;
    }

    private static String buildTaskId(String roundId, String buildingId, String compactPair) {
        String base = "TASK-" + roundId + "-" + buildingId + "-" + compactPair;
        return base.length() <= 36 ? base : base.substring(0, 36);
    }

    private static String truncate(String s, int max) {
        if (s == null) return null;
        return s.length() <= max ? s : s.substring(0, max);
    }
}
