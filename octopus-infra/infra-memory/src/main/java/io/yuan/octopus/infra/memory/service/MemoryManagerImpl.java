package io.yuan.octopus.infra.memory.service;

import io.yuan.octopus.infra.memory.model.KnowledgeStatus;
import io.yuan.octopus.infra.memory.model.KnowledgeType;
import io.yuan.octopus.infra.memory.model.ProjectKnowledge;
import io.yuan.octopus.infra.memory.model.ReviewFinding;
import io.yuan.octopus.infra.memory.model.ReviewSession;
import io.yuan.octopus.infra.memory.repository.ProjectKnowledgeRepository;
import io.yuan.octopus.infra.memory.repository.ReviewFindingRepository;
import io.yuan.octopus.infra.memory.repository.ReviewSessionRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;
import java.util.NoSuchElementException;
import java.util.stream.Collectors;

@Service
public class MemoryManagerImpl implements MemoryManager {

    private static final Logger log = LoggerFactory.getLogger(MemoryManagerImpl.class);

    private final ProjectKnowledgeRepository knowledgeRepo;
    private final ReviewFindingRepository findingRepo;
    private final ReviewSessionRepository sessionRepo;
    @jakarta.persistence.PersistenceContext
    private jakarta.persistence.EntityManager entityManager;

    public MemoryManagerImpl(ProjectKnowledgeRepository knowledgeRepo,
                             ReviewFindingRepository findingRepo,
                             ReviewSessionRepository sessionRepo) {
        this.knowledgeRepo = knowledgeRepo;
        this.findingRepo = findingRepo;
        this.sessionRepo = sessionRepo;
    }

    @Override
    public String buildProjectContext(String projectId, String targetClassName) {
        List<ProjectKnowledge> active = knowledgeRepo.findByProjectIdAndStatusIn(
                projectId,
                List.of(KnowledgeStatus.ESTABLISHED, KnowledgeStatus.CONFIRMED));

        if (active.isEmpty()) {
            return "";
        }

        return active.stream()
                .map(k -> {
                    String badge = switch (k.getStatus()) {
                        case ESTABLISHED -> "★ [ESTABLISHED]";
                        case CONFIRMED -> "● [CONFIRMED]";
                        case TENTATIVE -> "○ [TENTATIVE]";
                        default -> "  [" + k.getStatus() + "]";
                    };
                    return " " + badge + " " + k.getTitle();
                })
                .collect(Collectors.joining("\n", "### 项目规范\n", ""));
    }

    @Override
    public void recordFinding(String projectId, String anchorClass, String anchorMethod,
                              String sessionId, String requirementId, String requirementTitle,
                              Boolean passed, String severity, String category,
                              String findingText, String suggestion, String codeReferences) {
        ReviewFinding finding = new ReviewFinding();
        finding.setProjectId(projectId);
        finding.setAnchorClass(anchorClass);
        finding.setAnchorMethod(anchorMethod);
        finding.setSessionId(sessionId);
        finding.setRequirementId(requirementId);
        finding.setRequirementTitle(requirementTitle);
        finding.setPassed(passed);
        finding.setSeverity(severity);
        finding.setCategory(category);
        finding.setFindingText(findingText);
        finding.setSuggestion(suggestion);
        finding.setCodeReferences(codeReferences);
        findingRepo.save(finding);
    }

    @Override
    public void recordSession(String sessionId, String projectId, String anchorClass,
                              String anchorMethod, String strategy, String requirements,
                              String chainClasses, String fullReport, String model,
                              int promptTokens, int completionTokens, int totalTokens,
                              int durationMs, String summary, String status,
                              String commitId, String tag) {
        recordSession(sessionId, projectId, anchorClass, anchorMethod, strategy, requirements,
                chainClasses, fullReport, model, promptTokens, completionTokens, totalTokens,
                durationMs, summary, status, commitId, tag, null, null, null);
    }

    @Override
    public void recordSession(String sessionId, String projectId, String anchorClass,
                              String anchorMethod, String strategy, String requirements,
                              String chainClasses, String fullReport, String model,
                              int promptTokens, int completionTokens, int totalTokens,
                              int durationMs, String summary, String status,
                              String commitId, String tag,
                              String changeNumber, Integer patchsetNumber, Long changeReviewTaskId) {
        ReviewSession session = new ReviewSession();
        session.setId(sessionId);
        session.setProjectId(projectId);
        session.setAnchorClass(anchorClass);
        session.setAnchorMethod(anchorMethod);
        session.setStrategy(strategy);
        session.setCommitId(commitId);
        session.setTag(tag);
        session.setChangeNumber(changeNumber);
        session.setPatchsetNumber(patchsetNumber);
        session.setChangeReviewTaskId(changeReviewTaskId);
        session.setRequirements(requirements);
        session.setChainClasses(chainClasses);
        session.setFullReport(fullReport);
        session.setModel(model);
        session.setPromptTokens(promptTokens);
        session.setCompletionTokens(completionTokens);
        session.setTotalTokens(totalTokens);
        session.setDurationMs(durationMs);
        session.setSummary(summary);
        session.setStatus(status);
        sessionRepo.save(session);
    }

    @Override
    public List<ReviewFinding> getFindings(String projectId, String anchorClass) {
        return findingRepo.findByProjectIdAndAnchorClass(projectId, anchorClass);
    }

    @Override
    public List<ReviewSession> getSessions(String projectId) {
        return sessionRepo.findByProjectIdOrderByCreatedAtDesc(projectId);
    }

    @Override
    public List<ReviewSession> getSessionsByAnchor(String projectId, String anchorClass, String anchorMethod) {
        return sessionRepo.findByProjectIdAndAnchorClassAndAnchorMethodOrderByCreatedAtDesc(
                projectId, anchorClass, anchorMethod);
    }

    @Override
    public Page<ReviewSession> getSessionsFiltered(String projectId, String status, String anchorClass,
                                                    LocalDateTime startTime, LocalDateTime endTime,
                                                    String commitId, int page, int size) {
        return sessionRepo.findSessionsFiltered(projectId, status, anchorClass, startTime, endTime, commitId,
                PageRequest.of(page, size));
    }

    @Override
    public Optional<ReviewSession> getSessionById(String sessionId) {
        return sessionRepo.findById(sessionId);
    }

    @Override
    public List<ReviewFinding> getFindingsBySession(String sessionId) {
        return findingRepo.findBySessionId(sessionId);
    }

    @Override
    @Transactional
    public ReviewFinding decideFinding(String sessionId, long findingId, String decision, String reason, long expectedVersion) {
        if (decision == null || !List.of("PENDING", "ACCEPTED", "REJECTED").contains(decision)) {
            throw new IllegalArgumentException("处理状态无效");
        }
        String note = reason == null ? "" : reason.trim();
        if (note.length() > 2000) throw new IllegalArgumentException("处理说明不能超过 2000 字");
        if (decision.equals("REJECTED") && note.isEmpty()) throw new IllegalArgumentException("请填写拒绝原因");
        ReviewFinding finding = findingRepo.findById(findingId)
                .filter(f -> sessionId.equals(f.getSessionId()))
                .orElseThrow(() -> new NoSuchElementException("审查发现不存在"));
        if (expectedVersion != finding.getDecisionVersion()) throw new IllegalStateException("此建议已被更新，请刷新后再处理");
        ReviewSession session = sessionRepo.findById(sessionId)
                .orElseThrow(() -> new NoSuchElementException("审查报告不存在"));
        if (!"COMPLETED".equals(session.getStatus())) throw new IllegalStateException("该审查尚未完成，暂不能处理建议");
        finding.setDecision(decision);
        finding.setDecisionReason(decision.equals("PENDING") ? null : note);
        finding.setDecidedAt(decision.equals("PENDING") ? null : LocalDateTime.now());
        return findingRepo.saveAndFlush(finding);
    }

    @Override
    @Transactional
    public boolean createSessionIfAbsent(String sessionId, String projectId, String anchorClass, String anchorMethod,
                                         String strategy, String model, String summary, String status, String commitId, String tag) {
        if (sessionRepo.existsById(sessionId)) return false;
        ReviewSession session = new ReviewSession();
        session.setId(sessionId);
        session.setProjectId(projectId);
        session.setAnchorClass(anchorClass);
        session.setAnchorMethod(anchorMethod);
        session.setStrategy(strategy);
        session.setModel(model);
        session.setSummary(bounded(summary));
        session.setStatus(status);
        session.setCommitId(commitId);
        session.setTag(tag);
        // persist (not merge): a concurrent submission of the same id fails on the primary key instead of overwriting.
        entityManager.persist(session);
        entityManager.flush();
        return true;
    }

    @Override
    @Transactional
    public boolean transitionSession(String sessionId, java.util.Collection<String> from, String to, String summary) {
        return (summary == null ? sessionRepo.transitionStatus(sessionId, from, to)
                : sessionRepo.transitionStatus(sessionId, from, to, bounded(summary))) > 0;
    }

    @Override
    @Transactional
    public int failInterruptedSessions(String summary, LocalDateTime startedAt) {
        return sessionRepo.failInterrupted(bounded(summary), startedAt);
    }

    private static String bounded(String summary) {
        return summary == null || summary.length() <= 500 ? summary : summary.substring(0, 500);
    }

    @Override
    public List<ReviewSession> getSessionsByChangeTask(Long changeReviewTaskId) {
        return sessionRepo.findByChangeReviewTaskIdOrderByCreatedAtAsc(changeReviewTaskId);
    }

    @Override
    public void recordKnowledge(ProjectKnowledge knowledge) {
        knowledgeRepo.save(knowledge);
    }

    @Override
    public List<ProjectKnowledge> getActiveKnowledge(String projectId) {
        return knowledgeRepo.findByProjectIdAndStatusIn(
                projectId,
                List.of(KnowledgeStatus.ESTABLISHED, KnowledgeStatus.CONFIRMED, KnowledgeStatus.TENTATIVE));
    }

    @Override
    public List<ProjectKnowledge> getKnowledgeByType(String projectId, KnowledgeType type) {
        return knowledgeRepo.findByProjectIdAndKnowledgeType(projectId, type);
    }
}
