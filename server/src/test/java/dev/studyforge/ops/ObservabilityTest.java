package dev.studyforge.ops;

import static org.assertj.core.api.Assertions.*;

import io.micrometer.prometheusmetrics.*;
import java.util.concurrent.Executors;
import org.junit.jupiter.api.Test;
import org.slf4j.MDC;

class ObservabilityTest {
    @Test
    void noContextLeaksThroughReusedThreadAfterException() throws Exception {
        try (var pool = Executors.newSingleThreadExecutor()) {
            var job =
                    pool.submit(
                            () -> {
                                try (var scope = TraceScope.task("original", 8, 9, "PLAN")) {
                                    try (var nested = TraceScope.request()) {
                                        assertThat(MDC.get("taskId")).isNull();
                                    }
                                    assertThat(TraceScope.id()).isEqualTo("original");
                                    throw new IllegalStateException();
                                }
                            });
            assertThatThrownBy(job::get).hasCauseInstanceOf(IllegalStateException.class);
            assertThat(pool.submit(MDC::getCopyOfContextMap).get()).isNullOrEmpty();
        }
    }

    @Test
    void blankSecretDisablesScrapeAndLabelsAreBounded() {
        var registry = new PrometheusMeterRegistry(PrometheusConfig.DEFAULT);
        try {
            var api = new MetricsController(registry, " ");
            assertThat(api.scrape("Bearer ").getStatusCode().value()).isEqualTo(404);
            var metrics = new ForgeMetrics(registry);
            metrics.model("private-role", "private-body", 100, -1, 0);
            metrics.model("CRITIC", "CIRCUIT_OPEN", 0, -1, 0);
            metrics.stage("private-phase", "private-outcome", 20);
            metrics.failure("PLAN", "MODEL_private-status", false);
            assertThat(registry.scrape())
                    .doesNotContain("private")
                    .contains("OTHER", "ERROR", "studyforge_model_blocked_total");
        } finally {
            registry.close();
        }
    }

    @Test
    void samplesOverdueItemsAndSeparatesSuspendedCleanup() {
        var source =
                new org.springframework.jdbc.datasource.SingleConnectionDataSource(
                        "jdbc:h2:mem:", "sa", "", true);
        var meters = new io.micrometer.core.instrument.simple.SimpleMeterRegistry();
        try {
            var db = new org.springframework.jdbc.core.JdbcTemplate(source);
            db.execute(
                    "CREATE TABLE sub_task(status VARCHAR,lease_until TIMESTAMP,task_type VARCHAR,retry_count INT DEFAULT 0,next_run_at TIMESTAMP)");
            db.execute("CREATE TABLE object_intent(status VARCHAR,due_at TIMESTAMP)");
            db.execute(
                    """
                    INSERT INTO sub_task(status,lease_until,task_type) VALUES ('RUNNING','2020-01-01','PLAN'),('RUNNING','2020-01-01','INDEX'),
                        ('RUNNING','2999-01-01','PLAN'),('FAILED','2020-01-01','PLAN')
                    """);
            db.execute(
                    """
                    INSERT INTO object_intent VALUES ('OPEN','2020-01-01'),('READY','2020-01-01'),
                        ('FAILED','2020-01-01'),('RUNNING','2999-01-01')
                    """);
            db.execute(
                    "INSERT INTO sub_task(status,task_type,retry_count,next_run_at) VALUES ('RETRY_WAIT','INDEX',5,'2999-01-01'),('PENDING','PLAN',0,'2020-01-01')");
            var sampler = new BacklogMetrics(db, meters);
            sampler.sample();
            assertThat(meters.get("studyforge.index.stalled").gauge().value()).isOne();
            assertThat(meters.get("studyforge.dispatch.overdue").gauge().value()).isOne();
            assertThat(meters.get("studyforge.leases.expired").gauge().value()).isOne();
            assertThat(meters.get("studyforge.cleanup.due").gauge().value()).isEqualTo(2);
            assertThat(meters.get("studyforge.cleanup.failed").gauge().value()).isOne();
            assertThat(meters.get("studyforge.backlog.sample.timestamp.seconds").gauge().value())
                    .isPositive();
            db.execute("DELETE FROM object_intent");
            sampler.sample();
            assertThat(meters.get("studyforge.cleanup.due").gauge().value()).isZero();
        } finally {
            meters.close();
            source.destroy();
        }
    }
}
