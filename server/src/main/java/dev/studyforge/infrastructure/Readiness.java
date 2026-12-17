package dev.studyforge.infrastructure;

import io.micrometer.core.instrument.MeterRegistry;
import java.time.Duration;
import java.util.function.LongSupplier;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/** One cached sample per instance. HTTP probes never trigger remote work. */
@Component
@Slf4j
class Readiness {
    private final JdbcTemplate db;
    private final DeliveryProbe delivery;
    private final ObjectStore objects;
    private final LongSupplier nanos;
    private volatile Long lastSuccess;

    @Autowired
    Readiness(JdbcTemplate db, DeliveryProbe delivery, ObjectStore objects, MeterRegistry meters) {
        this(db, delivery, objects, System::nanoTime);
        meters.gauge("studyforge.ready", this, probe -> probe.ready() ? 1 : 0);
    }

    Readiness(JdbcTemplate db, DeliveryProbe delivery, ObjectStore objects, LongSupplier nanos) {
        this.db = db;
        this.delivery = delivery;
        this.objects = objects;
        this.nanos = nanos;
    }

    boolean ready() {
        Long last = lastSuccess;
        return last != null && nanos.getAsLong() - last < Duration.ofSeconds(30).toNanos();
    }

    @Scheduled(fixedDelay = 10000)
    void sample() {
        boolean ok = false;
        String dependency = "database";
        try {
            if (!Integer.valueOf(1).equals(db.queryForObject("SELECT 1", Integer.class))) return;
            dependency = "storage";
            if (!objects.ready()) return;
            dependency = "delivery";
            ok = delivery.reachable();
        } catch (Exception ex) {
            if (ex instanceof InterruptedException) Thread.currentThread().interrupt();
            log.debug(
                    "probe failed dependency={} type={}",
                    dependency,
                    ex.getClass().getSimpleName());
        } finally {
            if (!ok && lastSuccess != null) log.warn("readiness lost dependency={}", dependency);
            lastSuccess = ok ? nanos.getAsLong() : null;
        }
    }
}
