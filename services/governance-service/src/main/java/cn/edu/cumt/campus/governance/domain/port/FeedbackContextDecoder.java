package cn.edu.cumt.campus.governance.domain.port;

import cn.edu.cumt.campus.governance.domain.FeedbackContext;

/**
 * 反馈上下文解密与校验端口。
 */
public interface FeedbackContextDecoder {

    /**
     * 解密并校验上下文令牌，返回反馈上下文声明。
     *
     * @param ctx 入参 {@code ctx}
     * @return 处理结果或查询结果
     */
    FeedbackContext decode(String ctx);
}
