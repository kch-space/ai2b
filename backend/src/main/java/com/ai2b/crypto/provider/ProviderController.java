package com.ai2b.crypto.provider;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.bind.annotation.RequestParam;

@RestController
class ProviderController {
    private final ProviderService service;

    ProviderController(ProviderService service) {
        this.service = service;
    }

    @GetMapping("/api/v1/market-providers")
    ProviderService.Overview overview(@RequestParam(defaultValue = "false") boolean summary) {
        return service.overview(summary);
    }
}
