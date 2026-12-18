package cn.edu.cumt.seatmap;

import cn.edu.cumt.seatmap.api.DetailController;
import cn.edu.cumt.seatmap.api.DetailErrorAdvice;
import cn.edu.cumt.seatmap.application.DetailSnapshotReader;
import cn.edu.cumt.seatmap.application.SeatMapQuery;
import cn.edu.cumt.seatmap.infrastructure.JdbcAccessAudit;
import cn.edu.cumt.seatmap.infrastructure.JdbcLayoutProjection;
import cn.edu.cumt.seatmap.infrastructure.RedisPageMappings;
import cn.edu.cumt.seatmap.infrastructure.ResourceCatalog;
import cn.edu.cumt.seatmap.infrastructure.ResourceEligibilityClient;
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

/** 认证层提供 IdentityResolver 与使用 SERVICE_D 的 ResourceEligibilityClient。 */
@Configuration(proxyBeanMethods = false)
@Import({DetailController.class, DetailErrorAdvice.class})
public class SeatMapConfiguration {
    @Bean
    RedisPageMappings seatMapPages(StringRedisTemplate redis,
                                   @Value("${seatmap.page-ttl:PT10M}") String ttl) {
        return new RedisPageMappings(redis, Duration.parse(ttl));
    }

    @Bean
    SeatMapQuery seatMapQuery(DataSource dataSource, RedisPageMappings pages, ResourceEligibilityClient resource,
                              Clock clock, @Value("${seatmap.layout-recheck:PT2S}") String recheck,
                              @Value("${seatmap.service-version:dev}") String version) {
        var jdbc = new JdbcTemplate(dataSource);
        var tx = new TransactionTemplate(new JdbcTransactionManager(dataSource));
        var reader = new DetailSnapshotReader(new ResourceCatalog(resource, Duration.parse(recheck)),
                new JdbcLayoutProjection(jdbc, tx), pages, clock);
        return new SeatMapQuery(resource, reader, new JdbcAccessAudit(jdbc, version), clock);
    }
}
