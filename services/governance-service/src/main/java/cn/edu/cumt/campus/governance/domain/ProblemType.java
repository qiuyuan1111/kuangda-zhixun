package cn.edu.cumt.campus.governance.domain;

import java.util.Optional;

/**
 * 座位问题类型枚举，支持按契约值解析。
 */
public enum ProblemType {
    DAMAGED,
    FACILITY,
    STATE_MISMATCH;

    /**
     * 按契约值解析问题类型，非法或空值返回空 Optional。
     *
     * @param value 输入值
     * @return 处理结果或查询结果
     */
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
