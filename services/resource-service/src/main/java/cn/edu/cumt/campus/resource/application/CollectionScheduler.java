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

/**
 * 教务空闲教室 14 轮定时调度器（FR-A-014 / BR-A-007 / BR-A-020）：
 * - 北京时间 08:00 至 20:00 每逢整点：采集当天 25 项（5 栋楼 × 5 双节段）；
 * - 北京时间 21:00：采集当天 25 项 + 预取次日 25 项（共 50 项）；
 * - 启动时与每 5 分钟自动扫描 UPLOADING / UPLOAD_FAILED 任务就地续传。
 */
@Component
public class CollectionScheduler {

    private static final Logger log = LoggerFactory.getLogger(CollectionScheduler.class);
    private static final ZoneId CAMPUS_ZONE = ZoneId.of("Asia/Shanghai");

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

    /** 当前开放规则配置的次日预取小时（prefetchHourLocal，缺省 21）。 */
    public int resolvePrefetchHour() {
        return openingRuleRepository.findFirstByCurrentTrueOrderByVersionSeqDesc()
                .map(OpeningRuleEntity::getPrefetchHourLocal)
                .filter(hour -> hour >= 0 && hour <= 23)
                .orElse(21);
    }

    public boolean isPrefetchHour(int hour) {
        return hour == resolvePrefetchHour();
    }

    /** 08:00 至 20:00 每小时整点（13 轮），各查当天 25 项；若配置的预取小时落在该区间，由预取轮次统一执行 */
    @Scheduled(cron = "0 0 8-20 * * *", zone = "Asia/Shanghai")
    public void runHourlyTodayRound() {
        if (!properties.getCollector().isEnabled()) {
            return;
        }
        ZonedDateTime now = ZonedDateTime.now(CAMPUS_ZONE);
        if (isPrefetchHour(now.getHour())) {
            log.info("当前整点 {} 与开放规则 prefetchHourLocal 相同，跳过普通整点轮次，交由预取轮次执行", now.getHour());
            return;
        }
        LocalDate today = now.toLocalDate();
        String roundId = CollectionOrchestrator.buildRoundId(today, now.getHour(), false);
        log.info("触发整点采集轮次 roundId={} targetDate={}", roundId, today);
        orchestrator.executeRoundForDate(today, roundId, "SCHEDULED");
    }

    /**
     * 按开放规则 prefetchHourLocal 动态触发末轮预取：每小时整点检查一次当前小时是否等于配置的预取小时，
     * 命中时查当天 25 项 + 预取次日 25 项（默认 21:00 即第 14 轮）。
     */
    @Scheduled(cron = "0 0 * * * *", zone = "Asia/Shanghai")
    public void runConfiguredPrefetchHourRound() {
        if (!properties.getCollector().isEnabled()) {
            return;
        }
        ZonedDateTime now = ZonedDateTime.now(CAMPUS_ZONE);
        if (!isPrefetchHour(now.getHour())) {
            return;
        }
        LocalDate today = now.toLocalDate();
        runEveningTodayAndNextDayRoundFor(today);
    }

    /** 末轮双日轮次核心执行逻辑（先查当天 25 项，再预取次日 25 项，共 50 项）；轮次号使用配置的预取小时 */
    public java.util.List<CollectionOrchestrator.RoundSummary> runEveningTodayAndNextDayRoundFor(LocalDate today) {
        LocalDate tomorrow = today.plusDays(1);
        int prefetchHour = resolvePrefetchHour();

        String todayRoundId = CollectionOrchestrator.buildRoundId(today, prefetchHour, false);
        log.info("触发 {}:00 当天末轮采集 roundId={} targetDate={}", prefetchHour, todayRoundId, today);
        CollectionOrchestrator.RoundSummary s1 =
                orchestrator.executeRoundForDate(today, todayRoundId, "SCHEDULED");

        String nextRoundId = CollectionOrchestrator.buildRoundId(today, prefetchHour, true);
        log.info("触发 {}:00 次日预取轮次 roundId={} targetDate={}", prefetchHour, nextRoundId, tomorrow);
        CollectionOrchestrator.RoundSummary s2 =
                orchestrator.executeRoundForDate(tomorrow, nextRoundId, "SCHEDULED");

        return java.util.List.of(s1, s2);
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
