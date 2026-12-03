package io.yuan.octopus.scenario.testing;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import java.util.Map;
import org.junit.jupiter.api.Test;

class BusinessTestingReviewerTest {
    final BusinessKnowledgeStore store = mock(BusinessKnowledgeStore.class);
    final ScenarioPlanner planner = mock(ScenarioPlanner.class);
    final Map<String, Object> decision = Map.of("expectedHash", "hash", "accept", false);

    BusinessTestingController controller(String reviewer) {
        return new BusinessTestingController(store, null, planner, null, null, null, null, null, null, reviewer);
    }

    @Test void configuredLocalIdentityIsRecorded() {
        controller("local-console").decision("flow", 1, decision, null);
        verify(store).decide("flow", 1, "hash", "local-console", false);
    }

    @Test void requestBodyCannotOverrideServerReviewer() {
        assertThrows(IllegalArgumentException.class, () -> controller("local-console").decision("flow", 1,
                Map.of("expectedHash", "hash", "accept", false, "reviewer", "spoofed"), null));
        verifyNoInteractions(store, planner);
    }

    @Test void authenticatedPrincipalTakesPrecedenceOverLocalConfiguration() {
        controller("local-console").decision("flow", 1, decision, () -> "authenticated-user");
        verify(store).decide("flow", 1, "hash", "authenticated-user", false);
    }

    @Test void missingIdentityStopsBeforeValidationAndPersistence() {
        var error = assertThrows(IllegalArgumentException.class, () -> controller("").decision("flow", 1,
                Map.of("expectedHash", "hash", "accept", true), null));
        assertEquals(BusinessKnowledgeStore.REVIEWER_REQUIRED, error.getMessage());
        verifyNoInteractions(store, planner);
    }

    @Test void blankAuthenticatedIdentityCannotFallBackToConfiguredReviewer() {
        assertThrows(IllegalArgumentException.class, () -> controller("local-console").decision("flow", 1, decision, () -> " "));
        verifyNoInteractions(store, planner);
    }
}
