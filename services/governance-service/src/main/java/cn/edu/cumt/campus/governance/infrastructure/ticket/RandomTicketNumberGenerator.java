package cn.edu.cumt.campus.governance.infrastructure.ticket;

import cn.edu.cumt.campus.governance.domain.port.TicketNumberGenerator;
import org.springframework.stereotype.Component;

import java.security.SecureRandom;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.HexFormat;
import java.util.Locale;

/**
 * 基于 UTC 日期与 SecureRandom 的工单号生成器。
 */
@Component
public class RandomTicketNumberGenerator implements TicketNumberGenerator {

    private static final String TICKET_PREFIX = "FB-";
    private static final String DATE_PATTERN = "yyyyMMdd";
    private static final int RANDOM_BYTES = 8;
    private static final DateTimeFormatter DATE = DateTimeFormatter.ofPattern(DATE_PATTERN)
            .withZone(ZoneOffset.UTC);

    private final SecureRandom secureRandom;

    /**
     * 创建 {@link RandomTicketNumberGenerator} 实例并注入所需依赖。
     *
     * @param secureRandom 入参 {@code secureRandom}
     */
    public RandomTicketNumberGenerator(SecureRandom secureRandom) {
        this.secureRandom = secureRandom;
    }

    /**
     * 生成 FB-yyyyMMdd-16 位大写十六进制工单号（UTC 日期）。
     *
     * @param now 当前时刻（UTC）
     * @return 处理结果或查询结果
     */
    @Override
    public String next(Instant now) {
        byte[] random = new byte[RANDOM_BYTES];
        secureRandom.nextBytes(random);
        String suffix = HexFormat.of().formatHex(random).toUpperCase(Locale.ROOT);
        return TICKET_PREFIX + DATE.format(now) + "-" + suffix;
    }
}
