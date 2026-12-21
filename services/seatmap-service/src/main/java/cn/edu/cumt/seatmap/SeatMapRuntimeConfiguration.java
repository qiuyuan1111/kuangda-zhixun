package cn.edu.cumt.seatmap;

import cn.edu.cumt.seatmap.api.DetailController;
import cn.edu.cumt.seatmap.api.ReplayController;
import cn.edu.cumt.seatmap.infrastructure.MonitorHistoryClient;
import cn.edu.cumt.seatmap.infrastructure.MonitorStateClient;
import cn.edu.cumt.seatmap.infrastructure.ResourceEligibilityClient;
import cn.edu.cumt.seatmap.infrastructure.RestrictionSnapshotsClient;
import cn.edu.cumt.seatmap.infrastructure.SeatMapBearerAuthFilter;
import cn.edu.cumt.seatmap.infrastructure.SeatMapDetailIdentityResolver;
import cn.edu.cumt.seatmap.infrastructure.SeatMapReplayIdentityResolver;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.net.URI;
import java.time.Clock;
import java.time.Duration;
import java.util.function.Supplier;

@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties(SeatMapAuthProperties.class)
public class SeatMapRuntimeConfiguration {

    @Bean
    @ConditionalOnMissingBean
    Clock seatMapClock() {
        return Clock.systemUTC();
    }

    @Bean
    @ConditionalOnMissingBean
    ResourceEligibilityClient seatMapResourceEligibilityClient(
            @Value("${seatmap.upstream.resource-base-url:http://127.0.0.1:8081}") String baseUrl,
            @Value("${seatmap.upstream.budget:PT1S}") String budget,
            @Value("${seatmap.service-token:}") String serviceToken) {
        return new ResourceEligibilityClient(URI.create(baseUrl), Duration.parse(budget), serviceToken(serviceToken));
    }

    @Bean
    @ConditionalOnMissingBean
    MonitorStateClient seatMapMonitorStateClient(
            @Value("${seatmap.upstream.monitor-base-url:http://127.0.0.1:8082}") String baseUrl,
            @Value("${seatmap.upstream.budget:PT1S}") String budget,
            @Value("${seatmap.service-token:}") String serviceToken) {
        return new MonitorStateClient(URI.create(baseUrl), Duration.parse(budget), serviceToken(serviceToken));
    }

    @Bean
    @ConditionalOnMissingBean
    MonitorHistoryClient seatMapMonitorHistoryClient(
            @Value("${seatmap.upstream.monitor-base-url:http://127.0.0.1:8082}") String baseUrl,
            @Value("${seatmap.upstream.budget:PT1S}") String budget,
            @Value("${seatmap.service-token:}") String serviceToken) {
        return new MonitorHistoryClient(URI.create(baseUrl), Duration.parse(budget), serviceToken(serviceToken));
    }

    @Bean
    @ConditionalOnMissingBean
    RestrictionSnapshotsClient seatMapRestrictionSnapshotsClient(
            @Value("${seatmap.upstream.governance-base-url:http://127.0.0.1:8085}") String baseUrl,
            @Value("${seatmap.upstream.budget:PT1S}") String budget,
            @Value("${seatmap.service-token:}") String serviceToken) {
        return new RestrictionSnapshotsClient(URI.create(baseUrl), Duration.parse(budget), serviceToken(serviceToken));
    }

    @Bean
    @ConditionalOnMissingBean
    DetailController.IdentityResolver seatMapDetailIdentityResolver() {
        return new SeatMapDetailIdentityResolver();
    }

    @Bean
    @ConditionalOnMissingBean
    ReplayController.IdentityResolver seatMapReplayIdentityResolver() {
        return new SeatMapReplayIdentityResolver();
    }

    @Bean
    SeatMapBearerAuthFilter seatMapBearerAuthFilter(SeatMapAuthProperties properties) {
        return new SeatMapBearerAuthFilter(properties);
    }

    private static Supplier<String> serviceToken(String token) {
        return () -> token;
    }
}
