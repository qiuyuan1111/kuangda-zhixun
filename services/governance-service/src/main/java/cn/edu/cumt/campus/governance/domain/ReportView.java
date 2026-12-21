package cn.edu.cumt.campus.governance.domain;

import com.fasterxml.jackson.annotation.JsonInclude;

@JsonInclude(JsonInclude.Include.NON_NULL)
public record ReportView(
        String reportId,
        String status,
        String createdAt,
        String downloadUrl
) {
}
