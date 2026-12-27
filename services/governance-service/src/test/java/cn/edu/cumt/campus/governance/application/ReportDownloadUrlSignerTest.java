package cn.edu.cumt.campus.governance.application;

import cn.edu.cumt.campus.governance.infrastructure.config.GovernanceProperties;
import cn.edu.cumt.campus.governance.support.MutableClock;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.net.URI;
import java.time.Duration;
import java.time.Instant;
import java.util.Arrays;
import java.util.Map;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * ReportDownloadUrlSignerTest 自动化测试类。
 */
@DisplayName("报告短期下载链接 HMAC 签名、过期与篡改校验单元测试")
class ReportDownloadUrlSignerTest {

    private static Map<String, String> query(URI uri) {
        return Arrays.stream(uri.getRawQuery().split("&"))
                .map(part -> part.split("=", 2))
                .collect(Collectors.toMap(pair -> pair[0], pair -> pair[1]));
    }

    private static ReportDownloadUrlSigner signer(MutableClock clock) {
        GovernanceProperties properties = new GovernanceProperties();
        properties.getReport().setDownloadSecret("unit-test-report-download-secret");
        properties.getReport().setDownloadTtl(Duration.ofSeconds(60));
        properties.getReport().setDownloadBaseUrl("https://campus.example.test/");
        return new ReportDownloadUrlSigner(properties, clock);
    }

    @Test
    @DisplayName("生成链接包含评估基准地址、过期时间与签名，有效期内且身份匹配才可通过")
    void signsAndVerifiesWithinTtl() {
        Instant start = Instant.parse("2026-12-16T10:00:00Z");
        MutableClock clock = new MutableClock(start);
        ReportDownloadUrlSigner signer = signer(clock);
        String url = signer.createSignedUrl("RPT-20261216-ABCDEF0123456789", "gov-admin-001");
        assertTrue(url.startsWith("https://campus.example.test/api/v1/governance/reports/"
                + "RPT-20261216-ABCDEF0123456789/download?"));
        URI uri = URI.create(url);
        Map<String, String> params = query(uri);
        long expires = Long.parseLong(params.get("expires"));
        String signature = params.get("signature");
        assertTrue(signature.matches("^[0-9a-f]{64}$"));
        assertTrue(expires >= start.plusSeconds(59).getEpochSecond());
        assertTrue(expires <= start.plusSeconds(61).getEpochSecond());
        assertTrue(signer.verify("RPT-20261216-ABCDEF0123456789", "gov-admin-001", expires, signature));
        assertFalse(signer.verify("RPT-20261216-ABCDEF0123456789", "gov-admin-002", expires, signature));
        assertFalse(signer.verify("RPT-20261216-0000000000000000", "gov-admin-001", expires, signature));
        assertFalse(signer.verify("RPT-20261216-ABCDEF0123456789", "gov-admin-001", expires,
                signature.substring(0, 63) + (signature.endsWith("0") ? "1" : "0")));
        assertFalse(signer.verify("RPT-20261216-ABCDEF0123456789", "gov-admin-001", expires, ""));
    }

    @Test
    @DisplayName("过期、未来超窗与非法时间参数均拒绝")
    void rejectsExpiredAndOutOfWindow() {
        Instant start = Instant.parse("2026-12-16T10:00:00Z");
        MutableClock clock = new MutableClock(start);
        ReportDownloadUrlSigner signer = signer(clock);
        URI uri = URI.create(signer.createSignedUrl("RPT-20261216-ABCDEF0123456789", "gov-admin-001"));
        Map<String, String> params = query(uri);
        long expires = Long.parseLong(params.get("expires"));
        String signature = params.get("signature");
        assertTrue(signer.verify("RPT-20261216-ABCDEF0123456789", "gov-admin-001", expires, signature));
        clock.advance(Duration.ofSeconds(61));
        assertFalse(signer.verify("RPT-20261216-ABCDEF0123456789", "gov-admin-001", expires, signature));
        assertFalse(signer.verify("RPT-20261216-ABCDEF0123456789", "gov-admin-001", 0L, signature));
        assertFalse(signer.verify("RPT-20261216-ABCDEF0123456789", "gov-admin-001",
                start.plusSeconds(3600).getEpochSecond(), signature));
    }
}
