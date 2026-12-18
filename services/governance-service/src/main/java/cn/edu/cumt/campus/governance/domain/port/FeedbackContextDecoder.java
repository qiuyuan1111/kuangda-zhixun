package cn.edu.cumt.campus.governance.domain.port;

import cn.edu.cumt.campus.governance.domain.FeedbackContext;

public interface FeedbackContextDecoder {

    FeedbackContext decode(String ctx);
}
