package dev.studyforge.ops;

import io.micrometer.core.instrument.MeterRegistry;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

/** Only bounded, server-defined dimensions enter the registry. */
@Component
@RequiredArgsConstructor
public class ForgeMetrics {
    private final MeterRegistry meters;
    private static final Set<String> ROLES =
            Set.of("MERGE", "REPLAN", "PLANNER", "CHAPTER", "QUIZ", "CRITIC", "REPAIR");

    private static String stageName(String phase) {
        return switch (phase) {
            case "PARSE", "MERGE", "PLAN", "GENERATE", "VALIDATE", "EXPORT" -> phase;
            default -> "OTHER";
        };
    }

    public void queue(String phase, long millis) {
        meters.timer("studyforge.task.queue", "phase", stageName(phase))
                .record(Math.max(0, millis), TimeUnit.MILLISECONDS);
    }

    public void stage(String phase, String outcome, long nanos) {
        String result =
                switch (outcome) {
                    case "failed", "stale", "success" -> outcome;
                    default -> "other";
                };
        meters.timer("studyforge.task.stage", "phase", stageName(phase), "outcome", result)
                .record(nanos, TimeUnit.NANOSECONDS);
    }

    public void failure(String phase, String code, boolean retry) {
        String reason =
                switch (code) {
                    case "LEASE_EXPIRED",
                            "DEADLINE_EXCEEDED",
                            "BUDGET_EXCEEDED",
                            "INVALID_INPUT",
                            "NO_DELIVERABLE",
                            "DEPENDENCY_UNAVAILABLE",
                            "DATA_CONFLICT",
                            "DATABASE_UNAVAILABLE",
                            "DATABASE_ERROR" ->
                            code;
                    default -> code.startsWith("MODEL_") ? "MODEL" : "EXECUTION";
                };
        meters.counter(
                        "studyforge.task.failures",
                        "phase",
                        stageName(phase),
                        "reason",
                        reason,
                        "next",
                        retry ? "retry" : "stop")
                .increment();
    }

    public void incident(String kind) {
        String reason =
                switch (kind) {
                    case "dispatch", "renew", "recovery", "poison", "delivery", "index" -> kind;
                    default -> "other";
                };
        meters.counter("studyforge.incidents", "kind", reason).increment();
    }

    public void admission(String reason) {
        String outcome =
                switch (reason) {
                    case "BUSY", "DEADLINE", "INTERRUPTED" -> reason;
                    default -> "OTHER";
                };
        meters.counter("studyforge.model.admission.rejected", "reason", outcome).increment();
    }

    public enum Decision {
        RETRIEVAL_OK,
        RETRIEVAL_DEGRADED,
        REPLAN_MODEL,
        REPLAN_LOCAL,
        REPLAN_FALLBACK,
        GOAL_MATCHED,
        GOAL_UNCONFIRMED
    }

    public void decision(Decision outcome) {
        meters.counter("studyforge.review.decisions", "outcome", outcome.name()).increment();
    }

    public void model(String role, String code, long nanos, int input, int output) {
        String step = ROLES.contains(role) ? role : "OTHER";
        String outcome =
                switch (code) {
                    case "OK",
                            "ESTIMATED",
                            "RESERVED",
                            "TIMEOUT",
                            "DEADLINE",
                            "CIRCUIT_OPEN",
                            "HTTP_429",
                            "INTERRUPTED" ->
                            code;
                    case "INVALID_JSON", "INVALID_SCHEMA", "TRUNCATED" -> "INVALID";
                    case "HTTP_401", "HTTP_403" -> "AUTH";
                    default -> "ERROR";
                };
        if ("CIRCUIT_OPEN".equals(code)) {
            meters.counter("studyforge.model.blocked", "role", step).increment();
            return;
        }
        meters.timer("studyforge.model.call", "role", step, "outcome", outcome)
                .record(nanos, TimeUnit.NANOSECONDS);
        if (input >= 0) {
            String basis = "ESTIMATED".equals(code) ? "estimate" : "reported";
            meters.counter("studyforge.model.tokens", "basis", basis, "direction", "input")
                    .increment(input);
            meters.counter("studyforge.model.tokens", "basis", basis, "direction", "output")
                    .increment(output);
        }
    }
}
