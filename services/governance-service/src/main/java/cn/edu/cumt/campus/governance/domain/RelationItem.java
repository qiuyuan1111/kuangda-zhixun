package cn.edu.cumt.campus.governance.domain;

/**
 * 工单关联列表项视图。
 */
public record RelationItem(String relationId, String relatedTicketNo, String status) {
}
