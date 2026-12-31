package com.schwab.orchestrator.clarification;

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
 * A question an agent could not answer from the request alone, held open until a human answers
 * it. This is the difference between a system that resolves ambiguity by assumption and one that
 * resolves it by asking: an open question blocks its stage, and the answer becomes run state that
 * every downstream stage can see.
 */
@Entity
@Table(name = "clarifications", indexes = {
        @Index(name = "idx_clarification_run", columnList = "runId")
})
public class ClarificationEntity {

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

    @Lob
    @Column(nullable = false)
    private String question;

    /** Why the answer changes the work - what the agent would do differently either way. */
    @Lob
    private String whyItMatters;

    @Lob
    private String answer;

    @Column(length = 128)
    private String answeredBy;

    @Column(nullable = false)
    private Instant raisedAt;

    private Instant answeredAt;

    protected ClarificationEntity() {
        // JPA
    }

    public ClarificationEntity(String runId, StageType stageType, int stageRevision, String question,
                                String whyItMatters) {
        this.runId = runId;
        this.stageType = stageType;
        this.stageRevision = stageRevision;
        this.question = question;
        this.whyItMatters = whyItMatters;
        this.raisedAt = Instant.now();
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

    public String getQuestion() {
        return question;
    }

    public String getWhyItMatters() {
        return whyItMatters;
    }

    public String getAnswer() {
        return answer;
    }

    public String getAnsweredBy() {
        return answeredBy;
    }

    public Instant getRaisedAt() {
        return raisedAt;
    }

    public Instant getAnsweredAt() {
        return answeredAt;
    }

    public boolean isAnswered() {
        return answer != null && !answer.isBlank();
    }

    public void answer(String answer, String answeredBy) {
        this.answer = answer;
        this.answeredBy = answeredBy;
        this.answeredAt = Instant.now();
    }
}
