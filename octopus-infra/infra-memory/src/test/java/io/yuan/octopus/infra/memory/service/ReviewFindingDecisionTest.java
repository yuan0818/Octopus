package io.yuan.octopus.infra.memory.service;

import io.yuan.octopus.infra.memory.model.*;
import io.yuan.octopus.infra.memory.repository.*;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import java.util.Optional;
import java.util.NoSuchElementException;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.mockito.ArgumentMatchers.any;

class ReviewFindingDecisionTest {
    final ReviewFindingRepository findings = mock(ReviewFindingRepository.class);
    final ReviewSessionRepository sessions = mock(ReviewSessionRepository.class);
    final MemoryManagerImpl memory = new MemoryManagerImpl(mock(ProjectKnowledgeRepository.class), findings, sessions);
    ReviewFinding finding; ReviewSession session;
    @BeforeEach void setup() {
        finding = new ReviewFinding(); finding.setId(7L); finding.setSessionId("review-A"); finding.setFindingText("重复扣款"); finding.setPassed(false); finding.setDecisionVersion(3);
        session = new ReviewSession(); session.setId("review-A"); session.setStatus("COMPLETED"); session.setFullReport("immutable report");
        when(findings.findById(7L)).thenReturn(Optional.of(finding)); when(sessions.findById("review-A")).thenReturn(Optional.of(session));
        when(findings.saveAndFlush(any())).thenAnswer(invocation -> invocation.getArgument(0));
    }
    @Test void acceptancePreservesModelEvidenceAndReport() {
        assertEquals("PENDING", finding.getDecision());
        memory.decideFinding("review-A", 7, "ACCEPTED", "", 3);
        assertEquals("ACCEPTED", finding.getDecision()); assertNotNull(finding.getDecidedAt());
        assertFalse(finding.getPassed()); assertEquals("重复扣款", finding.getFindingText()); assertEquals("immutable report", session.getFullReport());
        verify(sessions, never()).save(any());
    }
    @Test void rejectionPersistsReasonAndUndoRestoresPending() {
        memory.decideFinding("review-A", 7, "REJECTED", " 已有保护 ", 3);
        assertEquals("已有保护", finding.getDecisionReason());
        memory.decideFinding("review-A", 7, "PENDING", "ignored", 3);
        assertEquals("PENDING", finding.getDecision()); assertNull(finding.getDecisionReason()); assertNull(finding.getDecidedAt());
    }
    @Test void invalidOrEmptyDecisionsAreRejectedBeforeWriting() {
        assertThrows(IllegalArgumentException.class, () -> memory.decideFinding("review-A", 7, "FIXED", "", 3));
        assertThrows(IllegalArgumentException.class, () -> memory.decideFinding("review-A", 7, null, "", 3));
        assertThrows(IllegalArgumentException.class, () -> memory.decideFinding("review-A", 7, "REJECTED", "  ", 3));
        assertThrows(IllegalArgumentException.class, () -> memory.decideFinding("review-A", 7, "ACCEPTED", "x".repeat(2001), 3));
        verify(findings, never()).saveAndFlush(any());
    }
    @Test void staleVersionsCannotOverwriteAnotherDecision() {
        assertThrows(IllegalStateException.class, () -> memory.decideFinding("review-A", 7, "ACCEPTED", "", 2));
        verify(findings, never()).saveAndFlush(any());
    }
    @Test void findingMustBelongToRequestedReport() {
        assertThrows(NoSuchElementException.class, () -> memory.decideFinding("review-B", 7, "ACCEPTED", "", 3));
        assertThrows(NoSuchElementException.class, () -> memory.decideFinding("review-A", 99, "ACCEPTED", "", 0));
        verify(findings, never()).saveAndFlush(any());
    }
    @Test void incompleteReportsCannotBeProcessed() {
        session.setStatus("IN_PROGRESS");
        assertThrows(IllegalStateException.class, () -> memory.decideFinding("review-A", 7, "ACCEPTED", "", 3));
        verify(findings, never()).saveAndFlush(any());
    }
}
