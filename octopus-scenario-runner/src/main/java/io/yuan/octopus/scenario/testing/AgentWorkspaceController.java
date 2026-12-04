package io.yuan.octopus.scenario.testing;

import static io.yuan.octopus.scenario.testing.AgentWorkspaceModel.*;
import java.util.*;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/business-testing/agent")
public class AgentWorkspaceController {
    private final AgentWorkspaceService service;
    private final AgentWorkspaceStore store;
    public AgentWorkspaceController(AgentWorkspaceService service,AgentWorkspaceStore store) {this.service=service;this.store=store;}
    @GetMapping("/skills") public List<io.yuan.octopus.infra.common.AgentCapability> skills() {return service.skills();}
    @GetMapping("/sessions") public List<Summary> sessions(@RequestParam(defaultValue="false") boolean archived,@RequestParam(defaultValue="0") int page) {return store.list(archived,page);}
    @PostMapping("/sessions") public Session create(@RequestBody Create request) {return service.create(request);}
    @GetMapping("/sessions/{id}") public Session session(@PathVariable String id) {return service.get(id);}
    @PostMapping("/sessions/{id}/messages") public Session send(@PathVariable String id,@RequestBody Send request) {return service.send(id,request);}
    @PostMapping("/sessions/{id}/commands/{command}") public Session command(@PathVariable String id,@PathVariable String command,@RequestBody Command request) {return service.command(id,command,request);}
    @PostMapping("/sessions/{id}/apply") public Session apply(@PathVariable String id,@RequestBody Command request) {return service.apply(id,request.revision(),request.taskId());}
    @GetMapping("/sessions/{id}/memories") public List<Memory> memories(@PathVariable String id,@RequestParam(defaultValue="false") boolean all) {return store.memories(store.get(id).context,all);}
    @PostMapping("/sessions/{id}/memories") public Memory remember(@PathVariable String id,@RequestBody Remember request) {return service.remember(id,request);}
    @PostMapping("/sessions/{id}/memories/{memoryId}/retire") public Map<String,Boolean> retire(@PathVariable String id,@PathVariable String memoryId) {
        store.forget(memoryId,store.get(id).context);return Map.of("retired",true);
    }
}
