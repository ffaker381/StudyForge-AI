package dev.studyforge.task;

import static org.assertj.core.api.Assertions.*;
import static org.awaitility.Awaitility.await;
import static org.mockito.Mockito.*;

import java.time.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.data.redis.connection.lettuce.LettuceConnectionFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

class ProgressStreamsTest {
    private Tasks.Snapshot state(String status, int version) {
        return new Tasks.Snapshot(3, version, status, "PLAN", 0, 1, 0, List.of(), Instant.now());
    }

    @Test
    void oneSharedReadAndSlowSubscriberRetainsOnlyFinalUpdate() throws Exception {
        var tasks = mock(Tasks.class);
        var current = new AtomicReference<>(state("ANALYZING", 0));
        var reads = new AtomicInteger();
        when(tasks.snapshot(1, 3))
                .thenAnswer(
                        i -> {
                            reads.incrementAndGet();
                            return current.get();
                        });
        var progress = new ProgressStreams(tasks);
        var entered = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var slow = mock(SseEmitter.class);
        var fast = mock(SseEmitter.class);
        doNothing()
                .doAnswer(
                        i -> {
                            entered.countDown();
                            release.await(5, TimeUnit.SECONDS);
                            return null;
                        })
                .doNothing()
                .when(slow)
                .send(any(SseEmitter.SseEventBuilder.class));
        progress.attach(1, 3, slow);
        progress.attach(1, 3, fast);
        await().until(() -> reads.get() >= 4);
        int initial = reads.get();
        current.set(state("GENERATING", 1));
        progress.refresh(3);
        assertThat(entered.await(3, TimeUnit.SECONDS)).isTrue();
        verify(fast, timeout(3000).times(2)).send(any(SseEmitter.SseEventBuilder.class));
        assertThat(reads.get()).isEqualTo(initial + 1);
        current.set(state("VALIDATING", 1));
        progress.refresh(3);
        verify(fast, timeout(3000).times(3)).send(any(SseEmitter.SseEventBuilder.class));
        current.set(state("COMPLETED", 1));
        progress.reconcile();
        verify(fast, timeout(3000)).complete();
        release.countDown();
        verify(slow, timeout(3000)).complete();
        verify(slow, times(3)).send(any(SseEmitter.SseEventBuilder.class));
        int last = reads.get();
        progress.reconcile();
        assertThat(reads.get()).isEqualTo(last);
    }

    @Test
    void reconcilesRaceDuringSubscriptionAndSkipsEarlierVersion() throws Exception {
        var tasks = mock(Tasks.class);
        when(tasks.snapshot(1, 3))
                .thenReturn(state("GENERATING", 2), state("COMPLETED", 1), state("COMPLETED", 2));
        var progress = new ProgressStreams(tasks);
        var stream = mock(SseEmitter.class);
        progress.attach(1, 3, stream);
        verify(tasks, timeout(3000).times(2)).snapshot(1, 3);
        progress.refresh(3);
        verify(stream, timeout(3000)).complete();
        verify(tasks, times(3)).snapshot(1, 3);
    }

    @Test
    @EnabledIfEnvironmentVariable(named = "SF_TEST_TRANSPORT", matches = "rocket")
    void redisNotifiesAnotherInstanceWithoutEcho() throws Exception {
        var connection =
                new LettuceConnectionFactory(
                        System.getenv().getOrDefault("REDIS_HOST", "127.0.0.1"),
                        Integer.parseInt(System.getenv().getOrDefault("REDIS_PORT", "16379")));
        connection.afterPropertiesSet();
        var redis = new StringRedisTemplate(connection);
        var namespace = UUID.randomUUID().toString();
        var local = mock(ProgressStreams.class);
        var remote = mock(ProgressStreams.class);
        var a = new ProgressRelay(local, redis, namespace, "rocket");
        var b = new ProgressRelay(remote, redis, namespace, "rocket");
        try {
            a.connect();
            b.connect();
            a.committed(new TaskRecovery.Changed(42));
            verify(remote, timeout(5000)).refresh(42);
            verify(local, times(1)).refresh(42);
        } finally {
            a.stop();
            b.stop();
            connection.destroy();
        }
    }
}
