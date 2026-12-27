package cn.edu.cumt.campus.governance.infrastructure.context;

import cn.edu.cumt.campus.governance.domain.ApiException;
import cn.edu.cumt.campus.governance.domain.ErrorCode;
import cn.edu.cumt.campus.governance.domain.FeedbackContext;
import cn.edu.cumt.campus.governance.domain.FeedbackSource;
import cn.edu.cumt.campus.governance.infrastructure.config.GovernanceProperties;
import cn.edu.cumt.campus.governance.support.TestFeedbackContexts;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.LinkedHashMap;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

/**
 * AesGcmFeedbackContextDecoderTest 自动化测试类。
 */
class AesGcmFeedbackContextDecoderTest {

    private static final Instant NOW = Instant.parse("2026-12-16T10:00:00Z");

    private static AesGcmFeedbackContextDecoder decoder() {
        GovernanceProperties properties = new GovernanceProperties();
        properties.setContextKey(TestFeedbackContexts.KEY_BASE64);
        return new AesGcmFeedbackContextDecoder(properties, Clock.fixed(NOW, ZoneOffset.UTC));
    }

    private static Map<String, Object> baseClaims() {
        Map<String, Object> claims = new LinkedHashMap<>();
        claims.put("jti", "jti-001");
        claims.put("userId", "stu-001");
        claims.put("roomId", "B2-A302");
        claims.put("posId", "P-B2A302-V1-0101");
        claims.put("layoutVersion", 1);
        claims.put("observedAt", "2026-12-16T09:55:00Z");
        claims.put("source", "LIVE");
        claims.put("date", "2026-12-16");
        claims.put("slot", "S3");
        claims.put("aud", "E");
        claims.put("iat", NOW.getEpochSecond());
        claims.put("exp", NOW.plusSeconds(600).getEpochSecond());
        return claims;
    }

    private static String token(Map<String, Object> claims) {
        return TestFeedbackContexts.encryptClaims(claims);
    }

    private static void assertInvalid(String token) {
        ApiException exception = assertThrows(ApiException.class, () -> decoder().decode(token));
        assertEquals(ErrorCode.BAD_REQUEST, exception.errorCode());
    }

    @Test
    @DisplayName("解密并校验合法上下文令牌")
    void decodesValidContext() {
        FeedbackContext context = decoder().decode(token(baseClaims()));

        assertEquals("stu-001", context.userId());
        assertEquals("B2-A302", context.roomId());
        assertEquals("P-B2A302-V1-0101", context.posId());
        assertEquals(1L, context.layoutVersion());
        assertEquals(Instant.parse("2026-12-16T09:55:00Z"), context.observedAt());
        assertEquals(FeedbackSource.LIVE, context.source());
        assertEquals(LocalDate.of(2026, 12, 16), context.date());
        assertEquals("S3", context.slot());
        assertEquals(NOW, context.issuedAt());
        assertEquals(NOW.plusSeconds(600), context.expiresAt());
    }

    @Test
    @DisplayName("接受 observation/source 为空的上下文")
    void acceptsNullObservationAndSource() {
        Map<String, Object> claims = baseClaims();
        claims.put("observedAt", null);
        claims.put("source", null);

        FeedbackContext context = decoder().decode(token(claims));

        assertNull(context.observedAt());
        assertNull(context.source());
    }

    @Test
    @DisplayName("接受 ISO 时间声明与双节次时段")
    void acceptsIsoDateTimeClaimsAndDoubleSlot() {
        Map<String, Object> claims = baseClaims();
        claims.put("observedAt", "2026-12-16T18:00:00+08:00");
        claims.put("slot", "3-4");
        claims.put("iat", "2026-12-16T10:00:00Z");
        claims.put("exp", "2026-12-16T10:10:00Z");

        FeedbackContext context = decoder().decode(token(claims));

        assertEquals("3-4", context.slot());
        assertEquals(Instant.parse("2026-12-16T10:00:00Z"), context.observedAt());
    }

    @Test
    @DisplayName("拒绝已过期上下文")
    void rejectsExpiredContext() {
        Map<String, Object> claims = baseClaims();
        claims.put("iat", NOW.minusSeconds(600).getEpochSecond());
        claims.put("exp", NOW.getEpochSecond());

        assertInvalid(token(claims));
    }

    @Test
    @DisplayName("拒绝有效期早于当前时间的上下文")
    void rejectsContextExpiringInPast() {
        Map<String, Object> claims = baseClaims();
        claims.put("iat", NOW.minusSeconds(120).getEpochSecond());
        claims.put("exp", NOW.minusSeconds(1).getEpochSecond());

        assertInvalid(token(claims));
    }

    @Test
    @DisplayName("拒绝 audience 非 E 的上下文")
    void rejectsWrongAudience() {
        Map<String, Object> claims = baseClaims();
        claims.put("aud", "D");

        assertInvalid(token(claims));
    }

    @Test
    @DisplayName("拒绝被篡改的密文")
    void rejectsTamperedCiphertext() {
        String valid = token(baseClaims());

        assertInvalid(TestFeedbackContexts.tamperCiphertext(valid));
    }

    @Test
    @DisplayName("拒绝格式错误的令牌")
    void rejectsMalformedTokens() {
        assertInvalid("");
        assertInvalid("abc");
        assertInvalid("v2.a.b");
        assertInvalid("v1.!!!.???");
        assertInvalid("v1.AAAA.AAAA");
    }

    @Test
    @DisplayName("拒绝缺失或非法字段的声明")
    void rejectsMissingOrInvalidFields() {
        Map<String, Object> missingDate = baseClaims();
        missingDate.remove("date");
        assertInvalid(token(missingDate));

        Map<String, Object> missingObservedAt = baseClaims();
        missingObservedAt.remove("observedAt");
        assertInvalid(token(missingObservedAt));

        Map<String, Object> missingSource = baseClaims();
        missingSource.remove("source");
        assertInvalid(token(missingSource));

        Map<String, Object> zeroLayout = baseClaims();
        zeroLayout.put("layoutVersion", 0);
        assertInvalid(token(zeroLayout));

        Map<String, Object> badDate = baseClaims();
        badDate.put("date", "2026-13-40");
        assertInvalid(token(badDate));

        Map<String, Object> badSource = baseClaims();
        badSource.put("source", "UNKNOWN");
        assertInvalid(token(badSource));

        Map<String, Object> wrongType = baseClaims();
        wrongType.put("layoutVersion", "1");
        assertInvalid(token(wrongType));
    }

    @Test
    @DisplayName("拒绝非法时段编码")
    void rejectsInvalidSlots() {
        for (String slot : new String[]{"S13", "S0", "3-3", "4-3", "abc", "1-2-3"}) {
            Map<String, Object> claims = baseClaims();
            claims.put("slot", slot);
            assertInvalid(token(claims));
        }
    }

    @Test
    @DisplayName("拒绝非法有效期时间窗")
    void rejectsInvalidTimeWindow() {
        Map<String, Object> tooLong = baseClaims();
        tooLong.put("exp", NOW.plusSeconds(601).getEpochSecond());
        assertInvalid(token(tooLong));

        Map<String, Object> futureIssuedAt = baseClaims();
        futureIssuedAt.put("iat", NOW.plusSeconds(61).getEpochSecond());
        futureIssuedAt.put("exp", NOW.plusSeconds(600).getEpochSecond());
        assertInvalid(token(futureIssuedAt));

        Map<String, Object> futureObservedAt = baseClaims();
        futureObservedAt.put("observedAt", NOW.plusSeconds(61).toString());
        assertInvalid(token(futureObservedAt));
    }
}
