package dev.studyforge.retrieval;

import com.fasterxml.jackson.databind.JsonNode;
import dev.langchain4j.model.embedding.onnx.bgesmallzhv15q.BgeSmallZhV15QuantizedEmbeddingModel;
import jakarta.annotation.PostConstruct;
import java.net.http.HttpClient;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.*;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.*;

@Component
@Slf4j
public class VectorStore {
    public enum Kind {
        CHUNKS("document_chunks", "document_chunk"),
        CLAIMS("knowledge_claims", "knowledge_claim"),
        QUESTIONS("quiz_questions", "artifact");
        final String collection, table;

        Kind(String collection, String table) {
            this.collection = collection;
            this.table = table;
        }
    }

    private final boolean enabled;
    private final String prefix;
    private final RestClient http;
    private BgeSmallZhV15QuantizedEmbeddingModel model;
    private int dimension;
    private volatile boolean ready;
    private volatile long retryAt;

    public VectorStore(
            @Value("${studyforge.vectors.enabled}") boolean enabled,
            @Value("${studyforge.vectors.url}") String url,
            @Value("${studyforge.vectors.prefix}") String prefix) {
        this.enabled = enabled;
        this.prefix = prefix;
        var client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(2)).build();
        var factory = new JdkClientHttpRequestFactory(client);
        factory.setReadTimeout(Duration.ofSeconds(5));
        http = RestClient.builder().baseUrl(url + "/collections/").requestFactory(factory).build();
    }

    @PostConstruct
    void start() {
        if (!enabled) return;
        model = new BgeSmallZhV15QuantizedEmbeddingModel();
        dimension = model.embed("维度").content().vector().length;
        ensure();
    }

    boolean enabled() {
        return enabled;
    }

    public String name(Kind k) {
        return prefix + k.collection;
    }

    public String pointId(Kind k, long id, int version) {
        return UUID.nameUUIDFromBytes(
                        (name(k) + ":" + id + ":" + version).getBytes(StandardCharsets.UTF_8))
                .toString();
    }

    synchronized boolean ensure() {
        if (ready) return true;
        if (!enabled || retryAt > System.currentTimeMillis()) return false;
        try {
            for (Kind k : Kind.values()) {
                try {
                    var vectors =
                            http.get()
                                    .uri(name(k))
                                    .retrieve()
                                    .body(JsonNode.class)
                                    .at("/result/config/params/vectors");
                    if (vectors.path("size").asInt() != dimension
                            || !"Cosine".equals(vectors.path("distance").asText()))
                        throw new IllegalStateException(
                                "Incompatible vector collection: " + name(k));
                } catch (HttpClientErrorException.NotFound missing) {
                    http.put()
                            .uri(name(k))
                            .body(
                                    Map.of(
                                            "vectors",
                                            Map.of("size", dimension, "distance", "Cosine")))
                            .retrieve()
                            .toBodilessEntity();
                }
                for (String field : List.of("userId", "projectId", "indexVersion"))
                    http.put()
                            .uri(name(k) + "/index?wait=true")
                            .body(Map.of("field_name", field, "field_schema", "integer"))
                            .retrieve()
                            .toBodilessEntity();
            }
            ready = true;
            log.info("Qdrant ready, dimension {}", dimension);
        } catch (RestClientException ex) {
            unavailable();
        }
        return ready;
    }

    void unavailable() {
        ready = false;
        retryAt = System.currentTimeMillis() + 4000;
        log.warn("Vector service unavailable, using SQL evidence");
    }

    // Local embeddings stay available during a Qdrant outage.
    public float[] questionVector(String text) {
        return model == null ? new float[0] : vector(text);
    }

    private float[] vector(String text) {
        // Keep long chunks searchable beyond the model window by pooling normalized windows.
        float[] result = new float[dimension];
        for (int i = 0; i < text.length(); ) {
            int end = Math.min(text.length(), i + 440);
            if (Character.isHighSurrogate(text.charAt(end - 1))) end--;
            var part = model.embed(text.substring(i, end)).content().vector();
            for (int j = 0; j < dimension; j++) result[j] += part[j];
            i = end;
        }
        return result;
    }

    public record Entry(long id, int version, String text, Map<String, Object> metadata) {}

    public record Match(long id, int version) {}

    public void upsert(Kind kind, long user, long project, List<Entry> entries) {
        if (!ensure()) throw new IllegalStateException("Vectors unavailable");
        var points = new ArrayList<Map<String, Object>>();
        for (var row : entries) {
            var payload = new HashMap<>(row.metadata);
            payload.putAll(
                    Map.of(
                            "sourceId",
                            row.id,
                            "userId",
                            user,
                            "projectId",
                            project,
                            "indexVersion",
                            row.version));
            points.add(
                    Map.of(
                            "id",
                            pointId(kind, row.id, row.version),
                            "payload",
                            payload,
                            "vector",
                            vector(row.text)));
        }
        http.put()
                .uri(name(kind) + "/points?wait=true")
                .body(Map.of("points", points))
                .retrieve()
                .toBodilessEntity();
    }

    private Map<String, Object> filter(long user, long project, int version) {
        var must = new ArrayList<Map<String, Object>>();
        must.add(Map.of("key", "projectId", "match", Map.of("value", project)));
        must.add(Map.of("key", "userId", "match", Map.of("value", user)));
        if (version > 0) must.add(Map.of("key", "indexVersion", "match", Map.of("value", version)));
        return Map.of("must", must);
    }

    public List<Match> search(
            Kind kind, long user, long project, int version, String query, int limit) {
        if (!ensure()) throw new IllegalStateException("Vectors unavailable");
        var response =
                http.post()
                        .uri(name(kind) + "/points/search")
                        .body(
                                Map.of(
                                        "vector",
                                        vector(query),
                                        "limit",
                                        limit,
                                        "with_payload",
                                        true,
                                        "filter",
                                        filter(user, project, version)))
                        .retrieve()
                        .body(JsonNode.class);
        var results = new ArrayList<Match>();
        for (var point : response.path("result")) {
            var p = point.path("payload");
            results.add(new Match(p.path("sourceId").asLong(), p.path("indexVersion").asInt()));
        }
        return results;
    }

    void purge(long user, long project) {
        for (var kind : Kind.values())
            http.post()
                    .uri(name(kind) + "/points/delete?wait=true")
                    .body(Map.of("filter", filter(user, project, 0)))
                    .retrieve()
                    .toBodilessEntity();
    }
}
