package cn.edu.cumt.campus.governance.infrastructure.ticket;

import cn.edu.cumt.campus.governance.domain.port.TicketNumberGenerator;
import org.springframework.stereotype.Component;

import java.security.SecureRandom;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.HexFormat;
import java.util.Locale;

@Component
public class RandomTicketNumberGenerator implements TicketNumberGenerator {

    private static final DateTimeFormatter DATE = DateTimeFormatter.ofPattern("yyyyMMdd").withZone(ZoneOffset.UTC);

    private final SecureRandom secureRandom;

    public RandomTicketNumberGenerator(SecureRandom secureRandom) {
        this.secureRandom = secureRandom;
    }

    @Override
    public String next(Instant now) {
        byte[] random = new byte[8];
        secureRandom.nextBytes(random);
        String suffix = HexFormat.of().formatHex(random).toUpperCase(Locale.ROOT);
        return "FB-" + DATE.format(now) + "-" + suffix;
    }
}
