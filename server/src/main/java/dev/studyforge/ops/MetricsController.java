package dev.studyforge.ops;

import io.micrometer.prometheusmetrics.PrometheusMeterRegistry;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.*;
import org.springframework.web.bind.annotation.*;

@RestController
class MetricsController {
    private final PrometheusMeterRegistry registry;
    private final byte[] expected;

    MetricsController(
            PrometheusMeterRegistry registry, @Value("${studyforge.metrics.token:}") String token) {
        this.registry = registry;
        expected = token.isBlank() ? null : ("Bearer " + token).getBytes(StandardCharsets.UTF_8);
    }

    @GetMapping("/ops/prometheus")
    ResponseEntity<String> scrape(
            @RequestHeader(value = "Authorization", defaultValue = "") String auth) {
        if (expected == null) return ResponseEntity.notFound().build();
        if (!MessageDigest.isEqual(expected, auth.getBytes(StandardCharsets.UTF_8)))
            return ResponseEntity.status(401)
                    .header(HttpHeaders.WWW_AUTHENTICATE, "Bearer")
                    .build();
        return ResponseEntity.ok()
                .cacheControl(CacheControl.noStore())
                .contentType(MediaType.parseMediaType("text/plain;version=0.0.4;charset=utf-8"))
                .body(registry.scrape());
    }
}
