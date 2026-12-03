package io.yuan.octopus.review.controller;

import io.yuan.octopus.infra.memory.model.ReviewFinding;
import io.yuan.octopus.infra.memory.service.MemoryManager;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.http.MediaType;
import java.util.NoSuchElementException;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

class MemoryControllerTest {
    final MemoryManager memory = mock(MemoryManager.class);
    MockMvc mvc;
    final String url = "/api/memory/sessions/report/findings/7/decision";
    @BeforeEach void setup() { mvc = MockMvcBuilders.standaloneSetup(new MemoryController(memory)).build(); }
    @Test void missingVersionIsBadRequestBeforeMutation() throws Exception {
        mvc.perform(put(url).contentType(MediaType.APPLICATION_JSON).content("{\"decision\":\"ACCEPTED\"}"))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.message").value("缺少有效的建议版本"));
        verifyNoInteractions(memory);
    }
    @Test void conflictKeepsHttpStatusAndUsefulMessage() throws Exception {
        when(memory.decideFinding("report", 7, "ACCEPTED", "", 0)).thenThrow(new IllegalStateException("stale"));
        mvc.perform(put(url).contentType(MediaType.APPLICATION_JSON).content("{\"decision\":\"ACCEPTED\",\"reason\":\"\",\"expectedVersion\":0}"))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.message").exists());
    }
    @Test void anotherReportsFindingIsNotFound() throws Exception {
        when(memory.decideFinding("report", 7, "ACCEPTED", "", 0)).thenThrow(new NoSuchElementException("审查发现不存在"));
        mvc.perform(put(url).contentType(MediaType.APPLICATION_JSON).content("{\"decision\":\"ACCEPTED\",\"reason\":\"\",\"expectedVersion\":0}"))
                .andExpect(status().isNotFound());
    }
    @Test void persistsDecisionAndReturnsServerVersion() throws Exception {
        ReviewFinding result = new ReviewFinding(); result.setId(7L); result.setDecision("ACCEPTED"); result.setDecisionVersion(1);
        when(memory.decideFinding("report", 7, "ACCEPTED", "", 0)).thenReturn(result);
        mvc.perform(put(url).contentType(MediaType.APPLICATION_JSON).content("{\"decision\":\"ACCEPTED\",\"reason\":\"\",\"expectedVersion\":0}"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.decisionVersion").value(1)).andExpect(jsonPath("$.data.decision").value("ACCEPTED"));
    }
}
