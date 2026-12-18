package cn.edu.cumt.campus.governance.domain.port;

import java.time.Instant;

public interface TicketNumberGenerator {

    String next(Instant now);
}
