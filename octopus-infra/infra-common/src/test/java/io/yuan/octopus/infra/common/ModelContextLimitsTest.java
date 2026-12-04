package io.yuan.octopus.infra.common;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class ModelContextLimitsTest {
    @Test void supportedWindowsReserveOutputAndPromptSpaceIndependently() {
        for (int window : new int[]{256000, 512000, 1000000, 131072}) {
            var budget = ModelContextLimits.budget(window, 32768);
            assertEquals(window - 32768 - window / 10, budget.inputTokens());
            assertEquals(32768, budget.outputTokens());
            assertTrue(budget.inputTokens() > 0);
        }
        assertEquals(256000, ModelContextLimits.budget(null, null).contextWindowTokens());
        assertTrue(ModelContextLimits.budget(8192, null).inputTokens() > 0);
    }
    @Test void invalidWindowsAndOutputReservationsAreRejected() {
        for (int window : new int[]{0, 8191, 16000001})
            assertThrows(IllegalArgumentException.class, () -> ModelContextLimits.budget(window, 1024));
        for (int output : new int[]{0, -1, 256000, Integer.MAX_VALUE})
            assertThrows(IllegalArgumentException.class, () -> ModelContextLimits.budget(256000, output));
    }
    @Test void estimatesCountUnicodeCodepointsAndJsonEscaping() {
        assertEquals(0, ModelContextLimits.estimateTokens(null));
        assertEquals(5, ModelContextLimits.estimateTokens("abc中文"));
        assertEquals(2, ModelContextLimits.estimateTokens("😀"));
        assertTrue(ModelContextLimits.estimateJsonTokens("<&>") > ModelContextLimits.estimateTokens("<&>"));
    }
}
