package io.yuan.octopus.scenario.testing;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;
@RestController
@RequestMapping("/api/business-testing/ordered-flows")
public class OrderedFlowPlanningController {
    private final OrderedFlowPlanningService service;
    public OrderedFlowPlanningController(OrderedFlowPlanningService service) {this.service=service;}
    @PostMapping("/plan") public OrderedFlowPlanningService.Candidate plan(@RequestBody OrderedFlowPlanningService.Request request) { return service.generate(request); }
    @PostMapping(value="/documents",consumes="multipart/form-data")
    public PlanningDocuments.Document document(@RequestParam("file") MultipartFile file) { return PlanningDocuments.extract(file); }
}
