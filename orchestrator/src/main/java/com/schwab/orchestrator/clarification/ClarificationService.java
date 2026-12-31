package com.schwab.orchestrator.clarification;

import com.schwab.orchestrator.audit.AuditEventType;
import com.schwab.orchestrator.audit.AuditLogger;
import com.schwab.orchestrator.core.AnsweredQuestion;
import com.schwab.orchestrator.core.StageType;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * Owns the ask-rather-than-assume checkpoint. Questions are scoped to (run, stage, revision) for
 * the same reason approvals are: a re-planned stage asks its questions afresh rather than
 * inheriting answers given about output that has since been discarded.
 */
@Service
public class ClarificationService {

    private final ClarificationRepository repository;
    private final AuditLogger auditLogger;

    public ClarificationService(ClarificationRepository repository, AuditLogger auditLogger) {
        this.repository = repository;
        this.auditLogger = auditLogger;
    }

    /** Records questions raised by a stage, skipping any already on file for this revision. */
    @Transactional
    public List<ClarificationEntity> raise(String runId, StageType stageType, int stageRevision,
                                           List<ClarificationQuestion> questions) {
        List<ClarificationEntity> existing =
                repository.findByRunIdAndStageTypeAndStageRevision(runId, stageType, stageRevision);
        List<ClarificationEntity> stillOpen = existing.stream().filter(c -> !c.isAnswered()).toList();
        if (!stillOpen.isEmpty()) {
            return stillOpen;
        }
        // Everything previously asked has been answered, so a further round is a genuinely new
        // question - but never re-ask one already answered at this revision.
        Set<String> alreadyAsked = existing.stream()
                .map(ClarificationEntity::getQuestion)
                .collect(Collectors.toSet());
        List<ClarificationEntity> raised = questions.stream()
                .filter(q -> !alreadyAsked.contains(q.question()))
                .map(q -> repository.save(new ClarificationEntity(runId, stageType, stageRevision,
                        q.question(), q.whyItMatters())))
                .toList();
        raised.forEach(c -> auditLogger.log(runId, stageType, AuditEventType.CLARIFICATION_REQUESTED,
                "Awaiting answer: " + c.getQuestion(),
                c.getWhyItMatters() == null ? null : "whyItMatters=" + c.getWhyItMatters(), null));
        return raised;
    }

    @Transactional
    public ClarificationEntity answer(String runId, Long clarificationId, String answer, String answeredBy) {
        ClarificationEntity clarification = repository.findById(clarificationId)
                .filter(c -> c.getRunId().equals(runId))
                .orElseThrow(() -> new IllegalStateException(
                        "Run " + runId + " has no open question with id " + clarificationId));
        if (clarification.isAnswered()) {
            throw new IllegalStateException("Question " + clarificationId + " was already answered by "
                    + clarification.getAnsweredBy());
        }
        clarification.answer(answer, answeredBy);
        repository.save(clarification);
        auditLogger.log(runId, clarification.getStageType(), AuditEventType.CLARIFICATION_ANSWERED,
                clarification.getQuestion() + " -> " + answer,
                "answeredBy=" + answeredBy, null);
        return clarification;
    }

    public List<ClarificationEntity> forRun(String runId) {
        return repository.findByRunIdOrderByRaisedAtAsc(runId);
    }

    public List<ClarificationEntity> openFor(String runId) {
        return forRun(runId).stream().filter(c -> !c.isAnswered()).toList();
    }

    public boolean hasOpenQuestions(String runId, StageType stageType, int stageRevision) {
        return repository.findByRunIdAndStageTypeAndStageRevision(runId, stageType, stageRevision).stream()
                .anyMatch(c -> !c.isAnswered());
    }

    /** Every answer recorded on this run, in the form agents see it. */
    public List<AnsweredQuestion> answeredFor(String runId) {
        return forRun(runId).stream()
                .filter(ClarificationEntity::isAnswered)
                .map(c -> new AnsweredQuestion(c.getStageType(), c.getQuestion(), c.getAnswer(),
                        c.getAnsweredBy()))
                .toList();
    }
}
