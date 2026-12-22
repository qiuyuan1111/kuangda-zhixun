package cn.edu.cumt.seatmap.infrastructure;

import cn.edu.cumt.seatmap.api.ReplayController;
import cn.edu.cumt.seatmap.application.SeatMapReplay;

import java.security.Principal;

public final class SeatMapReplayIdentityResolver implements ReplayController.IdentityResolver {

    @Override
    public SeatMapReplay.Caller resolve(Principal principal, String roomId) {
        if (!(principal instanceof SeatMapPrincipal identity)) {
            return null;
        }
        if (blank(identity.operatorId()) || blank(identity.role())) {
            return null;
        }
        return new SeatMapReplay.Caller(identity.role(), identity.operatorId(), identity.roomAllowed(roomId));
    }

    private static boolean blank(String value) {
        return value == null || value.isBlank();
    }
}
