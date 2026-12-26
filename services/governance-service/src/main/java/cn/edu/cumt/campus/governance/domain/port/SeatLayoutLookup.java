package cn.edu.cumt.campus.governance.domain.port;

import java.util.Map;

public interface SeatLayoutLookup {

    Map<String, String> seatLabels(String roomId, long layoutVersion, String traceId);
}
