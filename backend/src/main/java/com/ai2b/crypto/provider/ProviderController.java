package com.ai2b.crypto.provider;

import java.util.List;
import java.util.Map;

import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

@RestController
@RequestMapping("/api/v1/market-providers")
class ProviderController {
    private final ProviderService service;

    ProviderController(ProviderService service) {
        this.service = service;
    }

    @GetMapping
    ProviderService.Overview overview(@RequestParam(defaultValue = "false") boolean summary) {
        return service.overview(summary);
    }

    @GetMapping("/scan")
    ProviderService.ScanView scan() {
        return service.scanView();
    }

    @PutMapping("/scan")
    ProviderService.ScanView saveScan(@RequestBody ScanWatchlist.Config update) {
        return service.saveScan(update);
    }

    @GetMapping("/scan/markets")
    List<ProviderService.Market> searchMarkets(@RequestParam(defaultValue = "") String q) {
        return service.searchMarkets(q);
    }

    @ExceptionHandler(ResponseStatusException.class)
    ResponseEntity<Map<String, String>> error(ResponseStatusException error) {
        return ResponseEntity.status(error.getStatusCode()).body(Map.of("message", error.getReason()));
    }
}
