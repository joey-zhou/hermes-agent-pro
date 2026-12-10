package io.github.joeyzhou.hermes.approval;

import io.github.joeyzhou.hermes.approval.entity.HmsApprovalTicket;

/**
 * 审批批准后恢复执行被挂起请求的回调接口，解耦 approval 与 channel 包。
 */
public interface ApprovalExecutionHook {

    String resumeApprovedTicket(HmsApprovalTicket ticket);
}
