package io.yuan.octopus.scenario.testing;

import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

class AgentWorkspaceHttpTest {
    @Test void unknownTasksAndMalformedBodiesAreClientErrorsWithoutDispatch() throws Exception {
        var service=mock(AgentWorkspaceService.class);var store=mock(AgentWorkspaceStore.class);
        var mvc=MockMvcBuilders.standaloneSetup(new AgentWorkspaceController(service,store))
                .setControllerAdvice(new ContextApiErrors()).build();
        for(String body:new String[]{"{\"builtinTask\":\"SHELL\"}","{","{\"revision\":\"invalid\"}"}) {
            mvc.perform(post("/api/business-testing/agent/sessions/test/messages").contentType(MediaType.APPLICATION_JSON).content(body))
                    .andExpect(status().isBadRequest()).andExpect(jsonPath("$.message").value("请求格式无效，请检查任务类型和字段格式"));
        }
        verifyNoInteractions(service,store);
    }
}
