package io.yuan.octopus.controller;
import io.yuan.octopus.infra.common.Result;
import io.yuan.octopus.service.RepositoryExplorationService;
import org.springframework.web.bind.annotation.*;
@RestController @RequestMapping("/api/query/repository-exploration")
public class RepositoryExplorationController {
    private final RepositoryExplorationService service;
    public RepositoryExplorationController(RepositoryExplorationService service){this.service=service;}
    @org.springframework.beans.factory.annotation.Autowired private io.yuan.octopus.service.RepositorySymbolService symbols;
    @PostMapping("/symbols") public Result<?> symbols(@RequestBody RepositoryExplorationService.ExploreRequest request){return Result.success(symbols.symbols(request));}
    @PostMapping("/references") public Result<?> references(@RequestBody RepositoryExplorationService.ExploreRequest request){return Result.success(symbols.references(request));}
    @GetMapping public Result<?> inventory(@RequestParam String key,@RequestParam String branch,@RequestParam String commitId,@RequestParam(required=false) String environment){return Result.success(service.inventory(key,branch,commitId,environment));}
    @PostMapping("/tree") public Result<?> tree(@RequestBody RepositoryExplorationService.ExploreRequest request){return Result.success(service.tree(request));}
    @PostMapping("/search") public Result<?> search(@RequestBody RepositoryExplorationService.ExploreRequest request){return Result.success(service.search(request));}
    @PostMapping("/file") public Result<?> file(@RequestBody RepositoryExplorationService.ExploreRequest request){return Result.success(service.readFile(request));}
    @PostMapping("/read") public Result<?> read(@RequestBody RepositoryExplorationService.ReadRequest request){return Result.success(service.read(request));}
    @PostMapping("/read-methods") public Result<?> readMethods(@RequestBody RepositoryExplorationService.MethodRequest request){return Result.success(service.readMethods(request));}
}
