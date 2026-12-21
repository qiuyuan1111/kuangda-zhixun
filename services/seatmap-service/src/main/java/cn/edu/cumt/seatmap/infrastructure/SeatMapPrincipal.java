package cn.edu.cumt.seatmap.infrastructure;

import java.security.Principal;
import java.util.Set;
import java.util.stream.Collectors;

public record SeatMapPrincipal(String operatorId, String role, String sessionId, Set<String> allowedRooms)
        implements Principal {

    public SeatMapPrincipal {
        allowedRooms = allowedRooms == null ? Set.of() : allowedRooms.stream()
                .filter(room -> room != null && !room.isBlank())
                .map(String::trim)
                .collect(Collectors.toUnmodifiableSet());
    }

    @Override
    public String getName() {
        return operatorId;
    }

    public boolean roomAllowed(String roomId) {
        return roomId != null && !roomId.isBlank()
                && (allowedRooms.contains("*") || allowedRooms.contains(roomId));
    }
}
