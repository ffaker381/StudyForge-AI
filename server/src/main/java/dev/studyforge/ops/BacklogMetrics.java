package dev.studyforge.ops;

import io.micrometer.core.instrument.MeterRegistry;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.concurrent.atomic.AtomicLong;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

@Component
class BacklogMetrics {
    private final JdbcTemplate db;
    private final AtomicLong expired, cleanup, failed, sampled, index, queued;

    BacklogMetrics(JdbcTemplate db, MeterRegistry meters) {
        this.db = db;
        expired = meters.gauge("studyforge.leases.expired", new AtomicLong());
        cleanup = meters.gauge("studyforge.cleanup.due", new AtomicLong());
        failed = meters.gauge("studyforge.cleanup.failed", new AtomicLong());
        index = meters.gauge("studyforge.index.stalled", new AtomicLong());
        queued = meters.gauge("studyforge.dispatch.overdue", new AtomicLong());
        sampled = meters.gauge("studyforge.backlog.sample.timestamp.seconds", new AtomicLong());
    }

    // Scraping never calls JDBC. A stale timestamp distinguishes a failed sample from an empty
    // backlog.
    @Scheduled(fixedDelayString = "${studyforge.metrics.sample-ms:15000}")
    void sample() {
        var now = LocalDateTime.now(ZoneOffset.UTC);
        db.query(
                """
                SELECT (SELECT COUNT(*) FROM sub_task WHERE status='RUNNING' AND lease_until<=? AND task_type<>'INDEX'),
                       (SELECT COUNT(*) FROM object_intent WHERE status IN ('OPEN','READY','RUNNING') AND due_at<=?),
                       (SELECT COUNT(*) FROM object_intent WHERE status='FAILED'),
                       (SELECT COUNT(*) FROM sub_task WHERE task_type='INDEX' AND retry_count>=5 AND status<>'SUCCEEDED'),
                       (SELECT COUNT(*) FROM sub_task WHERE task_type<>'INDEX' AND status IN ('PENDING','RETRY_WAIT')
                           AND next_run_at<=? )
                """,
                rs -> {
                    expired.set(rs.getLong(1));
                    cleanup.set(rs.getLong(2));
                    failed.set(rs.getLong(3));
                    index.set(rs.getLong(4));
                    queued.set(rs.getLong(5));
                    sampled.set(now.toEpochSecond(ZoneOffset.UTC));
                },
                now,
                now,
                now.minusSeconds(30));
    }
}
