package cn.edu.cumt.seatmap;

import cn.edu.cumt.seatmap.api.DetailController;
import cn.edu.cumt.seatmap.api.DetailErrorAdvice;
import cn.edu.cumt.seatmap.api.FeedbackContextController;
import cn.edu.cumt.seatmap.api.ReplayController;
import cn.edu.cumt.seatmap.api.SseStreamTransport;
import cn.edu.cumt.seatmap.api.StreamController;
import cn.edu.cumt.seatmap.application.DetailSnapshotReader;
import cn.edu.cumt.seatmap.application.FeedbackContextService;
import cn.edu.cumt.seatmap.application.SeatMapReplay;
import cn.edu.cumt.seatmap.application.SeatStreamService;
import cn.edu.cumt.seatmap.application.ProjectionSyncService;
import cn.edu.cumt.seatmap.application.SeatMapQuery;
import cn.edu.cumt.seatmap.infrastructure.AgentToolsConfiguration;
import cn.edu.cumt.seatmap.infrastructure.AesGcmFeedbackContextSigner;
import cn.edu.cumt.seatmap.infrastructure.EventJsonParser;
import cn.edu.cumt.seatmap.infrastructure.JdbcAccessAudit;
import cn.edu.cumt.seatmap.infrastructure.JdbcFeedbackAudit;
import cn.edu.cumt.seatmap.infrastructure.JdbcFeedbackContextStore;
import cn.edu.cumt.seatmap.infrastructure.JdbcReplayAudit;
import cn.edu.cumt.seatmap.infrastructure.JdbcStreamAudit;
import cn.edu.cumt.seatmap.infrastructure.JdbcStreamProjection;
import cn.edu.cumt.seatmap.infrastructure.JdbcLayoutProjection;
import cn.edu.cumt.seatmap.infrastructure.JdbcProjectionEventStore;
import cn.edu.cumt.seatmap.infrastructure.RedisFeedbackIdempotency;
import cn.edu.cumt.seatmap.infrastructure.ReplayLayouts;
import cn.edu.cumt.seatmap.infrastructure.RedisPageMappings;
import cn.edu.cumt.seatmap.infrastructure.ResourceCatalog;
import cn.edu.cumt.seatmap.infrastructure.EligibilityEventConsumer;
import cn.edu.cumt.seatmap.infrastructure.ResourceEligibilityClient;
import cn.edu.cumt.seatmap.infrastructure.SeatMapEventConsumer;
import cn.edu.cumt.seatmap.infrastructure.SeatMapKafkaConfiguration;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.JdbcTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import javax.sql.DataSource;
import java.time.Clock;
import java.time.Duration;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

/** 认证层提供 IdentityResolver 与使用 SERVICE_D 的 ResourceEligibilityClient。 */
@Configuration(proxyBeanMethods = false)
@Import({DetailController.class, DetailErrorAdvice.class, StreamController.class, SeatMapKafkaConfiguration.class,
        AgentToolsConfiguration.class})
public class SeatMapConfiguration {
    @Bean
    RedisPageMappings seatMapPages(StringRedisTemplate redis,
                                   @Value("${seatmap.page-ttl:PT10M}") String ttl) {
        return new RedisPageMappings(redis, Duration.parse(ttl));
    }

    @Bean
    ResourceCatalog resourceCatalog(ResourceEligibilityClient resource,
                                    @Value("${seatmap.layout-recheck:PT2S}") String recheck) {
        return new ResourceCatalog(resource, Duration.parse(recheck));
    }

    @Bean
    JdbcLayoutProjection layoutProjection(DataSource dataSource) {
        var jdbc = new JdbcTemplate(dataSource);
        var tx = new TransactionTemplate(new JdbcTransactionManager(dataSource));
        return new JdbcLayoutProjection(jdbc, tx);
    }

    @Bean
    SeatMapQuery seatMapQuery(DataSource dataSource, RedisPageMappings pages, ResourceEligibilityClient resource,
                              ResourceCatalog catalog, JdbcLayoutProjection projection, Clock clock,
                              @Value("${seatmap.service-version:dev}") String version) {
        var jdbc = new JdbcTemplate(dataSource);
        var reader = new DetailSnapshotReader(catalog, projection, pages, clock);
        return new SeatMapQuery(resource, reader, new JdbcAccessAudit(jdbc, version), clock);
    }


    @Bean
    AesGcmFeedbackContextSigner feedbackContextSigner(
            @Value("${seatmap.feedback-context-key:}") String key) {
        return new AesGcmFeedbackContextSigner(key);
    }

    @Bean
    JdbcFeedbackContextStore feedbackContextStore(DataSource dataSource) {
        var jdbc = new JdbcTemplate(dataSource);
        var tx = new TransactionTemplate(new JdbcTransactionManager(dataSource));
        return new JdbcFeedbackContextStore(jdbc, tx);
    }

    @Bean
    JdbcFeedbackAudit feedbackAudit(DataSource dataSource,
                                    @Value("${seatmap.service-version:dev}") String version) {
        return new JdbcFeedbackAudit(new JdbcTemplate(dataSource), version);
    }

    @Bean
    RedisFeedbackIdempotency feedbackIdempotency(StringRedisTemplate redis,
            @Value("${seatmap.feedback-idempotency-ttl:PT24H}") String ttl) {
        return new RedisFeedbackIdempotency(redis, Duration.parse(ttl));
    }

    @Bean
    FeedbackContextService feedbackContextService(ResourceEligibilityClient resource, RedisPageMappings pages,
                                                  JdbcFeedbackContextStore store,
                                                  AesGcmFeedbackContextSigner signer,
                                                  RedisFeedbackIdempotency idempotency,
                                                  JdbcFeedbackAudit audit, Clock clock) {
        return new FeedbackContextService(resource, pages, store, signer, idempotency, audit, clock);
    }

    @Bean
    FeedbackContextController feedbackContextController(
            ObjectProvider<DetailController.IdentityResolver> identities, FeedbackContextService service) {
        return new FeedbackContextController(identities.getIfAvailable(), service);
    }


    @Bean
    ReplayLayouts replayLayouts(DataSource dataSource, ResourceCatalog catalog) {
        return new ReplayLayouts(new JdbcTemplate(dataSource), catalog);
    }

    @Bean
    JdbcReplayAudit replayAudit(DataSource dataSource, @Value("${seatmap.service-version:dev}") String version) {
        return new JdbcReplayAudit(new JdbcTemplate(dataSource), version);
    }

    @Bean
    SeatMapReplay seatMapReplay(ReplayLayouts layouts, ObjectProvider<SeatMapReplay.HistorySource> history,
                                JdbcReplayAudit audit, Clock clock) {
        return new SeatMapReplay(history.getIfAvailable(), layouts, audit, clock);
    }

    @Bean
    ReplayController replayController(ObjectProvider<ReplayController.IdentityResolver> identities,
                                      SeatMapReplay replay) {
        return new ReplayController(identities.getIfAvailable(), replay);
    }

    @Bean
    JdbcStreamProjection streamProjection(DataSource dataSource) {
        return new JdbcStreamProjection(new JdbcTemplate(dataSource));
    }

    @Bean
    JdbcStreamAudit streamAudit(DataSource dataSource,
                                @Value("${seatmap.service-version:dev}") String version) {
        return new JdbcStreamAudit(new JdbcTemplate(dataSource), version);
    }

    @Bean
    EligibilityEventConsumer eligibilityEventConsumer(EventJsonParser parser, ResourceCatalog catalog) {
        return new EligibilityEventConsumer(parser, catalog);
    }

    @Bean
    SeatStreamService seatStreamService(ResourceEligibilityClient resource, RedisPageMappings pages,
                                        ResourceCatalog catalog,
                                        JdbcStreamProjection projection, JdbcStreamAudit audit, Clock clock,
                                        @Value("${seatmap.stream.recheck:PT2S}") String recheck) {
        return new SeatStreamService(resource, pages, projection, audit, clock, Duration.parse(recheck), catalog::eligibilityRevision);
    }

    @Bean(destroyMethod = "close")
    ScheduledExecutorService seatStreamScheduler() {
        return Executors.newScheduledThreadPool(2, runnable -> {
            Thread thread = new Thread(runnable, "seatmap-stream-tick");
            thread.setDaemon(true);
            return thread;
        });
    }

    @Bean(destroyMethod = "close")
    ExecutorService seatStreamWriters() {
        return Executors.newVirtualThreadPerTaskExecutor();
    }

    @Bean(destroyMethod = "close")
    ExecutorService seatStreamPolls() {
        return Executors.newVirtualThreadPerTaskExecutor();
    }

    @Bean
    SseStreamTransport seatStreamTransport(Clock clock, ScheduledExecutorService seatStreamScheduler,
                                           ExecutorService seatStreamWriters, ExecutorService seatStreamPolls,
                                           @Value("${seatmap.stream.tick:PT0.2S}") String tick,
                                           @Value("${seatmap.stream.queue-capacity:64}") int queueCapacity,
                                           @Value("${seatmap.stream.poll-timeout:PT5S}") String pollTimeout) {
        return new SseStreamTransport(clock, Duration.parse(tick), queueCapacity,
                (task, millis) -> {
                    var future = seatStreamScheduler.scheduleWithFixedDelay(task, 0, millis, TimeUnit.MILLISECONDS);
                    return () -> future.cancel(false);
                }, seatStreamWriters, seatStreamPolls, Duration.parse(pollTimeout));
    }

    @Bean
    EventJsonParser eventJsonParser() {
        return new EventJsonParser();
    }

    @Bean
    JdbcProjectionEventStore projectionEventStore(DataSource dataSource, JdbcLayoutProjection projection) {
        var jdbc = new JdbcTemplate(dataSource);
        var tx = new TransactionTemplate(new JdbcTransactionManager(dataSource));
        return new JdbcProjectionEventStore(jdbc, tx, projection);
    }

    @Bean
    ProjectionSyncService projectionSyncService(ResourceCatalog catalog, JdbcProjectionEventStore store,
                                                ObjectProvider<ProjectionSyncService.LatestStateSource> latest,
                                                ObjectProvider<ProjectionSyncService.RestrictionSource> restrictions) {
        return new ProjectionSyncService((roomId, version, traceId) -> catalog.fetch(roomId, version, traceId),
                store, catalog::invalidate, latest.getIfAvailable(), restrictions.getIfAvailable());
    }

    @Bean
    SeatMapEventConsumer seatMapEventConsumer(EventJsonParser parser, ProjectionSyncService sync) {
        return new SeatMapEventConsumer(parser, sync);
    }
}
