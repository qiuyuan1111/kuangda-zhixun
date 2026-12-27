package cn.edu.cumt.campus.governance.domain.port;

import cn.edu.cumt.campus.governance.domain.FeedbackContext;

/**
 * 开放资格核验端口，由外部适配器实现。
 */
public interface EligibilityVerifier {

    /**
     * 核验反馈上下文对应教室的开放资格并返回映射结果。
     *
     * @param context 入参 {@code context}
     * @param traceId X-Trace-Id 链路追踪标识
     * @return 处理结果或查询结果
     */
    EligibilityOutcome verify(FeedbackContext context, String traceId);
}
