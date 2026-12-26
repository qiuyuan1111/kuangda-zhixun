package cn.edu.cumt.campus.governance.domain;

import java.time.Instant;

public record ReportScope(Instant from, Instant to, String roomId, String prompt) {
}
