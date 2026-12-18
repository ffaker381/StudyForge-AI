package dev.studyforge;

import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.*;
import java.net.http.*;
import java.time.Duration;

/** Isolate the outage to this test process without stopping a shared Qdrant instance. */
final class VectorTestProxy implements AutoCloseable {
    private final HttpServer http;
    private final HttpClient client = HttpClient.newHttpClient();
    final java.util.Set<String> collections = java.util.concurrent.ConcurrentHashMap.newKeySet();
    volatile boolean offline;

    VectorTestProxy() throws IOException {
        String endpoint =
                System.getenv()
                        .getOrDefault(
                                "QDRANT_URL",
                                "http://127.0.0.1:"
                                        + System.getenv().getOrDefault("QDRANT_PORT", "16333"));
        http = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        http.createContext(
                "/collections/",
                exchange -> {
                    try (exchange) {
                        collections.add(exchange.getRequestURI().getPath().split("/")[2]);
                        if (offline) {
                            exchange.sendResponseHeaders(503, -1);
                            return;
                        }
                        var request =
                                HttpRequest.newBuilder(
                                                URI.create(endpoint + exchange.getRequestURI()))
                                        .timeout(Duration.ofSeconds(4))
                                        .header("Content-Type", "application/json")
                                        .method(
                                                exchange.getRequestMethod(),
                                                HttpRequest.BodyPublishers.ofByteArray(
                                                        exchange.getRequestBody().readAllBytes()))
                                        .build();
                        try {
                            var result =
                                    client.send(request, HttpResponse.BodyHandlers.ofByteArray());
                            exchange.getResponseHeaders().set("Content-Type", "application/json");
                            exchange.sendResponseHeaders(result.statusCode(), result.body().length);
                            exchange.getResponseBody().write(result.body());
                        } catch (InterruptedException interrupted) {
                            Thread.currentThread().interrupt();
                            exchange.sendResponseHeaders(503, -1);
                        }
                    }
                });
        http.start();
    }

    String url() {
        return "http://127.0.0.1:" + http.getAddress().getPort();
    }

    public void close() {
        http.stop(0);
    }
}
