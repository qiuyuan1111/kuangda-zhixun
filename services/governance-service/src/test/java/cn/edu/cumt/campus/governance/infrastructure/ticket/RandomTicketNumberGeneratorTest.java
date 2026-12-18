package cn.edu.cumt.campus.governance.infrastructure.ticket;

import org.junit.jupiter.api.Test;

import java.security.SecureRandom;
import java.time.Instant;
import java.util.HashSet;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class RandomTicketNumberGeneratorTest {

    @Test
    void generatesUtcDateBasedTicketNumberWithinContractLength() {
        RandomTicketNumberGenerator generator = new RandomTicketNumberGenerator(new SecureRandom());
        Instant aroundUtcMidnight = Instant.parse("2026-12-16T23:30:00Z");

        Set<String> seen = new HashSet<>();
        for (int i = 0; i < 1000; i++) {
            String ticketNo = generator.next(aroundUtcMidnight);
            assertTrue(ticketNo.matches("^FB-20261216-[0-9A-F]{16}$"), ticketNo);
            assertTrue(ticketNo.length() <= 64);
            assertTrue(seen.add(ticketNo));
        }
        assertEquals(1000, seen.size());
    }
}
