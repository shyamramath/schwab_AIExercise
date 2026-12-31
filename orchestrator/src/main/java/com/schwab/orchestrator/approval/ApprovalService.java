package com.schwab.orchestrator.approval;

import com.schwab.orchestrator.audit.AuditEventType;
import com.schwab.orchestrator.audit.AuditLogger;
import com.schwab.orchestrator.core.StageType;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.Optional;

/**
 * Owns the human-in-the-loop checkpoints. Approvals are scoped to (run, stage, revision), so
 * a stage that is rolled back and re-planned must be approved again for its new content
 * rather than inheriting the sign-off given to the output that was discarded.
 */
@Service
public class ApprovalService {

    private final ApprovalRepository approvalRepository;
    private final AuditLogger auditLogger;

    public ApprovalService(ApprovalRepository approvalRepository, AuditLogger auditLogger) {
        this.approvalRepository = approvalRepository;
        this.auditLogger = auditLogger;
    }

    /** Opens a sign-off request for this stage revision, or returns the one already open. */
    @Transactional
    public ApprovalEntity request(String runId, StageType stageType, int stageRevision, String outputHash,
                                  String reason) {
        Optional<ApprovalEntity> existing =
                approvalRepository.findByRunIdAndStageTypeAndStageRevision(runId, stageType, stageRevision);
        if (existing.isPresent()) {
            return existing.get();
        }
        ApprovalEntity approval = approvalRepository.save(
                new ApprovalEntity(runId, stageType, stageRevision, outputHash));
        auditLogger.log(runId, stageType, AuditEventType.APPROVAL_REQUESTED,
                "Human approval requested: " + reason, "outputHash=" + outputHash, null);
        return approval;
    }

    @Transactional
    public ApprovalEntity decide(String runId, StageType stageType, int stageRevision, boolean approved,
                                  String approver, String comment) {
        ApprovalEntity approval = approvalRepository
                .findByRunIdAndStageTypeAndStageRevision(runId, stageType, stageRevision)
                .orElseThrow(() -> new IllegalStateException(
                        "No approval is pending for stage " + stageType + " revision " + stageRevision
                                + " of run " + runId));
        if (approval.getDecision() != ApprovalDecision.PENDING) {
            throw new IllegalStateException("Approval for stage " + stageType + " of run " + runId
                    + " was already " + approval.getDecision());
        }

        approval.decide(approved ? ApprovalDecision.GRANTED : ApprovalDecision.REJECTED, approver, comment);
        approvalRepository.save(approval);
        auditLogger.log(runId, stageType,
                approved ? AuditEventType.APPROVAL_GRANTED : AuditEventType.APPROVAL_REJECTED,
                (approved ? "Approved" : "Rejected") + " by " + approver
                        + (comment == null || comment.isBlank() ? "" : ": " + comment),
                "revision=" + stageRevision + ", outputHash=" + approval.getApprovedOutputHash(), null);
        return approval;
    }

    public boolean isGranted(String runId, StageType stageType, int stageRevision) {
        return approvalRepository.findByRunIdAndStageTypeAndStageRevision(runId, stageType, stageRevision)
                .map(a -> a.getDecision() == ApprovalDecision.GRANTED)
                .orElse(false);
    }

    public boolean isRejected(String runId, StageType stageType, int stageRevision) {
        return approvalRepository.findByRunIdAndStageTypeAndStageRevision(runId, stageType, stageRevision)
                .map(a -> a.getDecision() == ApprovalDecision.REJECTED)
                .orElse(false);
    }

    public List<ApprovalEntity> forRun(String runId) {
        return approvalRepository.findByRunIdOrderByRequestedAtAsc(runId);
    }
}
