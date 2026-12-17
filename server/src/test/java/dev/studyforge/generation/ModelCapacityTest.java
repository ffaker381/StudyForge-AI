package dev.studyforge.generation;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

import com.fasterxml.jackson.databind.ObjectMapper;
import dev.studyforge.ops.ForgeMetrics;
import dev.studyforge.task.Tasks;
import java.time.*;
import java.util.concurrent.*;
import org.junit.jupiter.api.Test;

class ModelCapacityTest {
    @Test
    void contendedCapacityDoesNotReserveBudgetOrLeakPermits() throws Exception {
        var budget = mock(CallBudget.class);
        var metrics = mock(ForgeMetrics.class);
        var task = mock(Tasks.Claim.class);
        var client =
                new AgentClient(
                        new ObjectMapper(),
                        budget,
                        metrics,
                        "openai",
                        "fake",
                        "test",
                        "http://127.0.0.1:1",
                        1,
                        1);
        var entered = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        doAnswer(
                        c -> {
                            entered.countDown();
                            release.await(8, TimeUnit.SECONDS);
                            throw new CallBudget.Exhausted();
                        })
                .when(budget)
                .reserve(any(), anyInt());
        Runnable request = () -> client.run(task, "QUIZ", "", 1, String.class, () -> "");
        try (var pool = Executors.newVirtualThreadPerTaskExecutor()) {
            var first = pool.submit(request);
            try {
                assertThat(entered.await(3, TimeUnit.SECONDS)).isTrue();
                assertThatThrownBy(request::run)
                        .isInstanceOf(AgentClient.ModelFailure.class)
                        .hasFieldOrPropertyWithValue("code", "BUSY");
                when(budget.deadline(anyLong()))
                        .thenReturn(LocalDateTime.now(ZoneOffset.UTC).minusSeconds(1));
                assertThatThrownBy(request::run).hasFieldOrPropertyWithValue("code", "DEADLINE");
                Thread.currentThread().interrupt();
                try {
                    assertThatThrownBy(request::run)
                            .hasFieldOrPropertyWithValue("code", "INTERRUPTED");
                } finally {
                    assertThat(Thread.interrupted()).isTrue();
                }
                verify(budget, times(1)).reserve(any(), anyInt());
                verify(metrics).admission("BUSY");
            } finally {
                release.countDown();
            }
            assertThatThrownBy(first::get).hasCauseInstanceOf(CallBudget.Exhausted.class);
            assertThatThrownBy(request::run).isInstanceOf(CallBudget.Exhausted.class);
            verify(budget, times(2)).reserve(any(), anyInt());
            verify(budget, never()).settle(anyLong(), anyInt(), any());
        }
    }
}
