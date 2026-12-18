package cn.edu.cumt.campus.governance.domain.port;

import cn.edu.cumt.campus.governance.domain.FeedbackContext;

public interface EligibilityVerifier {

    EligibilityOutcome verify(FeedbackContext context, String traceId);
}
