package cn.edu.cumt.campus.search.domain.exception;

/**
 * 学号唯一约束冲突；由持久化适配器翻译为领域异常，避免应用层依赖具体数据库异常。
 */
public class DuplicateStudentNoException extends RuntimeException {

    public DuplicateStudentNoException(String message, Throwable cause) {
        super(message, cause);
    }
}