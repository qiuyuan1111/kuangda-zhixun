package cn.edu.cumt.campus.resource.application;

import cn.edu.cumt.campus.resource.infrastructure.persistence.entity.OpeningRuleEntity;
import cn.edu.cumt.campus.resource.infrastructure.persistence.repository.OpeningRuleRepository;
import cn.edu.cumt.campus.resource.infrastructure.config.ResourceProperties;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.List;

/**
 * 教务空闲教室定时调度器（FR-A-014 / BR-A-007 / BR-A-020）：
 * - 默认每天按开放规则 {@code opening_rule.prefetch_hour_local}（IF-A-11b，迁移基线默认 21，生产已调为 8）
 *   自动执行一次：采集当天 25 项 + 次日（后一天）25 项（共 50 项）；
 * - 可通过 {@code campus.resource.collector.daily-run-hour} 显式覆盖触发小时（默认留空，以开放规则为准）；
 * - 当天多次整点轮询默认关闭（由 {@code campus.resource.collector.hourly-polling-enabled} 控制）；
 * - 注意：单次窗口触发时若服务不可用则当天不会自动补跑，需人工触发/补传；
 * - 启动时与每 5 分钟自动扫描 UPLOADING / UPLOAD_FAILED 任务就地续传。
 */
@Component
public class CollectionScheduler {

    private static final Logger log = LoggerFactory.getLogger(CollectionScheduler.class);
    private static final ZoneId CAMPUS_ZONE = ZoneId.of("Asia/Shanghai");
    private static final int DEFAULT_PREFETCH_HOUR = 21;
    private static final int MIN_HOUR_OF_DAY = 0;
    private static final int MAX_HOUR_OF_DAY = 23;

    private final ResourceProperties properties;
    private final CollectionOrchestrator orchestrator;
    private final OpeningRuleRepository openingRuleRepository;

    public CollectionScheduler(ResourceProperties properties,
                               CollectionOrchestrator orchestrator,
                               OpeningRuleRepository openingRuleRepository) {
        this.properties = properties;
        this.orchestrator = orchestrator;
        this.openingRuleRepository = openingRuleRepository;
    }

    /** 当前开放规则配置的次日预取小时（prefetchHourLocal，对齐迁移基线缺省 21）。 */
    public int resolvePrefetchHour() {
        return openingRuleRepository.findFirstByCurrentTrueOrderByVersionSeqDesc()
                .map(OpeningRuleEntity::getPrefetchHourLocal)
                .filter(hour -> hour >= MIN_HOUR_OF_DAY && hour <= MAX_HOUR_OF_DAY)
                .orElse(DEFAULT_PREFETCH_HOUR);
    }

    public boolean isPrefetchHour(int hour) {
        return hour == resolvePrefetchHour();
    }

    /** 每日单次双日采集触发小时：默认留空以开放规则 prefetchHourLocal（IF-A-11b）为准，仅在显式配置时覆盖。 */
    public int resolveDailyCollectionHour() {
        Integer configured = properties.getCollector().getDailyRunHour();
        if (configured != null && configured >= MIN_HOUR_OF_DAY && configured <= MAX_HOUR_OF_DAY) {
            return configured;
        }
        return resolvePrefetchHour();
    }

    public boolean isDailyCollectionHour(int hour) {
        return hour == resolveDailyCollectionHour();
    }

    /** 可选整点轮询（默认关闭）；显式开启时在 08:00~20:00 查当天 25 项，且避开每日双日采集整点避免重复 */
    @Scheduled(cron = "0 0 8-20 * * *", zone = "Asia/Shanghai")
    public void runHourlyTodayRound() {
        if (!properties.getCollector().isEnabled()) {
            return;
        }
        if (!properties.getCollector().isHourlyPollingEnabled()) {
            return;
        }
        ZonedDateTime now = ZonedDateTime.now(CAMPUS_ZONE);
        if (isDailyCollectionHour(now.getHour())) {
            log.info("当前整点 {} 与每日双日采集时间相同，跳过普通整点轮次避免重复", now.getHour());
            return;
        }
        LocalDate today = now.toLocalDate();
        String roundId = CollectionOrchestrator.buildRoundId(today, now.getHour(), false);
        log.info("触发整点采集轮次 roundId={} targetDate={}", roundId, today);
        orchestrator.executeRoundForDate(today, roundId, "SCHEDULED");
    }

    /**
     * 每小时整点检查是否到达每日双日采集小时（默认 08:00，北京时间），
     * 命中时执行一次：当天 25 项 + 后一天（次日）25 项，共 50 项。
     */
    @Scheduled(cron = "0 0 * * * *", zone = "Asia/Shanghai")
    public void runConfiguredPrefetchHourRound() {
        if (!properties.getCollector().isEnabled()) {
            return;
        }
        ZonedDateTime now = ZonedDateTime.now(CAMPUS_ZONE);
        if (!isDailyCollectionHour(now.getHour())) {
            return;
        }
        LocalDate today = now.toLocalDate();
        runDailyTodayAndNextDayRoundFor(today);
    }

    /** 每日单次双日采集入口（使用当前生效的每日触发小时，默认 08:00）。 */
    public List<CollectionOrchestrator.RoundSummary> runDailyTodayAndNextDayRoundFor(LocalDate today) {
        return runDailyTodayAndNextDayRoundFor(today, resolveDailyCollectionHour());
    }

    /** 兼容旧调用方：按开放规则 prefetchHourLocal 执行当天 + 次日双日采集。 */
    public List<CollectionOrchestrator.RoundSummary> runEveningTodayAndNextDayRoundFor(LocalDate today) {
        return runDailyTodayAndNextDayRoundFor(today, resolvePrefetchHour());
    }

    /** 双日轮次核心执行逻辑（先查当天 25 项，再查后一天/次日 25 项，共 50 项）。 */
    public List<CollectionOrchestrator.RoundSummary> runDailyTodayAndNextDayRoundFor(LocalDate today,
                                                                                     int scheduleHour) {
        LocalDate tomorrow = today.plusDays(1);

        String todayRoundId = CollectionOrchestrator.buildRoundId(today, scheduleHour, false);
        log.info("触发 {}:00 当天采集轮次 roundId={} targetDate={}", scheduleHour, todayRoundId, today);
        CollectionOrchestrator.RoundSummary s1 =
                orchestrator.executeRoundForDate(today, todayRoundId, "SCHEDULED");

        String nextRoundId = CollectionOrchestrator.buildRoundId(today, scheduleHour, true);
        log.info("触发 {}:00 次日预取轮次 roundId={} targetDate={}", scheduleHour, nextRoundId, tomorrow);
        CollectionOrchestrator.RoundSummary s2 =
                orchestrator.executeRoundForDate(tomorrow, nextRoundId, "SCHEDULED");

        return List.of(s1, s2);
    }

    /** 服务启动后自动检查未完成上传的任务并就地续传（BR-A-020 / NFR-A-004） */
    @EventListener(ApplicationReadyEvent.class)
    public void resumeUploadsOnStartup() {
        if (!properties.getCollector().isEnabled()) {
            return;
        }
        int count = orchestrator.resumePendingUploads();
        if (count > 0) {
            log.info("服务启动续传完成，已补传成功 {} 份待传件", count);
        }
    }

    /** 每 5 分钟重试处于 UPLOAD_FAILED 的待传件（不重查教务） */
    @Scheduled(fixedDelay = 300_000L, initialDelay = 60_000L)
    public void retryFailedUploadsPeriodically() {
        if (!properties.getCollector().isEnabled()) {
            return;
        }
        orchestrator.resumePendingUploads();
    }
}
