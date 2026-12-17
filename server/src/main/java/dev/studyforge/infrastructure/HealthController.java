package dev.studyforge.infrastructure;

import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

@RestController
@RequiredArgsConstructor
class HealthController {
    private final Readiness readiness;

    @GetMapping("/health")
    String live() {
        return "UP";
    }

    @GetMapping("/ready")
    ResponseEntity<String> ready() {
        return readiness.ready()
                ? ResponseEntity.ok("READY")
                : ResponseEntity.status(503).body("UNAVAILABLE");
    }
}
