package cn.edu.cumt.seatmap.infrastructure;

import cn.edu.cumt.seatmap.api.DetailController;
import cn.edu.cumt.seatmap.application.SeatMapQuery.Caller;

import java.security.Principal;

public final class SeatMapDetailIdentityResolver implements DetailController.IdentityResolver {

    @Override
    public Caller resolve(Principal principal, String roomId) {
        if (!(principal instanceof SeatMapPrincipal identity)) {
            return null;
        }
        if (blank(identity.operatorId()) || blank(identity.role()) || blank(identity.sessionId())) {
            return null;
        }
        return new Caller(identity.role(), identity.operatorId(), identity.sessionId(),
                identity.roomAllowed(roomId));
    }

    private static boolean blank(String value) {
        return value == null || value.isBlank();
    }
}
