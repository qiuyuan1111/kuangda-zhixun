package cn.edu.cumt.campus.governance.application;

import cn.edu.cumt.campus.governance.infrastructure.config.GovernanceProperties;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.time.Clock;
import java.time.Instant;
import java.util.HexFormat;
import java.util.Locale;

/**
 * 生成与校验报告短期下载链接的 HMAC-SHA256 签名。
 */
@Component
public class ReportDownloadUrlSigner {

    private static final Logger log = LoggerFactory.getLogger(ReportDownloadUrlSigner.class);
    private static final String HMAC_ALGORITHM = "HmacSHA256";
    private static final int GENERATED_SECRET_BYTES = 32;
    private static final long EXPIRY_CLOCK_SKEW_GRACE_SECONDS = 60L;
    private static final String DOWNLOAD_PATH = "/api/v1/governance/reports/";
    private static final String DOWNLOAD_SUFFIX = "/download";

    private final byte[] secret;
    private final String baseUrl;
    private final long ttlSeconds;
    private final Clock clock;

    /**
     * 创建 {@link ReportDownloadUrlSigner} 实例并注入所需依赖。
     *
     * @param properties 入参 {@code properties}
     * @param clock 入参 {@code clock}
     */
    public ReportDownloadUrlSigner(GovernanceProperties properties, Clock clock) {
        GovernanceProperties.Report report = properties.getReport();
        String configured = report.getDownloadSecret();
        if (configured == null || configured.isBlank()) {
            byte[] generated = new byte[GENERATED_SECRET_BYTES];
            new SecureRandom().nextBytes(generated);
            this.secret = generated;
            log.warn("event=report_download_secret_missing action=generated_ephemeral "
                    + "configure=GOVERNANCE_REPORT_DOWNLOAD_SECRET");
        } else {
            this.secret = configured.getBytes(StandardCharsets.UTF_8);
        }
        String configuredBase = report.getDownloadBaseUrl();
        this.baseUrl = configuredBase == null ? "" : configuredBase.trim().replaceAll("/+$", "");
        this.ttlSeconds = Math.max(1, report.getDownloadTtl().toSeconds());
        this.clock = clock;
    }

    /**
     * 生成带过期时间与 HMAC 签名的报告下载链接。
     *
     * @param reportId 报告编号
     * @param requesterId 报告请求人用户标识
     * @return 处理结果或查询结果
     */
    public String createSignedUrl(String reportId, String requesterId) {
        long expires = clock.instant().getEpochSecond() + ttlSeconds;
        String signature = sign(reportId, requesterId, expires);
        return baseUrl + DOWNLOAD_PATH + reportId + DOWNLOAD_SUFFIX
                + "?expires=" + expires + "&signature=" + signature;
    }

    /**
     * 校验下载签名、有效期与时钟偏差容限。
     *
     * @param reportId 报告编号
     * @param requesterId 报告请求人用户标识
     * @param expires 签名过期时间（Unix 秒）
     * @param signature 下载链接签名值
     * @return 处理结果或查询结果
     */
    public boolean verify(String reportId, String requesterId, long expires, String signature) {
        if (signature == null || signature.isBlank()) {
            return false;
        }
        Instant now = clock.instant();
        long nowEpoch = now.getEpochSecond();
        if (expires < nowEpoch || expires > nowEpoch + ttlSeconds + EXPIRY_CLOCK_SKEW_GRACE_SECONDS) {
            return false;
        }
        byte[] expected = sign(reportId, requesterId, expires).getBytes(StandardCharsets.US_ASCII);
        byte[] actual = signature.toLowerCase(Locale.ROOT).getBytes(StandardCharsets.US_ASCII);
        return MessageDigest.isEqual(expected, actual);
    }

    private String sign(String reportId, String requesterId, long expires) {
        try {
            Mac mac = Mac.getInstance(HMAC_ALGORITHM);
            mac.init(new SecretKeySpec(secret, HMAC_ALGORITHM));
            String payload = reportId + "\n" + requesterId + "\n" + expires;
            return HexFormat.of().formatHex(mac.doFinal(payload.getBytes(StandardCharsets.UTF_8)));
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("report download signing failed", e);
        }
    }
}
