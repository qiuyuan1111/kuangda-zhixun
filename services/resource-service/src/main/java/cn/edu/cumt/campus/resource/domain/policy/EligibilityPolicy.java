package cn.edu.cumt.campus.resource.domain.policy;

import cn.edu.cumt.campus.resource.domain.exception.BizException;
import cn.edu.cumt.campus.resource.domain.exception.ErrorCode;

import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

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

    /** disablePolicy.priorityOrder 支持的冻结优先级令牌（与迁移默认值一致） */
    public static final String PRIORITY_BUILDING_DISABLED = "BUILDING_DISABLED";
    public static final String PRIORITY_ROOM_DISABLED = "ROOM_DISABLED";
    public static final String PRIORITY_TEMP_CLOSED = "TEMP_CLOSED";
    public static final String PRIORITY_SOURCE_UNAVAILABLE = "SOURCE_UNAVAILABLE";
    public static final String PRIORITY_NO_OR_EXPIRED_NOTICE = "NO_OR_EXPIRED_NOTICE";
    public static final String PRIORITY_NOT_LISTED = "NOT_LISTED";
    public static final List<String> DEFAULT_PRIORITY_ORDER = List.of(
            PRIORITY_BUILDING_DISABLED,
            PRIORITY_ROOM_DISABLED,
            PRIORITY_TEMP_CLOSED,
            PRIORITY_SOURCE_UNAVAILABLE,
            PRIORITY_NO_OR_EXPIRED_NOTICE,
            PRIORITY_NOT_LISTED
    );
    private static final Set<String> KNOWN_PRIORITIES = Set.copyOf(DEFAULT_PRIORITY_ORDER);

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
        return evaluate(buildingEnabled, roomEnabled, roomTemporarilyClosed, scopeSourceStatus,
                activeNoticeVersion, activeIsZeroEmpty, activeValidFrom, activeValidTo,
                listedAvailable, now, null);
    }

    /**
     * 按 disablePolicy.priorityOrder 执行二态资格判定；未配置或配置不完整时按冻结默认顺序补齐。
     * 注：reEvaluateOnRestore 在本服务中恒等价生效——资格每次查询均按当前楼栋/教室/公告实时重算，不缓存停用覆盖。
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
                                    Instant now,
                                    List<String> priorityOrder) {
        boolean hasActiveNotice = activeNoticeVersion != null && !activeNoticeVersion.isBlank();
        boolean notYetEffective = hasActiveNotice && activeValidFrom != null && now.isBefore(activeValidFrom);
        boolean isExpired = hasActiveNotice && (activeValidTo == null || now.isAfter(activeValidTo));
        boolean sourceUnavailable = REASON_SOURCE_UNAVAILABLE.equals(scopeSourceStatus)
                && (!hasActiveNotice || isExpired || notYetEffective);

        for (String token : normalizePriorityOrder(priorityOrder)) {
            switch (token) {
                case PRIORITY_BUILDING_DISABLED -> {
                    if (!buildingEnabled) {
                        return Decision.unavailable(REASON_DISABLED,
                                activeNoticeVersion, activeValidFrom, activeValidTo);
                    }
                }
                case PRIORITY_ROOM_DISABLED -> {
                    if (!roomEnabled) {
                        return Decision.unavailable(REASON_DISABLED,
                                activeNoticeVersion, activeValidFrom, activeValidTo);
                    }
                }
                case PRIORITY_TEMP_CLOSED -> {
                    if (roomTemporarilyClosed) {
                        return Decision.unavailable(REASON_CLOSED, activeNoticeVersion, activeValidFrom, activeValidTo);
                    }
                }
                case PRIORITY_SOURCE_UNAVAILABLE -> {
                    if (sourceUnavailable) {
                        return Decision.unavailable(REASON_SOURCE_UNAVAILABLE, activeNoticeVersion,
                                activeValidFrom, activeValidTo);
                    }
                }
                case PRIORITY_NO_OR_EXPIRED_NOTICE -> {
                    if (!hasActiveNotice) {
                        return Decision.unavailable(REASON_NO_NOTICE, null, activeValidFrom, activeValidTo);
                    }
                    if (notYetEffective) {
                        return Decision.unavailable(REASON_NO_NOTICE, activeNoticeVersion,
                                activeValidFrom, activeValidTo);
                    }
                    if (isExpired) {
                        return Decision.unavailable(REASON_EXPIRED, activeNoticeVersion,
                                activeValidFrom, activeValidTo);
                    }
                }
                case PRIORITY_NOT_LISTED -> {
                    if (activeIsZeroEmpty || !listedAvailable) {
                        return Decision.unavailable(REASON_NOT_LISTED, activeNoticeVersion,
                                activeValidFrom, activeValidTo);
                    }
                }
                default -> {
                    // normalizePriorityOrder 已过滤未知令牌
                }
            }
        }
        return Decision.available(activeNoticeVersion, activeValidFrom, activeValidTo);
    }

    public static List<String> normalizePriorityOrder(List<String> priorityOrder) {
        LinkedHashSet<String> ordered = new LinkedHashSet<>();
        if (priorityOrder != null) {
            for (String token : priorityOrder) {
                if (token == null) {
                    continue;
                }
                String normalized = token.trim().toUpperCase(Locale.ROOT);
                if (KNOWN_PRIORITIES.contains(normalized)) {
                    ordered.add(normalized);
                }
            }
        }
        ordered.addAll(DEFAULT_PRIORITY_ORDER);
        return new ArrayList<>(ordered);
    }
}
