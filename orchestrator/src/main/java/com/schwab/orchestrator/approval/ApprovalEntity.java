package com.schwab.orchestrator.approval;

import com.schwab.orchestrator.core.StageType;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Index;
import jakarta.persistence.Lob;
import jakarta.persistence.Table;

import java.time.Instant;

/**
 * A human sign-off request for one stage at one revision. The {@code stageRevision} is what
 * makes approvals revision-scoped: if a stage is rolled back and re-planned, its revision
 * increments and the old approval no longer applies, so the new content must be re-approved
 * rather than inheriting the previous sign-off.
 */
@Entity
@Table(name = "approvals", indexes = {
        @Index(name = "idx_approval_run", columnList = "runId")
})
public class ApprovalEntity {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(nullable = false, length = 64)
    private String runId;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 32)
    private StageType stageType;

    @Column(nullable = false)
    private int stageRevision;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 16)
    private ApprovalDecision decision;

    @Column(length = 128)
    private String approver;

    @Lob
    private String comment;

    /** The output hash the approver signed off on, so an approval is traceable to exact content. */
    @Column(length = 128)
    private String approvedOutputHash;

    @Column(nullable = false)
    private Instant requestedAt;

    private Instant decidedAt;

    protected ApprovalEntity() {
        // JPA
    }

    public ApprovalEntity(String runId, StageType stageType, int stageRevision, String approvedOutputHash) {
        this.runId = runId;
        this.stageType = stageType;
        this.stageRevision = stageRevision;
        this.approvedOutputHash = approvedOutputHash;
        this.decision = ApprovalDecision.PENDING;
        this.requestedAt = Instant.now();
    }

    public Long getId() {
        return id;
    }

    public String getRunId() {
        return runId;
    }

    public StageType getStageType() {
        return stageType;
    }

    public int getStageRevision() {
        return stageRevision;
    }

    public ApprovalDecision getDecision() {
        return decision;
    }

    public String getApprover() {
        return approver;
    }

    public String getComment() {
        return comment;
    }

    public String getApprovedOutputHash() {
        return approvedOutputHash;
    }

    public Instant getRequestedAt() {
        return requestedAt;
    }

    public Instant getDecidedAt() {
        return decidedAt;
    }

    public void decide(ApprovalDecision decision, String approver, String comment) {
        this.decision = decision;
        this.approver = approver;
        this.comment = comment;
        this.decidedAt = Instant.now();
    }
}
