package cn.edu.cumt.campus.search.application;

import org.junit.jupiter.api.Test;

import java.util.concurrent.atomic.AtomicLong;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * C-13 语义解析熔断状态机单元测试：阈值连续失败、半开单探测、普通异常不误关闭、代次隔离与并发回调。
 */
class ParseCircuitBreakerTest {

    private static ParseCircuitBreaker.Admission allow(ParseCircuitBreaker breaker) {
        ParseCircuitBreaker.Admission admission = breaker.acquire();
        assertEquals(ParseCircuitBreaker.Decision.ALLOW, admission.decision());
        assertNotNull(admission.permit());
        return admission;
    }

    @Test
    void consecutiveFailuresOpenOnlyAtThresholdAndSuccessResetsCount() {
        AtomicLong now = new AtomicLong(1_000L);
        ParseCircuitBreaker breaker = new ParseCircuitBreaker(3, 1_000L, now::get);

        ParseCircuitBreaker.Admission p1 = allow(breaker);
        assertFalse(p1.permit().probe());
        breaker.onTimeout(p1.permit());

        ParseCircuitBreaker.Admission p2 = allow(breaker);
        breaker.onTimeout(p2.permit()); // 连续 2 次 < 阈值 3

        ParseCircuitBreaker.Admission p3 = allow(breaker);
        assertEquals(ParseCircuitBreaker.Decision.ALLOW, breaker.acquire().decision(),
                "未达阈值仍继续放行");
        breaker.onSuccess(p3.permit()); // 成功清零连续失败计数

        ParseCircuitBreaker.Admission p4 = allow(breaker);
        breaker.onOtherFailure(p4.permit()); // 普通异常不计数也不清零

        ParseCircuitBreaker.Admission p5 = allow(breaker);
        breaker.onTimeout(p5.permit()); // 计数 1
        allow(breaker).permit();
        ParseCircuitBreaker.Admission p6 = allow(breaker);
        breaker.onTimeout(p6.permit()); // 计数 2
        ParseCircuitBreaker.Admission p7 = allow(breaker);
        assertFalse(p7.permit().probe());
        breaker.onTimeout(p7.permit()); // 计数 3 -> 打开

        ParseCircuitBreaker.Admission rejected = breaker.acquire();
        assertEquals(ParseCircuitBreaker.Decision.REJECT_TIMEOUT, rejected.decision());
        assertNull(rejected.permit());
    }

    @Test
    void halfOpenProbeOrdinaryFailureReopensCooldownInsteadOfClosing() {
        AtomicLong now = new AtomicLong(0L);
        ParseCircuitBreaker breaker = new ParseCircuitBreaker(1, 1_000L, now::get);

        breaker.onTimeout(allow(breaker).permit()); // 打开，冷却至 1000
        assertEquals(ParseCircuitBreaker.Decision.REJECT_TIMEOUT, breaker.acquire().decision());

        now.set(1_000L);
        ParseCircuitBreaker.Admission probe = allow(breaker);
        assertTrue(probe.permit().probe(), "冷却结束后仅放行半开探测");

        now.set(1_100L);
        breaker.onOtherFailure(probe.permit()); // 探测普通异常：视为探测失败，重新打开冷却

        assertEquals(ParseCircuitBreaker.Decision.REJECT_TIMEOUT, breaker.acquire().decision(),
                "半开探测普通异常不得关闭熔断");
        now.set(2_099L);
        assertEquals(ParseCircuitBreaker.Decision.REJECT_TIMEOUT, breaker.acquire().decision(),
                "重新打开的冷却窗口内继续快速拒绝");

        now.set(2_100L);
        ParseCircuitBreaker.Admission probe2 = allow(breaker);
        assertTrue(probe2.permit().probe());
        breaker.onSuccess(probe2.permit());

        ParseCircuitBreaker.Admission closed = allow(breaker);
        assertFalse(closed.permit().probe(), "探测成功后熔断关闭，恢复正常放行");
    }

    @Test
    void staleInFlightCallbacksAreIsolatedByGeneration() {
        AtomicLong now = new AtomicLong(0L);
        ParseCircuitBreaker breaker = new ParseCircuitBreaker(1, 1_000L, now::get);

        ParseCircuitBreaker.Admission old1 = allow(breaker);
        ParseCircuitBreaker.Admission old2 = allow(breaker);
        breaker.onTimeout(old1.permit()); // 打开熔断（代次推进）

        now.set(100L);
        breaker.onSuccess(old2.permit()); // 熔断前放行的旧请求成功：不得提前关闭熔断
        assertEquals(ParseCircuitBreaker.Decision.REJECT_TIMEOUT, breaker.acquire().decision());

        breaker.onTimeout(old2.permit()); // 旧请求超时：不得延长当前冷却窗口
        now.set(999L);
        assertEquals(ParseCircuitBreaker.Decision.REJECT_TIMEOUT, breaker.acquire().decision());

        now.set(1_000L);
        ParseCircuitBreaker.Admission probe = allow(breaker);
        assertTrue(probe.permit().probe());
        assertEquals(ParseCircuitBreaker.Decision.REJECT_TIMEOUT, breaker.acquire().decision(),
                "半开探测进行中不再放行其他请求");

        breaker.onSuccess(probe.permit());
        now.set(1_001L);
        ParseCircuitBreaker.Admission normal = allow(breaker);
        assertFalse(normal.permit().probe());
    }

    @Test
    void halfOpenProbeFailureReopensNewCooldownAndReleasesProbeSlot() {
        AtomicLong now = new AtomicLong(0L);
        ParseCircuitBreaker breaker = new ParseCircuitBreaker(2, 500L, now::get);

        breaker.onTimeout(allow(breaker).permit());
        breaker.onUnavailable(allow(breaker).permit()); // 第 2 次连续失败 -> 打开（原因：不可用）
        assertEquals(ParseCircuitBreaker.Decision.REJECT_UNAVAILABLE, breaker.acquire().decision());

        now.set(500L);
        ParseCircuitBreaker.Admission probe = allow(breaker);
        assertTrue(probe.permit().probe());
        assertEquals(ParseCircuitBreaker.Decision.REJECT_UNAVAILABLE, breaker.acquire().decision());

        breaker.onUnavailable(probe.permit()); // 探测失败：重新冷却
        assertEquals(ParseCircuitBreaker.Decision.REJECT_UNAVAILABLE, breaker.acquire().decision());
        now.set(999L);
        assertEquals(ParseCircuitBreaker.Decision.REJECT_UNAVAILABLE, breaker.acquire().decision());

        now.set(1_000L);
        ParseCircuitBreaker.Admission probe2 = allow(breaker);
        assertTrue(probe2.permit().probe(), "探测槽位已释放，可再次半开探测");
        breaker.onTimeout(probe2.permit());
        assertEquals(ParseCircuitBreaker.Decision.REJECT_TIMEOUT, breaker.acquire().decision(),
                "探测失败更新最近失败原因并重新冷却");
    }

    @Test
    void nonPositiveThresholdOrWindowDisablesCircuitBreaker() {
        AtomicLong now = new AtomicLong(0L);
        ParseCircuitBreaker zeroThreshold = new ParseCircuitBreaker(0, 1_000L, now::get);
        for (int i = 0; i < 5; i++) {
            ParseCircuitBreaker.Admission admission = allow(zeroThreshold);
            zeroThreshold.onTimeout(admission.permit());
        }
        assertEquals(ParseCircuitBreaker.Decision.ALLOW, zeroThreshold.acquire().decision());

        ParseCircuitBreaker zeroWindow = new ParseCircuitBreaker(1, 0L, now::get);
        for (int i = 0; i < 5; i++) {
            ParseCircuitBreaker.Admission admission = allow(zeroWindow);
            zeroWindow.onUnavailable(admission.permit());
        }
        ParseCircuitBreaker.Admission allowed = allow(zeroWindow);
        assertFalse(allowed.permit().probe());
    }
}