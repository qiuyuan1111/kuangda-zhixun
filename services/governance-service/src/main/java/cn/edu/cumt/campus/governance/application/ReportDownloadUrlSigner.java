package cn.edu.cumt.campus.governance.application;

import cn.edu.cumt.campus.governance.infrastructure.config.GovernanceProperties;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.time.Clock;
import java.time.Instant;
import java.util.HexFormat;

@Component
public class ReportDownloadUrlSigner {

    private static final Logger log = LoggerFactory.getLogger(ReportDownloadUrlSigner.class);
    private static final String HMAC_ALGORITHM = "HmacSHA256";

    private final byte[] secret;
    private final String baseUrl;
    private final long ttlSeconds;
    private final Clock clock;

    public ReportDownloadUrlSigner(GovernanceProperties properties, Clock clock) {
        GovernanceProperties.Report report = properties.getReport();
        String configured = report.getDownloadSecret();
        if (configured == null || configured.isBlank()) {
            byte[] generated = new byte[32];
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

    public String createSignedUrl(String reportId, String requesterId) {
        long expires = clock.instant().getEpochSecond() + ttlSeconds;
        String signature = sign(reportId, requesterId, expires);
        return baseUrl + "/api/v1/governance/reports/" + reportId
                + "/download?expires=" + expires + "&signature=" + signature;
    }

    public boolean verify(String reportId, String requesterId, long expires, String signature) {
        if (signature == null || signature.isBlank()) {
            return false;
        }
        Instant now = clock.instant();
        long nowEpoch = now.getEpochSecond();
        if (expires < nowEpoch || expires > nowEpoch + ttlSeconds + 60) {
            return false;
        }
        byte[] expected = sign(reportId, requesterId, expires).getBytes(StandardCharsets.US_ASCII);
        byte[] actual = signature.toLowerCase().getBytes(StandardCharsets.US_ASCII);
        return MessageDigest.isEqual(expected, actual);
    }

    private String sign(String reportId, String requesterId, long expires) {
        try {
            Mac mac = Mac.getInstance(HMAC_ALGORITHM);
            mac.init(new SecretKeySpec(secret, HMAC_ALGORITHM));
            String payload = reportId + "\n" + requesterId + "\n" + expires;
            return HexFormat.of().formatHex(mac.doFinal(payload.getBytes(StandardCharsets.UTF_8)));
        } catch (Exception e) {
            throw new IllegalStateException("report download signing failed", e);
        }
    }
}
