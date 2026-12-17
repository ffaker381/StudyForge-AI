package dev.studyforge.infrastructure;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;

class ReadinessTest {
    @Test
    void transientFailureAndStaleSampleAreUnavailableWithoutDisclosingDetails() throws Exception {
        var db = mock(JdbcTemplate.class);
        var objects = mock(ObjectStore.class);
        var delivery = mock(DeliveryProbe.class);
        var nanos = new AtomicLong();
        when(db.queryForObject("SELECT 1", Integer.class)).thenReturn(1);
        when(objects.ready()).thenReturn(true);
        when(delivery.reachable())
                .thenReturn(true)
                .thenThrow(new IllegalStateException("secret"))
                .thenReturn(true);
        var probe = new Readiness(db, delivery, objects, nanos::get);
        var api = new HealthController(probe);
        assertThat(api.live()).isEqualTo("UP");
        assertThat(api.ready().getStatusCode().value()).isEqualTo(503);
        verifyNoInteractions(db, delivery, objects);
        probe.sample();
        assertThat(api.ready().getStatusCode().value()).isEqualTo(200);
        probe.sample();
        assertThat(api.ready().getBody()).isEqualTo("UNAVAILABLE");
        probe.sample();
        assertThat(probe.ready()).isTrue();
        nanos.addAndGet(java.time.Duration.ofSeconds(31).toNanos());
        assertThat(probe.ready()).isFalse();
        when(objects.ready()).thenReturn(false);
        probe.sample();
        assertThat(probe.ready()).isFalse();
        assertThat(api.live()).isEqualTo("UP");
    }
}
