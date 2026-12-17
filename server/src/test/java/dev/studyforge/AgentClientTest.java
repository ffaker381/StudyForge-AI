package dev.studyforge;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;
import dev.studyforge.generation.*;
import dev.studyforge.task.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;

class AgentClientTest {
    private final dev.studyforge.ops.ForgeMetrics metrics =
            new dev.studyforge.ops.ForgeMetrics(
                    new io.micrometer.core.instrument.simple.SimpleMeterRegistry());

    @Test
    void malformedJsonAndTimeoutsAreChargedAndStopAtBudget() throws Exception {
        var budget = mock(CallBudget.class);
        var task = new Tasks.Claim(1, 1, 2, 3, Phase.VALIDATE, "ROOT", "test", 0, null, 0);
        var remaining = new java.util.concurrent.atomic.AtomicInteger(3);
        doAnswer(
                        call -> {
                            if (remaining.getAndDecrement() <= 0) throw new CallBudget.Exhausted();
                            return null;
                        })
                .when(budget)
                .reserve(eq(task), anyInt());
        var calls = new java.util.concurrent.atomic.AtomicInteger();
        var http = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        try (var pool = java.util.concurrent.Executors.newVirtualThreadPerTaskExecutor()) {
            http.setExecutor(pool);
            http.createContext(
                    "/chat/completions",
                    exchange -> {
                        try (exchange) {
                            exchange.getRequestBody().readAllBytes();
                            if (calls.incrementAndGet() > 1) Thread.sleep(1550);
                            var bytes =
                                    "{\"choices\":[{\"message\":{\"content\":\"{bad\"}}]}"
                                            .getBytes(StandardCharsets.UTF_8);
                            exchange.sendResponseHeaders(200, bytes.length);
                            exchange.getResponseBody().write(bytes);
                        } catch (InterruptedException e) {
                            Thread.currentThread().interrupt();
                        }
                    });
            http.start();
            var client =
                    new AgentClient(
                            new ObjectMapper(),
                            budget,
                            metrics,
                            "openai",
                            "test",
                            "test-key",
                            "http://127.0.0.1:" + http.getAddress().getPort(),
                            1);
            Runnable run =
                    () ->
                            client.run(
                                    task,
                                    "CRITIC",
                                    "审核",
                                    Map.of(),
                                    Critic.Decision.class,
                                    () -> null);
            for (int i = 0; i < 3; i++)
                assertThatThrownBy(run::run).isInstanceOf(IllegalStateException.class);
            assertThatThrownBy(run::run).isInstanceOf(CallBudget.Exhausted.class);
            assertThat(calls).hasValue(3);
            verify(budget).settle(eq(3L), anyInt(), argThat(e -> e.code().equals("INVALID_JSON")));
            verify(budget, times(2))
                    .settle(eq(3L), anyInt(), argThat(e -> e.code().equals("TIMEOUT")));
        } finally {
            http.stop(0);
        }
    }

    @Test
    void remainingDeadlineBoundsProviderAndHttpFailuresAreClassified() throws Exception {
        var budget = mock(CallBudget.class);
        var task = new Tasks.Claim(1, 1, 2, 3, Phase.VALIDATE, "ROOT", "test", 0, null, 0);
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        var attempts = new java.util.concurrent.atomic.AtomicInteger();
        try (var pool = java.util.concurrent.Executors.newVirtualThreadPerTaskExecutor()) {
            server.setExecutor(pool);
            server.createContext(
                    "/chat/completions",
                    exchange -> {
                        try (exchange) {
                            exchange.getRequestBody().readAllBytes();
                            int n = attempts.incrementAndGet();
                            if (n == 1) Thread.sleep(1600);
                            int status = n <= 2 ? 200 : n == 3 ? 429 : 503;
                            byte[] body =
                                    "{\"choices\":[{\"message\":{\"content\":\"{}\"}}]}"
                                            .getBytes(StandardCharsets.UTF_8);
                            exchange.sendResponseHeaders(status, body.length);
                            exchange.getResponseBody().write(body);
                        } catch (InterruptedException interrupted) {
                            Thread.currentThread().interrupt();
                        }
                    });
            server.start();
            var client =
                    new AgentClient(
                            new ObjectMapper(),
                            budget,
                            metrics,
                            "openai",
                            "fixture",
                            "key",
                            "http://127.0.0.1:" + server.getAddress().getPort(),
                            15);
            when(budget.reserve(eq(task), anyInt()))
                    .thenAnswer(
                            invocation ->
                                    java.time.LocalDateTime.now(java.time.ZoneOffset.UTC)
                                            .plusNanos(500_000_000));
            Runnable call =
                    () ->
                            client.run(
                                    task,
                                    "CRITIC",
                                    "audit",
                                    Map.of(),
                                    Critic.Decision.class,
                                    () -> null);
            for (String code :
                    List.of(
                            "DEADLINE",
                            "INVALID_SCHEMA",
                            "HTTP_429",
                            "HTTP_503",
                            "HTTP_503",
                            "CIRCUIT_OPEN")) {
                assertThatThrownBy(call::run)
                        .isInstanceOfSatisfying(
                                AgentClient.ModelFailure.class,
                                err -> {
                                    assertThat(err.code).isEqualTo(code);
                                    assertThat(err.permanent).isFalse();
                                });
            }
            assertThat(attempts).hasValue(5);
            verify(budget, times(5)).reserve(eq(task), anyInt());
            verify(budget, times(5)).settle(eq(3L), anyInt(), any());
        } finally {
            server.stop(0);
        }
    }

    @Test
    void unauthorizedDoesNotRetryExposeProviderBodyOrUseStub() throws Exception {
        var budget = mock(CallBudget.class);
        var task = new Tasks.Claim(1, 0, 2, 3, Phase.PLAN, "ROOT", "test", 0, null, 0);
        var http = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        http.createContext(
                "/chat/completions",
                exchange -> {
                    try (exchange) {
                        exchange.getRequestBody().readAllBytes();
                        var bytes = "test-key provider details".getBytes(StandardCharsets.UTF_8);
                        exchange.sendResponseHeaders(401, bytes.length);
                        exchange.getResponseBody().write(bytes);
                    }
                });
        http.start();
        try {
            var client =
                    new AgentClient(
                            new ObjectMapper(),
                            budget,
                            metrics,
                            "openai",
                            "test",
                            "test-key",
                            "http://127.0.0.1:" + http.getAddress().getPort(),
                            3);
            assertThatThrownBy(
                            () ->
                                    client.run(
                                            task,
                                            "PLANNER",
                                            "规划",
                                            Map.of(),
                                            Plan.class,
                                            () -> {
                                                throw new AssertionError();
                                            }))
                    .isInstanceOfSatisfying(
                            AgentClient.ModelFailure.class,
                            failure -> {
                                assertThat(failure.permanent).isTrue();
                                assertThat(failure.getMessage())
                                        .doesNotContain("test-key", "provider details");
                            });
            verify(budget)
                    .settle(eq(3L), anyInt(), argThat(event -> event.code().equals("HTTP_401")));
        } finally {
            http.stop(0);
        }
    }

    @Test
    void compatibleEndpointUsesIsolatedMessagesAndAccountsActualUsage() throws Exception {
        var budget = mock(CallBudget.class);
        var json = new ObjectMapper();
        var task = new Tasks.Claim(1, 0, 2, 3, Phase.PLAN, "ROOT", "test", 0, null, 0);
        var http = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        var received = new AtomicReference<String>();
        http.createContext(
                "/v1/chat/completions",
                exchange -> {
                    try (exchange) {
                        received.set(
                                new String(
                                        exchange.getRequestBody().readAllBytes(),
                                        StandardCharsets.UTF_8));
                        var response =
                                Map.of(
                                        "choices",
                                        List.of(
                                                Map.of(
                                                        "message",
                                                        Map.of(
                                                                "content",
                                                                "{\"revision\":0,\"chapters\":[]}"))),
                                        "usage",
                                        Map.of("prompt_tokens", 23, "completion_tokens", 11));
                        var bytes = json.writeValueAsBytes(response);
                        exchange.sendResponseHeaders(200, bytes.length);
                        exchange.getResponseBody().write(bytes);
                    }
                });
        http.start();
        try {
            var client =
                    new AgentClient(
                            json,
                            budget,
                            metrics,
                            "openai",
                            "example",
                            "test-key",
                            "http://127.0.0.1:" + http.getAddress().getPort() + "/v1",
                            3);
            var plan =
                    client.run(
                            task,
                            "PLANNER",
                            "规划",
                            Map.of("goal", "复习"),
                            Plan.class,
                            () -> {
                                throw new AssertionError();
                            });
            assertThat(plan.revision()).isZero();
            var req = json.readTree(received.get());
            assertThat(req.get("messages")).hasSize(2);
            assertThat(req.at("/messages/0/content").asText())
                    .startsWith("[StudyForge m7-v1 PLANNER]");
            assertThat(req.get("temperature").asInt()).isZero();
            assertThat(req.at("/messages/1/content").asText()).contains("复习");
            assertThat(received.get()).doesNotContain("test-key");
            verify(budget).reserve(eq(task), anyInt());
            verify(budget)
                    .settle(
                            eq(3L),
                            anyInt(),
                            argThat(
                                    event ->
                                            event.input() == 23
                                                    && event.output() == 11
                                                    && event.code().equals("OK")));
        } finally {
            http.stop(0);
        }
    }
}
