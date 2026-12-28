package cn.edu.cumt.campus.governance.domain;

import com.fasterxml.jackson.annotation.JsonInclude;

/**
 * 报告查询视图，包含状态、创建时间与可选下载链接。
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
public record ReportView(
        String reportId,
        String status,
        String createdAt,
        String downloadUrl
) {
}
