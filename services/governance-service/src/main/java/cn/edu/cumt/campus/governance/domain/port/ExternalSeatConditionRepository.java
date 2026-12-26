package cn.edu.cumt.campus.governance.domain.port;

import cn.edu.cumt.campus.governance.domain.RestrictionCaseRow;

import java.util.List;
import java.util.Optional;

public interface ExternalSeatConditionRepository {

    List<RestrictionCaseRow> findCasesByRoom(String roomId);

    Optional<RestrictionCaseRow> findCase(String conditionId);
}
