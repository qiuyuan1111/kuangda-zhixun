package cn.edu.cumt.campus.resource.domain.policy;

import cn.edu.cumt.campus.resource.domain.exception.BizException;
import cn.edu.cumt.campus.resource.domain.exception.ErrorCode;

import java.time.Instant;
import java.util.Locale;
import java.util.Map;

/**
 * 教室二态自习开放资格判定领域策略（严格二态 AVAILABLE / UNAVAILABLE，禁止第三态）。
 */
public final class EligibilityPolicy {

    public static final String AVAILABLE = "AVAILABLE";
    public static final String UNAVAILABLE = "UNAVAILABLE";

    public static final String REASON_DISABLED = "DISABLED";
    public static final String REASON_CLOSED = "CLOSED";
    public static final String REASON_SOURCE_UNAVAILABLE = "SOURCE_UNAVAILABLE";
    public static final String REASON_NO_NOTICE = "NO_NOTICE";
    public static final String REASON_EXPIRED = "EXPIRED";
    public static final String REASON_NOT_LISTED = "NOT_LISTED";

    private static final Map<String, String> DEFAULT_SLOT_TO_PERIOD_PAIR = Map.ofEntries(
            Map.entry("S1", "1-2"),
            Map.entry("S2", "1-2"),
            Map.entry("1-2", "1-2"),
            Map.entry("S3", "3-4"),
            Map.entry("S4", "3-4"),
            Map.entry("3-4", "3-4"),
            Map.entry("S5", "5-6"),
            Map.entry("S6", "5-6"),
            Map.entry("5-6", "5-6"),
            Map.entry("S7", "7-8"),
            Map.entry("S8", "7-8"),
            Map.entry("7-8", "7-8"),
            Map.entry("S9", "9-10"),
            Map.entry("S10", "9-10"),
            Map.entry("9-10", "9-10")
    );

    private EligibilityPolicy() {
    }

    public record Decision(
            String eligibility,
            String reason,
            String noticeVersion,
            Instant validFrom,
            Instant validTo
    ) {
        public static Decision available(String noticeVersion, Instant validFrom, Instant validTo) {
            return new Decision(AVAILABLE, null, noticeVersion, validFrom, validTo);
        }

        public static Decision unavailable(String reason, String noticeVersion, Instant validFrom, Instant validTo) {
            return new Decision(UNAVAILABLE, reason, noticeVersion, validFrom, validTo);
        }
    }

    public static String mapSlotToPeriodPair(String rawSlot) {
        return mapSlotToPeriodPair(rawSlot, DEFAULT_SLOT_TO_PERIOD_PAIR);
    }

    public static String mapSlotToPeriodPair(String rawSlot, Map<String, String> customMapping) {
        if (rawSlot == null || rawSlot.isBlank()) {
            throw new BizException(ErrorCode.BAD_REQUEST, "slot 参数不能为空");
        }
        String normalized = rawSlot.trim().toUpperCase(Locale.ROOT);
        if (normalized.length() > 16) {
            throw new BizException(ErrorCode.BAD_REQUEST, "slot 参数长度超过上限（16）");
        }
        Map<String, String> effectiveMap = (customMapping != null && !customMapping.isEmpty())
                ? customMapping : DEFAULT_SLOT_TO_PERIOD_PAIR;
        String mapped = effectiveMap.get(normalized);
        if (mapped == null) {
            throw new BizException(ErrorCode.BAD_REQUEST, "不支持的教学时段编号: " + rawSlot);
        }
        return mapped;
    }

    /**
     * 按冻结优先级执行二态资格判定（含完整 [validFrom, validTo] 有效期区间判定）：
     * DISABLED > CLOSED > SOURCE_UNAVAILABLE（无有效在期公告时）> NO_NOTICE（无公告或尚未生效）> EXPIRED（无截止时间或已过期）> NOT_LISTED > AVAILABLE
     */
    public static Decision evaluate(boolean buildingEnabled,
                                    boolean roomEnabled,
                                    boolean roomTemporarilyClosed,
                                    String scopeSourceStatus,
                                    String activeNoticeVersion,
                                    boolean activeIsZeroEmpty,
                                    Instant activeValidFrom,
                                    Instant activeValidTo,
                                    boolean listedAvailable,
                                    Instant now) {
        boolean hasActiveNotice = activeNoticeVersion != null && !activeNoticeVersion.isBlank();
        boolean notYetEffective = hasActiveNotice && activeValidFrom != null && now.isBefore(activeValidFrom);
        boolean isExpired = hasActiveNotice && (activeValidTo == null || now.isAfter(activeValidTo));

        if (!buildingEnabled || !roomEnabled) {
            return Decision.unavailable(REASON_DISABLED, activeNoticeVersion, activeValidFrom, activeValidTo);
        }
        if (roomTemporarilyClosed) {
            return Decision.unavailable(REASON_CLOSED, activeNoticeVersion, activeValidFrom, activeValidTo);
        }
        if (REASON_SOURCE_UNAVAILABLE.equals(scopeSourceStatus) && (!hasActiveNotice || isExpired || notYetEffective)) {
            return Decision.unavailable(REASON_SOURCE_UNAVAILABLE, activeNoticeVersion, activeValidFrom, activeValidTo);
        }
        if (!hasActiveNotice || notYetEffective) {
            return Decision.unavailable(REASON_NO_NOTICE, hasActiveNotice ? activeNoticeVersion : null,
                    activeValidFrom, activeValidTo);
        }
        if (isExpired) {
            return Decision.unavailable(REASON_EXPIRED, activeNoticeVersion, activeValidFrom, activeValidTo);
        }
        if (activeIsZeroEmpty || !listedAvailable) {
            return Decision.unavailable(REASON_NOT_LISTED, activeNoticeVersion, activeValidFrom, activeValidTo);
        }
        return Decision.available(activeNoticeVersion, activeValidFrom, activeValidTo);
    }
}
