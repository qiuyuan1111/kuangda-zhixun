package cn.edu.cumt.seatmap.application;

import cn.edu.cumt.seatmap.application.SeatMapQuery.Caller;
import cn.edu.cumt.seatmap.application.SeatMapQuery.EligibilityPort;
import cn.edu.cumt.seatmap.domain.RoomEligibility;
import cn.edu.cumt.seatmap.domain.RoomSlot;
import cn.edu.cumt.seatmap.domain.SeatObservation;
import org.springframework.dao.DataAccessException;
import org.springframework.transaction.TransactionException;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.HexFormat;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

/** D-API-05：复核学生页面、A 资格与当前布局后签发 AEAD 反馈上下文，不泄露内部位置。 */
public final class FeedbackContextService {
    public static final String OPERATION = "POST:feedback-contexts";
    public static final Duration CONTEXT_TTL = Duration.ofMinutes(10);
    private static final long MAX_LAYOUT_VERSION = 0xffff_ffffL;
    private static final int MAX_CONTEXT_LENGTH = 4096;
    private static final Set<String> SOURCES = Set.of("SIMULATED", "REPLAY", "LIVE");

    public sealed interface Result permits Denial, Issued {}

    public enum Denial implements Result {
        UNAUTHENTICATED(40101), FORBIDDEN(40301), ROOM_UNAVAILABLE(40302), LAYOUT_NOT_FOUND(40401),
        PAGE_CONFLICT(40901), LAYOUT_CONFLICT(40901), IDEMPOTENCY_CONFLICT(40901),
        DEPENDENCY_UNAVAILABLE(50301);

        public final int code;

        Denial(int code) {
            this.code = code;
        }
    }

    public record Issued(String ctx, OffsetDateTime expiresAt) implements Result {
        public Issued {
            if (ctx == null || ctx.isBlank() || ctx.codePointCount(0, ctx.length()) > MAX_CONTEXT_LENGTH
                    || expiresAt == null) {
                throw new IllegalArgumentException("反馈上下文无效");
            }
            expiresAt = expiresAt.withOffsetSameInstant(ZoneOffset.UTC);
        }
    }

    public record PageBinding(LocalDate date, String slot, String noticeVersion, String ruleVersion,
                              long layoutVersion, String posId) {
        public PageBinding {
            if (date == null || !text(slot, 16) || !text(noticeVersion, 36) || !text(ruleVersion, 24)
                    || layoutVersion < 1 || layoutVersion > MAX_LAYOUT_VERSION || !text(posId, 64)) {
                throw new IllegalArgumentException("页面绑定无效");
            }
        }
    }

    public interface Pages {
        Optional<PageBinding> bind(Caller caller, String roomId, String pageId, String seatKey, long layoutVersion);
    }

    public sealed interface LayoutLookup permits LayoutMissing, VersionConflict, PositionMissing, SeatFound {}

    public record LayoutMissing() implements LayoutLookup {}

    public record VersionConflict(long currentVersion) implements LayoutLookup {}

    public record PositionMissing() implements LayoutLookup {}

    public record SeatFound(SeatObservation observation) implements LayoutLookup {}

    public record IssueRecord(String jti, String userId, String roomId, long layoutVersion, String posId,
                              String pageId, Instant observedAt, String source, Instant issuedAt, Instant expiresAt) {
        public IssueRecord {
            if (!text(jti, 36) || !text(userId, 64) || !text(roomId, 64)
                    || layoutVersion < 1 || layoutVersion > MAX_LAYOUT_VERSION || !text(posId, 64)
                    || !text(pageId, 64) || issuedAt == null || expiresAt == null || !expiresAt.isAfter(issuedAt)) {
                throw new IllegalArgumentException("签发审计记录无效");
            }
            if ((observedAt == null) != (source == null) || (source != null && !SOURCES.contains(source))) {
                throw new IllegalArgumentException("观测记录无效");
            }
        }
    }

    public enum IssueWriteResult { STORED, LAYOUT_MISSING, LAYOUT_CONFLICT }

    public interface Store {
        LayoutLookup readSeat(String roomId, long layoutVersion, String posId);

        IssueWriteResult recordIssue(IssueRecord issue);
    }

    public record Claims(String jti, String userId, String roomId, String posId, long layoutVersion,
                         Instant observedAt, String source, LocalDate date, String slot,
                         Instant issuedAt, Instant expiresAt) {
        public Claims {
            if (!text(jti, 128) || !text(userId, 64) || !text(roomId, 64) || !text(posId, 64)
                    || layoutVersion < 1 || layoutVersion > MAX_LAYOUT_VERSION
                    || date == null || !text(slot, 16) || issuedAt == null || expiresAt == null
                    || !expiresAt.isAfter(issuedAt) || expiresAt.isAfter(issuedAt.plus(CONTEXT_TTL))) {
                throw new IllegalArgumentException("反馈上下文载荷无效");
            }
            if ((observedAt == null) != (source == null) || (source != null && !SOURCES.contains(source))) {
                throw new IllegalArgumentException("观测载荷无效");
            }
        }
    }

    public interface Signer {
        String sign(Claims claims);
    }

    public interface Idempotency {
        Reservation reserve(String userId, String key, String requestHash);

        boolean complete(String userId, String key, String requestHash, String token, Stored stored);

        void release(String userId, String key, String requestHash, String token);
    }

    public sealed interface Reservation permits Acquired, Replay, Conflict {}

    public record Acquired(String token) implements Reservation {
        public Acquired {
            if (!text(token, 128)) {
                throw new IllegalArgumentException("幂等令牌无效");
            }
        }
    }

    public record Replay(Stored stored) implements Reservation {
        public Replay {
            if (stored == null) {
                throw new IllegalArgumentException("幂等结果无效");
            }
        }
    }

    public record Conflict() implements Reservation {}

    public record Stored(String requestHash, String ctx, Instant expiresAt, long layoutVersion) {
        public Stored {
            if (!text(requestHash, 128) || ctx == null || ctx.isBlank()
                    || ctx.codePointCount(0, ctx.length()) > MAX_CONTEXT_LENGTH || expiresAt == null
                    || layoutVersion < 1 || layoutVersion > MAX_LAYOUT_VERSION) {
                throw new IllegalArgumentException("幂等结果无效");
            }
        }
    }

    public interface Audit {
        void record(UUID traceId, Caller caller, String roomId, Long layoutVersion, Denial denial,
                    boolean idempotentReplay, Instant occurredAt);
    }

    private final EligibilityPort eligibility;
    private final Pages pages;
    private final Store store;
    private final Signer signer;
    private final Idempotency idempotency;
    private final Audit audit;
    private final Clock clock;

    public FeedbackContextService(EligibilityPort eligibility, Pages pages, Store store, Signer signer,
                                  Idempotency idempotency, Audit audit, Clock clock) {
        this.eligibility = eligibility;
        this.pages = pages;
        this.store = store;
        this.signer = signer;
        this.idempotency = idempotency;
        this.audit = audit;
        this.clock = clock;
    }

    public Result issue(Caller caller, String roomId, String pageId, String idempotencyKey,
                        String seatKey, long layoutVersion, UUID traceId) {
        if (!identified(caller)) {
            return deny(traceId, null, roomId, null, Denial.UNAUTHENTICATED, false, clock.instant());
        }
        if (!"STUDENT".equals(caller.role()) || !caller.roomAllowed()) {
            return deny(traceId, caller, roomId, null, Denial.FORBIDDEN, false, clock.instant());
        }
        String requestHash = requestHash(roomId, pageId, seatKey, layoutVersion);
        final Reservation reservation;
        try {
            reservation = idempotency.reserve(caller.operatorRef(), idempotencyKey, requestHash);
        } catch (DataAccessException | TransactionException unavailable) {
            return deny(traceId, caller, roomId, layoutVersion, Denial.DEPENDENCY_UNAVAILABLE, false,
                    clock.instant());
        }
        if (reservation instanceof Replay replay) {
            Stored stored = replay.stored();
            if (!requestHash.equals(stored.requestHash())) {
                return deny(traceId, caller, roomId, layoutVersion, Denial.IDEMPOTENCY_CONFLICT, false,
                        clock.instant());
            }
            if (audit != null) {
                audit.record(traceId, caller, roomId, stored.layoutVersion(), null, true, clock.instant());
            }
            return new Issued(stored.ctx(), stored.expiresAt().atOffset(ZoneOffset.UTC));
        }
        if (!(reservation instanceof Acquired acquired)) {
            return deny(traceId, caller, roomId, layoutVersion, Denial.IDEMPOTENCY_CONFLICT, false,
                    clock.instant());
        }
        String token = acquired.token();
        boolean completed = false;
        try {
            final PageBinding binding;
            try {
                Optional<PageBinding> resolved = pages.bind(caller, roomId, pageId, seatKey, layoutVersion);
                if (resolved.isEmpty()) {
                    return deny(traceId, caller, roomId, layoutVersion, Denial.PAGE_CONFLICT, false,
                            clock.instant());
                }
                binding = resolved.get();
            } catch (DataAccessException | TransactionException unavailable) {
                return deny(traceId, caller, roomId, layoutVersion, Denial.DEPENDENCY_UNAVAILABLE, false,
                        clock.instant());
            }
            if (binding.layoutVersion() != layoutVersion || !text(pageId, 64)) {
                return deny(traceId, caller, roomId, layoutVersion, Denial.PAGE_CONFLICT, false, clock.instant());
            }
            RoomSlot requested = new RoomSlot(roomId, binding.date(), binding.slot());
            final Optional<RoomEligibility> decision;
            try {
                decision = eligibility.lookup(requested, traceId);
            } catch (DataAccessException | TransactionException unavailable) {
                return deny(traceId, caller, roomId, layoutVersion, Denial.DEPENDENCY_UNAVAILABLE, false,
                        clock.instant());
            }
            Instant now = clock.instant();
            if (decision == null || decision.isEmpty() || !decision.get().permits(requested, now)) {
                return deny(traceId, caller, roomId, layoutVersion, Denial.ROOM_UNAVAILABLE, false, now);
            }
            RoomEligibility eligible = decision.get();
            if (!Objects.equals(eligible.noticeVersion(), binding.noticeVersion())
                    || !Objects.equals(eligible.ruleVersion(), binding.ruleVersion())) {
                return deny(traceId, caller, roomId, layoutVersion, Denial.PAGE_CONFLICT, false, now);
            }
            final LayoutLookup lookup;
            try {
                lookup = store.readSeat(roomId, layoutVersion, binding.posId());
            } catch (DataAccessException | TransactionException unavailable) {
                return deny(traceId, caller, roomId, layoutVersion, Denial.DEPENDENCY_UNAVAILABLE, false,
                        clock.instant());
            }
            if (lookup == null) {
                return deny(traceId, caller, roomId, layoutVersion, Denial.DEPENDENCY_UNAVAILABLE, false,
                        clock.instant());
            }
            Instant observedAt = null;
            String source = null;
            if (lookup instanceof LayoutMissing) {
                return deny(traceId, caller, roomId, layoutVersion, Denial.LAYOUT_NOT_FOUND, false, now);
            } else if (lookup instanceof VersionConflict || lookup instanceof PositionMissing) {
                return deny(traceId, caller, roomId, layoutVersion, Denial.LAYOUT_CONFLICT, false, now);
            } else if (lookup instanceof SeatFound found) {
                SeatObservation observation = found.observation();
                if (observation != null
                        && observation.visibleState(eligible, now) != SeatObservation.State.UNCONFIRMED
                        && observation.lastValid() != null && allowedSource(observation.source())) {
                    Instant candidate = observation.lastValid().truncatedTo(ChronoUnit.MILLIS);
                    if (!candidate.isAfter(now)) {
                        observedAt = candidate;
                        source = observation.source();
                    }
                }
            }
            Instant issuedAt = now.truncatedTo(ChronoUnit.SECONDS);
            Instant expiresAt = issuedAt.plus(CONTEXT_TTL);
            String jti = UUID.randomUUID().toString();
            Claims claims = new Claims(jti, caller.operatorRef(), roomId, binding.posId(), layoutVersion,
                    observedAt, source, eligible.date(), eligible.slot(), issuedAt, expiresAt);
            String ctx = signer.sign(claims);
            IssueRecord issue = new IssueRecord(jti, caller.operatorRef(), roomId, layoutVersion,
                    binding.posId(), pageId, observedAt, source, issuedAt, expiresAt);
            final IssueWriteResult writeResult;
            try {
                writeResult = store.recordIssue(issue);
            } catch (DataAccessException | TransactionException unavailable) {
                return deny(traceId, caller, roomId, layoutVersion, Denial.DEPENDENCY_UNAVAILABLE, false,
                        clock.instant());
            }
            if (writeResult == IssueWriteResult.LAYOUT_MISSING) {
                return deny(traceId, caller, roomId, layoutVersion, Denial.LAYOUT_NOT_FOUND, false, now);
            }
            if (writeResult != IssueWriteResult.STORED) {
                return deny(traceId, caller, roomId, layoutVersion, Denial.LAYOUT_CONFLICT, false, now);
            }
            Stored stored = new Stored(requestHash, ctx, expiresAt, layoutVersion);
            try {
                if (!idempotency.complete(caller.operatorRef(), idempotencyKey, requestHash, token, stored)) {
                    return deny(traceId, caller, roomId, layoutVersion, Denial.IDEMPOTENCY_CONFLICT, false,
                            clock.instant());
                }
            } catch (DataAccessException | TransactionException unavailable) {
                return deny(traceId, caller, roomId, layoutVersion, Denial.DEPENDENCY_UNAVAILABLE, false,
                        clock.instant());
            }
            completed = true;
            if (audit != null) {
                audit.record(traceId, caller, roomId, layoutVersion, null, false, clock.instant());
            }
            return new Issued(ctx, expiresAt.atOffset(ZoneOffset.UTC));
        } finally {
            if (!completed) {
                try {
                    idempotency.release(caller.operatorRef(), idempotencyKey, requestHash, token);
                } catch (RuntimeException ignored) {
                    // 预留键会按短 TTL 自动失效，不覆盖原始拒绝/失败结果。
                }
            }
        }
    }

    private Denial deny(UUID traceId, Caller caller, String roomId, Long layoutVersion, Denial denial,
                        boolean idempotentReplay, Instant occurredAt) {
        if (audit != null) {
            audit.record(traceId, caller, roomId, layoutVersion, denial, idempotentReplay, occurredAt);
        }
        return denial;
    }

    private static boolean identified(Caller caller) {
        return caller != null && text(caller.role(), 24) && text(caller.operatorRef(), 64)
                && text(caller.sessionRef(), Integer.MAX_VALUE);
    }

    private static boolean allowedSource(String source) {
        return "SIMULATED".equals(source) || "LIVE".equals(source);
    }

    private static String requestHash(String roomId, String pageId, String seatKey, long layoutVersion) {
        StringBuilder canonical = new StringBuilder(OPERATION);
        canonical.append('\n');
        field(canonical, roomId);
        field(canonical, pageId);
        field(canonical, seatKey);
        canonical.append(layoutVersion);
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256")
                    .digest(canonical.toString().getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest);
        } catch (NoSuchAlgorithmException unavailable) {
            throw new IllegalStateException("SHA-256 不可用");
        }
    }

    private static void field(StringBuilder out, String value) {
        String text = value == null ? "" : value;
        out.append(text.length()).append(':').append(text).append('\n');
    }

    private static boolean text(String value, int max) {
        return value != null && !value.isBlank()
                && value.codePointCount(0, value.length()) <= max;
    }
}
