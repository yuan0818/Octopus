package io.yuan.octopus.scenario.testing;

import java.util.*;
import org.springframework.web.bind.annotation.*;

@RestController @RequestMapping("/api/business-testing/requirements")
public class RequirementController {
    private final RequirementStore store;private final RequirementService service;
    public RequirementController(RequirementStore store,RequirementService service){this.store=store;this.service=service;}
    @GetMapping public List<Requirements.Version> list(@RequestParam String repositoryKey){return store.list(repositoryKey);}
    @GetMapping("/{id}") public Requirements.Version get(@PathVariable String id,@RequestParam(required=false) Integer revision){return store.get(id,revision);}
    @PostMapping public Requirements.Version save(@RequestBody Requirements.Save request){return service.save(request);}
    @PostMapping("/{id}/recommend") public RequirementService.Suggestions recommend(@PathVariable String id,@RequestBody RequirementService.Recommend request){return service.recommend(id,request);}
    @GetMapping("/{id}/impact") public List<Map<String,Object>> impact(@PathVariable String id){return service.impact(id);}
}
