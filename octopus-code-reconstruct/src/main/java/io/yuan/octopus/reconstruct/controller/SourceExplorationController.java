package io.yuan.octopus.reconstruct.controller;

import io.yuan.octopus.infra.common.Result;
import io.yuan.octopus.infra.common.SourceExploration.*;
import io.yuan.octopus.reconstruct.service.SourceExplorationService;
import org.springframework.web.bind.annotation.*;
import org.springframework.http.ResponseEntity;

@RestController
@RequestMapping("/api/source/explore")
public class SourceExplorationController {
    private final SourceExplorationService service;
    public SourceExplorationController(SourceExplorationService service){this.service=service;}
    @PostMapping("/tree") public Result<Tree> tree(@RequestBody Target target){return Result.success(service.tree(target));}
    @PostMapping("/search") public Result<Search> search(@RequestBody Target target){return Result.success(service.search(target));}
    @PostMapping("/file") public Result<File> file(@RequestBody Target target){return Result.success(service.read(target));}
    @ExceptionHandler(IllegalArgumentException.class) public ResponseEntity<Result<Object>> invalid(IllegalArgumentException e){return ResponseEntity.badRequest().body(Result.error(400,e.getMessage()));}
}
