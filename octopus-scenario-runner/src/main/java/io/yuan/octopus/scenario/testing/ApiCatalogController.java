package io.yuan.octopus.scenario.testing;

import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/business-testing/catalog")
public class ApiCatalogController {
    private final ApiCatalogDetailService service;
    public ApiCatalogController(ApiCatalogDetailService service) { this.service = service; }
    @PostMapping("/detail")
    public ApiCatalogDetailService.Detail detail(@RequestBody ApiCatalogDetailService.Request request) {
        return service.detail(request);
    }
}
