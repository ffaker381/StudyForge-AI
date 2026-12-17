package dev.studyforge.generation;

import java.time.Duration;
import java.util.function.LongSupplier;

/**
 * One circuit per configured client. Epochs fence responses that predate the latest state change.
 */
@lombok.extern.slf4j.Slf4j
final class ModelCircuit {
    private final LongSupplier nanos;
    private final long cooldown;
    private final int threshold;
    private long epoch, openedAt;
    private int consecutive;
    private boolean open, probing;

    ModelCircuit() {
        this(System::nanoTime, 3, Duration.ofSeconds(5));
    }

    ModelCircuit(LongSupplier nanos, int threshold, Duration cooldown) {
        this.nanos = nanos;
        this.threshold = threshold;
        this.cooldown = cooldown.toNanos();
    }

    synchronized long enter() {
        if (open) {
            if (probing || nanos.getAsLong() - openedAt < cooldown)
                throw new AgentClient.ModelFailure("CIRCUIT_OPEN", false, "模型服务连续异常，暂缓请求，稍后探测恢复");
            probing = true;
            log.info("Model circuit probing recovery");
        }
        return epoch;
    }

    synchronized void finish(long ticket, String code) {
        if (ticket != epoch) return;
        boolean temporary =
                code.equals("TIMEOUT")
                        || code.equals("CALL_FAILED")
                        || code.equals("HTTP_408")
                        || code.equals("HTTP_429")
                        || code.matches("HTTP_5[0-9]{2}");
        if (temporary) {
            if (probing || ++consecutive >= threshold) {
                log.warn(
                        "Model circuit opened after {}. Pausing requests for {} ms",
                        code,
                        Duration.ofNanos(cooldown).toMillis());
                open = true;
                openedAt = nanos.getAsLong();
                epoch++;
            }
        } else if (!code.equals("NOT_SENT")
                && !code.equals("INTERRUPTED")
                && !code.equals("DEADLINE")) {
            // Authentication and schema errors are surfaced separately from transport availability.
            consecutive = 0;
            if (open) {
                epoch++;
                log.info("Model circuit closed after response {}", code);
            }
            open = false;
        }
        probing = false;
    }
}
