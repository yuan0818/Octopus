package io.yuan.octopus.scenario.testing;

import java.util.Map;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import static io.yuan.octopus.scenario.testing.TestingJson.read;

@RestController
@RequestMapping("/api/business-testing/cases")
public class CaseLibraryController {
    private final CaseLibraryService library;
    public CaseLibraryController(CaseLibraryService library){this.library=library;}
    @GetMapping public CaseLibraryService.Page list(@RequestParam(defaultValue="") String search,@RequestParam(defaultValue="") String project,
            @RequestParam(defaultValue="") String api,@RequestParam(defaultValue="") String category,@RequestParam(defaultValue="") String status,
            @RequestParam(defaultValue="1") int page,@RequestParam(defaultValue="20") int size) {return library.list(search,project,api,category,status,page,size);}
    @GetMapping("/suggestions") public Object suggestions(){return library.suggestions();}
    @GetMapping("/suggestions/{taskId}/comparison") public Object preview(@PathVariable String taskId){return library.preview(taskId);}
    @PostMapping("/suggestions/{taskId}/adopt") public Object adopt(@PathVariable String taskId,@RequestBody Map<String,Object> body){return library.adopt(taskId,read(body,CaseLibraryService.Adopt.class));}
    @GetMapping("/{flowId}/{pointId}") public Object detail(@PathVariable String flowId,@PathVariable String pointId,@RequestParam(required=false) Integer revision){return library.detail(flowId,pointId,revision);}
    @ExceptionHandler(IllegalArgumentException.class) public ResponseEntity<?> invalid(IllegalArgumentException e){return ResponseEntity.badRequest().body(Map.of("message",e.getMessage()));}
    @ExceptionHandler(RunSubmissionStore.Conflict.class) public ResponseEntity<?> conflict(RunSubmissionStore.Conflict e){return ResponseEntity.status(409).body(Map.of("message",e.getMessage()));}
}
