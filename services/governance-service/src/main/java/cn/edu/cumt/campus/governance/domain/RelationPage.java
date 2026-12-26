package cn.edu.cumt.campus.governance.domain;

import java.util.List;

/**
 * 工单关联列表结果。
 */
public record RelationPage(List<RelationItem> items) {
}
