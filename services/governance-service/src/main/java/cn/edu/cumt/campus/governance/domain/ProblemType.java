package cn.edu.cumt.campus.governance.domain;

import java.util.Optional;

public enum ProblemType {
    DAMAGED,
    FACILITY,
    STATE_MISMATCH;

    public static Optional<ProblemType> fromApi(String value) {
        if (value == null) {
            return Optional.empty();
        }
        for (ProblemType type : values()) {
            if (type.name().equals(value)) {
                return Optional.of(type);
            }
        }
        return Optional.empty();
    }
}
