package com.grandvista.apigateway.readiness;

import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;
import reactor.core.publisher.Mono;

/** Public, read-only, no parameters: {"ready":true,"services":{"auth":"up",...}}. */
@RestController
public class ReadinessController {

    private final ReadinessService service;

    public ReadinessController(ReadinessService service) {
        this.service = service;
    }

    @GetMapping("/api/readiness")
    public Mono<ResponseEntity<ReadinessService.Snapshot>> readiness() {
        return service.current().map(s -> ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(s));
    }
}
