package dev.studyforge.generation;

import static org.assertj.core.api.Assertions.*;

import java.time.Duration;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.Test;

class ModelCircuitTest {
    @Test
    void onlyOneProbeAndStaleSuccessCannotCloseCircuit() {
        var time = new AtomicLong();
        var c = new ModelCircuit(time::get, 3, Duration.ofSeconds(5));
        var stale = c.enter();
        for (String failure : new String[] {"HTTP_429", "HTTP_503", "TIMEOUT"})
            c.finish(c.enter(), failure);
        c.finish(stale, "OK");
        assertThatThrownBy(c::enter).isInstanceOf(AgentClient.ModelFailure.class);
        time.addAndGet(5_000_000_000L);
        var probe = c.enter();
        assertThatThrownBy(c::enter).isInstanceOf(AgentClient.ModelFailure.class);
        c.finish(probe, "CALL_FAILED");
        assertThatThrownBy(c::enter).isInstanceOf(AgentClient.ModelFailure.class);
        time.addAndGet(5_000_000_000L);
        c.finish(c.enter(), "NOT_SENT");
        c.finish(c.enter(), "OK");
        assertThatCode(c::enter).doesNotThrowAnyException();
    }

    @Test
    void authenticationAndMalformedContentDoNotTripTransportBreaker() {
        var c = new ModelCircuit();
        for (String code :
                new String[] {
                    "HTTP_401", "INVALID_SCHEMA", "INVALID_JSON", "HTTP_403", "HTTP_429", "TIMEOUT"
                }) c.finish(c.enter(), code);
        assertThatCode(c::enter).doesNotThrowAnyException();
    }
}
