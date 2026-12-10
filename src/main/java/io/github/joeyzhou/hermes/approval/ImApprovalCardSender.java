package io.github.joeyzhou.hermes.approval;

import io.github.joeyzhou.hermes.approval.entity.HmsApprovalTicket;

/**
 * 企业 IM 交互式审批卡片推送接口（飞书 / 企业微信）。
 */
public interface ImApprovalCardSender {

    void notifyApprovalRequested(HmsApprovalTicket ticket, String profileCode, String deptName);
}
