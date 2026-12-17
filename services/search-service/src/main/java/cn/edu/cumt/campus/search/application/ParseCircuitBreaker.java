package cn.edu.cumt.campus.search.application;

import java.util.function.LongSupplier;

/**
 * 语义解析器熔断器（FR-C-009 / TASK-71319794）：
 * 连续超时或不可用达到阈值后在冷却窗口内快速失败，避免每个请求都等待 3 秒硬超时；
 * 冷却结束后只放行一个半开探测请求，成功即关闭熔断，失败则重新打开。
 *
 * <p>并发与代次隔离：每次打开/关闭熔断都会推进 {@code generation}，每次放行返回携带代次的
 * {@link Permit}；在途旧请求（熔断打开前放行）的成功/超时/异常回调因代次不匹配被忽略，
 * 既不会提前关闭熔断，也不会延长当前冷却窗口。普通解析异常不触发熔断，但半开探测期间
 * 普通异常视为探测失败并重新打开冷却窗口；所有已放行调用都必须以任一回调归还 Permit，
 * 保证半开探测槽位不泄漏。仅进程内状态（单实例），不改变契约与上游接口；所有操作线程安全。</p>
 */
final class ParseCircuitBreaker {

    enum Decision {
        ALLOW,
        REJECT_TIMEOUT,
        REJECT_UNAVAILABLE
    }

    /** 放行凭证：携带放行时的熔断器代次与是否为半开探测。 */
    record Permit(long generation, boolean probe) {
    }

    record Admission(Decision decision, Permit permit) {
        boolean allowed() {
            return decision == Decision.ALLOW;
        }
    }

    private final int failureThreshold;
    private final long openMillis;
    private final LongSupplier nowMillis;
    private int consecutiveFailures;
    private long openUntilMillis;
    private boolean lastFailureTimeout;
    private boolean probeInFlight;
    private long generation;

    ParseCircuitBreaker(int failureThreshold, long openMillis) {
        this(failureThreshold, openMillis, System::currentTimeMillis);
    }

    ParseCircuitBreaker(int failureThreshold, long openMillis, LongSupplier nowMillis) {
        this.failureThreshold = Math.max(0, failureThreshold);
        this.openMillis = Math.max(0L, openMillis);
        this.nowMillis = nowMillis == null ? System::currentTimeMillis : nowMillis;
    }

    synchronized Admission acquire() {
        if (openUntilMillis <= 0L) {
            return new Admission(Decision.ALLOW, new Permit(generation, false));
        }
        long now = nowMillis.getAsLong();
        if (now < openUntilMillis || probeInFlight) {
            Decision decision = lastFailureTimeout ? Decision.REJECT_TIMEOUT : Decision.REJECT_UNAVAILABLE;
            return new Admission(decision, null);
        }
        probeInFlight = true;
        return new Admission(Decision.ALLOW, new Permit(generation, true));
    }

    synchronized void onSuccess(Permit permit) {
        if (permit == null || permit.generation() != generation) {
            // 熔断打开/关闭前放行的旧请求成功不得清零当前熔断状态。
            return;
        }
        consecutiveFailures = 0;
        openUntilMillis = 0L;
        lastFailureTimeout = false;
        probeInFlight = false;
        if (permit.probe()) {
            // 半开探测成功关闭熔断，推进代次使旧在途回调继续失效。
            generation++;
        }
    }

    synchronized void onTimeout(Permit permit) {
        recordFailure(permit, true);
    }

    synchronized void onUnavailable(Permit permit) {
        recordFailure(permit, false);
    }

    /**
     * 普通解析异常或调用无法正常进入解析执行（如线程池拒绝提交）：
     * 释放半开探测槽位，但不得错误关闭已打开的熔断。半开探测遇到普通异常视为探测失败并重新打开冷却；
     * 熔断关闭期间的普通异常不触发熔断也不改变连续失败计数。
     */
    synchronized void onOtherFailure(Permit permit) {
        if (permit == null || permit.generation() != generation) {
            return;
        }
        if (permit.probe()) {
            probeInFlight = false;
            consecutiveFailures = Math.max(consecutiveFailures, Math.max(1, failureThreshold));
            openUntilMillis = nowMillis.getAsLong() + Math.max(1L, openMillis);
            generation++;
        }
    }

    private void recordFailure(Permit permit, boolean timeout) {
        if (permit == null || permit.generation() != generation) {
            // 旧代次在途超时/不可用不得延长当前冷却窗口或改变熔断状态。
            return;
        }
        boolean wasProbe = permit.probe();
        probeInFlight = false;
        lastFailureTimeout = timeout;
        if (failureThreshold <= 0 || openMillis <= 0L) {
            openUntilMillis = 0L;
            return;
        }
        if (wasProbe) {
            // 半开探测失败：立即重新打开新的冷却窗口并推进代次。
            consecutiveFailures = Math.max(consecutiveFailures, failureThreshold);
            openUntilMillis = nowMillis.getAsLong() + openMillis;
            generation++;
            return;
        }
        consecutiveFailures++;
        if (consecutiveFailures >= failureThreshold) {
            openUntilMillis = nowMillis.getAsLong() + openMillis;
            generation++;
        }
    }
}