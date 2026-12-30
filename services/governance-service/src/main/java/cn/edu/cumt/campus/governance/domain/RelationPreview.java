package cn.edu.cumt.campus.governance.domain;

import java.util.List;

/**
 * 重复反馈关联只读预览：已有/历史关联记录与候选工单号。
 */
public record RelationPreview(List<RelationItem> items, List<String> candidateTicketNos) {
}
