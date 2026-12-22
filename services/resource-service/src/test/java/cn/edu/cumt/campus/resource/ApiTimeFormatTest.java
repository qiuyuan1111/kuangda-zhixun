package cn.edu.cumt.campus.resource;

import cn.edu.cumt.campus.resource.domain.model.ApiTimeFormat;
import org.junit.jupiter.api.Test;

import java.time.Instant;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * A/B 时间格式回归：模块 A 对外时间始终包含秒并保留必要的小数秒，整分/整点不得省略秒。
 */
class ApiTimeFormatTest {

    @Test
    void shouldAlwaysIncludeSecondsForWholeMinuteAndWholeHourInstants() {
        // 2026-12-22 00:00:00 +08:00（整点整分）
        assertThat(ApiTimeFormat.format(Instant.parse("2026-12-21T16:00:00Z")))
                .isEqualTo("2026-12-22T00:00:00+08:00");
        // 2026-12-22 10:10:00 +08:00（整分）
        assertThat(ApiTimeFormat.format(Instant.parse("2026-12-22T02:10:00Z")))
                .isEqualTo("2026-12-22T10:10:00+08:00");
        // 2026-12-22 12:00:00 +08:00（整点）
        assertThat(ApiTimeFormat.format(Instant.parse("2026-12-22T04:00:00Z")))
                .isEqualTo("2026-12-22T12:00:00+08:00");
    }

    @Test
    void shouldPreserveFractionalSecondsWhenPresentAndHandleNull() {
        assertThat(ApiTimeFormat.format(Instant.parse("2026-12-21T16:00:00.440Z")))
                .isEqualTo("2026-12-22T00:00:00.440+08:00");
        assertThat(ApiTimeFormat.format(Instant.parse("2026-12-21T16:00:00.123456Z")))
                .isEqualTo("2026-12-22T00:00:00.123456+08:00");
        assertThat(ApiTimeFormat.format(null)).isNull();
    }
}
