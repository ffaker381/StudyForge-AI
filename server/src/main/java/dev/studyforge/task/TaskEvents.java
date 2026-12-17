package dev.studyforge.task;

import dev.studyforge.ops.ForgeMetrics;
import dev.studyforge.ops.TraceScope;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import org.springframework.transaction.event.TransactionalEventListener;

@Component
@RequiredArgsConstructor
@Slf4j
class TaskEvents {
    private final ForgeMetrics metrics;

    @TransactionalEventListener
    void started(TaskRecovery.Started event) {
        log.info("run started project={} trace={}", event.project(), event.trace());
    }

    @TransactionalEventListener
    void failed(TaskRecovery.Failed event) {
        try (var scope =
                TraceScope.task(event.trace(), event.project(), event.task(), event.phase())) {
            metrics.failure(event.phase(), event.code(), event.retry());
            log.warn(
                    "task failure code={} next={}", event.code(), event.retry() ? "retry" : "stop");
        }
    }

    @TransactionalEventListener
    void replayed(TaskRecovery.Replayed event) {
        log.info(
                "manual replay task={} previousTrace={} newTrace={}",
                event.task(),
                event.previous(),
                event.trace());
    }
}
