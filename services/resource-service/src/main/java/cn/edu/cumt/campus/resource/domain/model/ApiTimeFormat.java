package cn.edu.cumt.campus.resource.domain.model;

import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeFormatterBuilder;
import java.time.temporal.ChronoField;

/**
 * 模块 A 对外 JSON 与事件统一时间格式：始终输出秒（HH:mm:ss）并带校园时区偏移。
 * 例：2026-12-22T00:00:00+08:00（而非 OffsetDateTime.toString() 在整分/整点时省略秒的 2026-12-22T00:00+08:00），
 * 与冻结契约示例及模块 B 严格时间解析保持一致。
 */
public final class ApiTimeFormat {

    private static final ZoneId CAMPUS_ZONE = ZoneId.of("Asia/Shanghai");
    private static final DateTimeFormatter WHOLE_SECOND_FORMATTER = new DateTimeFormatterBuilder()
            .appendPattern("yyyy-MM-dd'T'HH:mm:ss")
            .appendOffsetId()
            .toFormatter();
    private static final DateTimeFormatter FRACTION_FORMATTER = new DateTimeFormatterBuilder()
            .appendPattern("yyyy-MM-dd'T'HH:mm:ss")
            .appendFraction(ChronoField.NANO_OF_SECOND, 3, 9, true)
            .appendOffsetId()
            .toFormatter();

    private ApiTimeFormat() {
    }

    public static String format(Instant instant) {
        if (instant == null) {
            return null;
        }
        DateTimeFormatter formatter = instant.getNano() == 0 ? WHOLE_SECOND_FORMATTER : FRACTION_FORMATTER;
        return formatter.format(instant.atZone(CAMPUS_ZONE));
    }
}
