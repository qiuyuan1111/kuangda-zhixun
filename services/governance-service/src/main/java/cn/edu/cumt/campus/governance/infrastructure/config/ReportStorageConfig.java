package cn.edu.cumt.campus.governance.infrastructure.config;

import cn.edu.cumt.campus.governance.domain.port.ReportFileStorage;
import cn.edu.cumt.campus.governance.infrastructure.storage.LocalReportFileStorage;
import cn.edu.cumt.campus.governance.infrastructure.storage.ObsReportFileStorage;
import com.obs.services.ObsClient;
import com.obs.services.ObsConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * 报告存储条件装配（本地私有目录或 OBS 私有桶）。
 */
@Configuration
public class ReportStorageConfig {

    /**
     * 条件装配本地私有目录报告存储。
     *
     * @param properties 入参 {@code properties}
     * @return 处理结果或查询结果
     */
    @Bean
    @ConditionalOnProperty(
            prefix = "campus.governance.report",
            name = "storage-type",
            havingValue = "local",
            matchIfMissing = true
    )
    public ReportFileStorage localReportFileStorage(GovernanceProperties properties) {
        return new LocalReportFileStorage(properties.getReport().getStorageDir());
    }

    /**
     * 创建 OBS 客户端（使用私有桶配置）。
     *
     * @param properties 入参 {@code properties}
     * @return 处理结果或查询结果
     */
    @Bean(destroyMethod = "close")
    @ConditionalOnProperty(prefix = "campus.governance.report", name = "storage-type", havingValue = "obs")
    public ObsClient obsClient(GovernanceProperties properties) {
        GovernanceProperties.Report report = properties.getReport();
        requireConfigured(report.getObsEndpoint(), "campus.governance.report.obs-endpoint");
        requireConfigured(report.getObsBucket(), "campus.governance.report.obs-bucket");
        requireConfigured(report.getObsAccessKey(), "campus.governance.report.obs-access-key");
        requireConfigured(report.getObsSecretKey(), "campus.governance.report.obs-secret-key");
        ObsConfiguration configuration = new ObsConfiguration();
        configuration.setEndPoint(report.getObsEndpoint());
        configuration.setConnectionTimeout((int) report.getObsConnectionTimeoutMs());
        configuration.setSocketTimeout((int) report.getObsSocketTimeoutMs());
        return new ObsClient(report.getObsAccessKey(), report.getObsSecretKey(), configuration);
    }

    /**
     * 条件装配 OBS 私有桶报告存储。
     *
     * @param obsClient 入参 {@code obsClient}
     * @param properties 入参 {@code properties}
     * @return 处理结果或查询结果
     */
    @Bean
    @ConditionalOnProperty(prefix = "campus.governance.report", name = "storage-type", havingValue = "obs")
    public ReportFileStorage obsReportFileStorage(ObsClient obsClient, GovernanceProperties properties) {
        return new ObsReportFileStorage(obsClient, properties.getReport().getObsBucket());
    }

    private static void requireConfigured(String value, String name) {
        if (value == null || value.isBlank()) {
            throw new IllegalStateException("missing required configuration: " + name);
        }
    }
}
