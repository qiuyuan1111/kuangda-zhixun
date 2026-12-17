package cn.edu.cumt.campus.search.application;

/**
 * 语义解析器熔断器（FR-C-009 / TASK-71319794）：
 * 连续超时或不可用达到阈值后在冷却窗口内快速失败，避免每个请求都等待 3 秒硬超时；
 * 冷却结束后只放行一个半开探测请求，成功即关闭熔断，失败则重新打开。
 * 仅进程内状态（单实例），不改变契约与上游接口；所有操作线程安全。
 */
final class ParseCircuitBreaker {

    enum Decision {
        ALLOW,
        REJECT_TIMEOUT,
        REJECT_UNAVAILABLE
    }

    private final int failureThreshold;
    private final long openMillis;
    private int consecutiveFailures;
    private long openUntilMillis;
    private boolean lastFailureTimeout;
    private boolean probeInFlight;

    ParseCircuitBreaker(int failureThreshold, long openMillis) {
        this.failureThreshold = Math.max(0, failureThreshold);
        this.openMillis = Math.max(0L, openMillis);
    }

    synchronized Decision acquire() {
        if (openUntilMillis <= 0L) {
            return Decision.ALLOW;
        }
        long now = System.currentTimeMillis();
        if (now < openUntilMillis || probeInFlight) {
            return lastFailureTimeout ? Decision.REJECT_TIMEOUT : Decision.REJECT_UNAVAILABLE;
        }
        probeInFlight = true;
        return Decision.ALLOW;
    }

    synchronized void onSuccess() {
        consecutiveFailures = 0;
        openUntilMillis = 0L;
        lastFailureTimeout = false;
        probeInFlight = false;
    }

    synchronized void onTimeout() {
        recordFailure(true);
    }

    synchronized void onUnavailable() {
        recordFailure(false);
    }

    synchronized void onOtherFailure() {
        // 非超时/不可用的解析异常不单独触发熔断，但必须释放半开探测占用，避免永久拒绝。
        probeInFlight = false;
        if (lastFailureTimeout && openUntilMillis > System.currentTimeMillis()) {
            return;
        }
        consecutiveFailures = 0;
        openUntilMillis = 0L;
        lastFailureTimeout = false;
    }

    private void recordFailure(boolean timeout) {
        probeInFlight = false;
        lastFailureTimeout = timeout;
        if (failureThreshold == 0 || openMillis == 0L) {
            openUntilMillis = 0L;
            return;
        }
        consecutiveFailures++;
        if (consecutiveFailures >= failureThreshold) {
            openUntilMillis = System.currentTimeMillis() + openMillis;
        }
    }
}