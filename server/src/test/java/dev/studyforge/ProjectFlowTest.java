package dev.studyforge;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import dev.studyforge.infrastructure.ObjectStore;
import java.net.*;
import java.net.http.*;
import java.nio.charset.StandardCharsets;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.test.context.ActiveProfiles;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ActiveProfiles("test")
@org.junit.jupiter.api.TestMethodOrder(org.junit.jupiter.api.MethodOrderer.OrderAnnotation.class)
class ProjectFlowTest {
    static VectorTestProxy proxy;
    private static final String METRICS_TOKEN = UUID.randomUUID().toString();

    @org.springframework.test.context.DynamicPropertySource
    static void vectorEndpoint(org.springframework.test.context.DynamicPropertyRegistry registry)
            throws Exception {
        registry.add("studyforge.metrics.token", () -> METRICS_TOKEN);
        if ("true".equals(System.getenv("SF_TEST_QDRANT"))) {
            proxy = new VectorTestProxy();
            registry.add("studyforge.vectors.url", proxy::url);
        }
    }

    @org.junit.jupiter.api.AfterAll
    static void closeProxy() {
        if (proxy != null) proxy.close();
    }

    @TestConfiguration
    static class TestStorage {
        @Bean
        @Primary
        @ConditionalOnProperty(name = "sf.test.minio", havingValue = "false", matchIfMissing = true)
        ObjectStore testObjects() {
            return new ObjectStore() {
                private final ConcurrentHashMap<String, byte[]> objects = new ConcurrentHashMap<>();

                public void put(String key, byte[] bytes, String type) {
                    objects.put(key, bytes);
                }

                public byte[] get(String key) {
                    return objects.get(key);
                }

                public void remove(String key) {
                    objects.remove(key);
                }
            };
        }
    }

    @LocalServerPort int port;

    @org.springframework.test.context.bean.override.mockito.MockitoSpyBean
    dev.studyforge.generation.AgentExecutor executor;

    @org.springframework.test.context.bean.override.mockito.MockitoSpyBean
    dev.studyforge.generation.Critic critic;

    @Autowired ObjectMapper json;
    @Autowired ObjectStore objects;
    @Autowired org.springframework.jdbc.core.JdbcTemplate db;
    @Autowired dev.studyforge.retrieval.VectorStore vectors;
    @Autowired dev.studyforge.retrieval.IndexSync sync;

    private static final String DRAFT =
            """
            {"title":"消息队列","goal":"对照版本差异","options":{
            "handbook":true,"quiz":true,"targetWords":6000,"questionCount":20}}
            """;

    class Browser {
        final HttpClient client =
                HttpClient.newBuilder().cookieHandler(new CookieManager()).build();
        String csrf, trace;

        JsonNode awaitStage(String path, String expected) throws Exception {
            var uri = URI.create("http://127.0.0.1:" + port + "/api/v1" + path + "/events");
            var req = HttpRequest.newBuilder(uri).timeout(java.time.Duration.ofSeconds(35)).build();
            var response =
                    client.send(req, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            assertThat(response.statusCode()).isEqualTo(200);
            var snapshots =
                    response.body().lines().filter(line -> line.startsWith("data:")).toList();
            assertThat(snapshots).isNotEmpty();
            var last = json.readTree(snapshots.getLast().substring(5));
            assertThat(last.path("status").asText()).as(last.toString()).isEqualTo(expected);
            assertThat(request("GET", path + "/status", null, 200).get("tasks"))
                    .isEqualTo(last.get("tasks"));
            return last;
        }

        JsonNode request(String method, String path, String body, int expected) throws Exception {
            var uri = URI.create("http://127.0.0.1:" + port + "/api/v1" + path);
            var builder =
                    HttpRequest.newBuilder(uri)
                            .method(
                                    method,
                                    body == null
                                            ? HttpRequest.BodyPublishers.noBody()
                                            : HttpRequest.BodyPublishers.ofString(body));
            if (csrf != null) builder.header("X-CSRF-TOKEN", csrf);
            builder.header(
                    "Content-Type",
                    path.endsWith("/login")
                            ? "application/x-www-form-urlencoded"
                            : "application/json");
            var response = client.send(builder.build(), HttpResponse.BodyHandlers.ofString());
            trace = response.headers().firstValue("X-Trace-Id").orElseThrow();
            assertThat(trace).matches("[a-f0-9]{32}");
            assertThat(response.statusCode())
                    .as("%s %s %s", method, path, response.body())
                    .isEqualTo(expected);
            return json.readTree(response.body());
        }

        JsonNode upload(String path, String text, int status) throws Exception {
            String body =
                    "--StudyBoundary\r\nContent-Disposition: form-data; name=\"file\"; filename=\"notes.md\""
                            + "\r\nContent-Type: text/markdown\r\n\r\n"
                            + text
                            + "\r\n--StudyBoundary--\r\n";
            var req =
                    HttpRequest.newBuilder(
                                    URI.create(
                                            "http://127.0.0.1:"
                                                    + port
                                                    + "/api/v1"
                                                    + path
                                                    + "/documents"))
                            .header("Content-Type", "multipart/form-data; boundary=StudyBoundary")
                            .header("X-CSRF-TOKEN", csrf)
                            .POST(HttpRequest.BodyPublishers.ofString(body, StandardCharsets.UTF_8))
                            .build();
            var result = client.send(req, HttpResponse.BodyHandlers.ofString());
            assertThat(result.statusCode()).as(result.body()).isEqualTo(status);
            return json.readTree(result.body());
        }

        String refresh() throws Exception {
            var session = request("GET", "/auth/session", null, 200);
            csrf = session.path("csrf").asText();
            return session.path("username").asText("");
        }

        void registerAndLogin() throws Exception {
            String name =
                    "reader_" + UUID.randomUUID().toString().substring(0, 10).replace("-", "");
            assertThat(refresh()).isEmpty();
            var data = "{\"username\":\"" + name + "\",\"password\":\"demo-pass-42\"}";
            request("POST", "/auth/register", data, 201);
            assertThat(request("POST", "/auth/register", data, 409).path("message").asText())
                    .isEqualTo("用户名已存在");
            request("POST", "/auth/login", "username=" + name + "&password=demo-pass-42", 204);
            assertThat(refresh()).isEqualTo(name);
        }
    }

    @Test
    void twoIndependentWorkspaces() throws Exception {
        Browser a = new Browser();
        Browser b = new Browser();
        a.request("GET", "/projects", null, 401);
        a.registerAndLogin();
        b.registerAndLogin();
        var own = a.request("POST", "/projects", DRAFT, 201);
        assertThat(own.path("options").path("questionCount").asInt()).isEqualTo(20);
        assertThat(own.path("status").asText()).isEqualTo("DRAFT");
        var other = b.request("POST", "/projects", DRAFT.replace("消息队列", "复习"), 201);
        var first = "/projects/" + own.path("id").asLong();
        var second = "/projects/" + other.path("id").asLong();
        a.request("GET", second, null, 404);
        b.request("GET", first, null, 404);
        b.request("DELETE", first, null, 404);
        a.request("DELETE", second, null, 404);
        assertThat(a.request("GET", first, null, 200).path("title").asText()).isEqualTo("消息队列");
        assertThat(b.request("GET", "/projects", null, 200).path("items").get(0)).isEqualTo(other);
        assertThat(a.request("GET", "/projects", null, 200).path("total").asInt()).isOne();
        assertThat(b.request("GET", "/projects", null, 200).path("total").asInt()).isOne();
        a.request("POST", "/projects", DRAFT, 201);
        assertThat(a.request("GET", "/projects?page=2&size=1", null, 200).path("items").get(0))
                .isEqualTo(own);
        a.request("DELETE", first, null, 204);
        a.request("GET", first, null, 404);
        assertThat(a.request("GET", "/projects", null, 200).path("total").asInt()).isOne();
        a.request("POST", "/auth/logout", null, 204);
        a.request("GET", "/projects", null, 401);
        b.request("GET", second, null, 200);
    }

    @Test
    void cleanupAfterInterruptedPutProtectsAdoptedFileAndProcessesDetach() throws Exception {
        Browser a = new Browser();
        a.registerAndLogin();
        long project = a.request("POST", "/projects", DRAFT, 201).path("id").asLong();
        String path = "/projects/" + project;
        String notes = "消息投递失败后最多重试 3 次。";
        var doc = a.upload(path, notes, 200);
        String live =
                db.queryForObject(
                        "SELECT object_key FROM document WHERE project_id=?",
                        String.class,
                        project);
        assertThat(
                        db.queryForObject(
                                "SELECT COUNT(*) FROM object_intent WHERE project_id=?",
                                Integer.class,
                                project))
                .isZero();
        String lost = project + "/exports/" + UUID.randomUUID() + ".zip";
        objects.put(lost, new byte[] {1, 2, 3}, "application/zip");
        // Persistent state immediately after a successful PUT with no publication or rollback
        // callback.
        db.update(
                """
                INSERT INTO object_intent(object_key,project_id,reason,status,due_at)
                VALUES(?,?,'WRITE','OPEN',?)
                """,
                lost,
                project,
                java.time.LocalDateTime.now(java.time.ZoneOffset.UTC).minusMinutes(1));
        awaitRemoval(lost);
        assertThat(objects.get(live)).containsExactly(notes.getBytes(StandardCharsets.UTF_8));
        a.request("DELETE", path + "/documents/" + doc.at("/source/id").asLong(), null, 204);
        awaitRemoval(live);
    }

    private void awaitRemoval(String key) {
        org.awaitility.Awaitility.await()
                .atMost(java.time.Duration.ofSeconds(15))
                .until(
                        () ->
                                db.queryForObject(
                                                "SELECT COUNT(*) FROM object_intent WHERE object_key=?",
                                                Integer.class,
                                                key)
                                        == 0);
        if (Boolean.parseBoolean(System.getenv("SF_TEST_MINIO"))) {
            org.assertj.core.api.Assertions.assertThatThrownBy(() -> objects.get(key))
                    .hasRootCauseInstanceOf(io.minio.errors.ErrorResponseException.class)
                    .satisfies(
                            e -> {
                                var root =
                                        (io.minio.errors.ErrorResponseException)
                                                org.springframework.core.NestedExceptionUtils
                                                        .getMostSpecificCause(e);
                                assertThat(root.errorResponse().code()).isEqualTo("NoSuchKey");
                            });
        } else assertThat(objects.get(key)).isNull();
    }

    @Test
    void corruptedSourceCannotEnterKnowledgeBase() throws Exception {
        Browser a = new Browser();
        a.registerAndLogin();
        long project = a.request("POST", "/projects", DRAFT, 201).path("id").asLong();
        String path = "/projects/" + project;
        assertThat(a.request("GET", path + "/status", null, 200).path("tasks")).isEmpty();
        String notes = "发送失败后最多重试 3 次。";
        var doc = a.upload(path, notes, 200);
        String key =
                db.queryForObject(
                        "SELECT object_key FROM document WHERE project_id=?",
                        String.class,
                        project);
        objects.put(key, notes.replace('3', '9').getBytes(StandardCharsets.UTF_8), "text/markdown");
        a.request("POST", path + "/analyze", null, 202);
        var failed = a.awaitStage(path, "FAILED");
        assertThat(failed.at("/tasks/0/errorCode").asText()).isEqualTo("INVALID_INPUT");
        assertThat(
                        db.queryForObject(
                                "SELECT COUNT(*) FROM document_chunk WHERE project_id=?",
                                Integer.class,
                                project))
                .isZero();
        a.request("DELETE", path + "/documents/" + doc.at("/source/id").asLong(), null, 204);
        a.upload(path, notes, 200);
        a.request("POST", path + "/analyze", null, 202);
        a.awaitStage(path, "WAIT_CONFIRM");
    }

    @Test
    void singleDocumentLifecycleAndOwnership() throws Exception {
        Browser a = new Browser();
        Browser b = new Browser();
        a.registerAndLogin();
        b.registerAndLogin();
        String path = "/projects/" + a.request("POST", "/projects", DRAFT, 201).path("id").asLong();
        String notes = "# 队列\n\n首次失败后最多重试 3 次。\n\n成功后立即停止重试。";
        b.upload(path, notes, 404);
        a.request("POST", path + "/confirm", null, 409);
        var invalid = a.upload(path, "   ", 200);
        b.request("GET", path + "/status", null, 404);
        var denied =
                HttpRequest.newBuilder(
                                URI.create(
                                        "http://127.0.0.1:" + port + "/api/v1" + path + "/events"))
                        .header("Accept", "text/event-stream")
                        .build();
        assertThat(b.client.send(denied, HttpResponse.BodyHandlers.discarding()).statusCode())
                .isEqualTo(404);
        b.request("POST", path + "/cancel", null, 404);
        a.request("POST", path + "/analyze", null, 202);
        var failure = a.awaitStage(path, "FAILED");
        assertThat(failure.at("/tasks/0/errorCode").asText()).isEqualTo("INVALID_INPUT");
        String retry = path + "/tasks/" + failure.at("/tasks/0/id").asLong() + "/retry";
        b.request("GET", path + "/failures", null, 404);
        assertThat(a.request("GET", path + "/failures", null, 200).at("/0/code").asText())
                .isEqualTo("INVALID_INPUT");
        b.request("POST", retry, null, 404);
        a.request("POST", retry, null, 202);
        assertThat(a.awaitStage(path, "FAILED").at("/tasks/0/attempt").asInt()).isEqualTo(2);
        var history = a.request("GET", path + "/failures", null, 200);
        assertThat(history).hasSize(2);
        assertThat(history.at("/1/replayedAt").isTextual()).isTrue();
        a.request("DELETE", path + "/documents/" + invalid.at("/source/id").asLong(), null, 204);
        var doc = a.upload(path, notes, 200);
        assertThat(a.upload(path, notes, 200)).isEqualTo(doc);

        a.request("POST", path + "/analyze", null, 202);
        var outline = a.awaitStage(path, "WAIT_CONFIRM");
        assertThat(outline.path("status").asText()).isEqualTo("WAIT_CONFIRM");
        a.request("DELETE", path + "/documents/" + doc.at("/source/id").asLong(), null, 409);
        b.request("POST", path + "/confirm", null, 404);
        a.request("POST", path + "/confirm", null, 202);
        a.request("POST", path + "/confirm", null, 202);
        var terminal = a.awaitStage(path, "PARTIAL_SUCCESS");
        assertThat(terminal.get("completed").asInt()).isEqualTo(10);
        assertThat(terminal.get("tasks")).hasSize(10);
        assertThat(a.awaitStage(path, "PARTIAL_SUCCESS").get("tasks"))
                .isEqualTo(terminal.get("tasks"));
        var done = a.request("GET", path + "/outline", null, 200);
        assertThat(done.path("status").asText()).isEqualTo("PARTIAL_SUCCESS");
        assertThat(a.request("POST", path + "/confirm", null, 202).get("tasks"))
                .isEqualTo(terminal.get("tasks"));
        assertThat(a.request("GET", path + "/artifacts", null, 200).at("/pack/questions").size())
                .isEqualTo(2);
        String evidence = path + "/evidence/E1";
        assertThat(a.request("GET", evidence, null, 200).path("content").asText()).contains("3 次");
        b.request("GET", evidence, null, 404);
        String file = path + "/exports/" + done.path("exportId").asLong();
        b.request("GET", file, null, 404);
        var req =
                HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/api/v1" + file))
                        .build();
        var download = a.client.send(req, HttpResponse.BodyHandlers.ofByteArray());
        assertThat(download.statusCode()).isEqualTo(200);
        assertThat(download.body()).startsWith((byte) 'P', (byte) 'K');
        a.request("DELETE", path, null, 204);
        a.request("GET", file, null, 404);
    }

    @Test
    void multiDocumentMergeSearchAndDelete() throws Exception {
        Browser a = new Browser(), b = new Browser();
        a.registerAndLogin();
        b.registerAndLogin();
        long project =
                a.request("POST", "/projects", DRAFT.replace("对照版本差异", "复习 v2 投递规则"), 201)
                        .get("id")
                        .asLong();
        String path = "/projects/" + project;
        for (var name : java.util.List.of("01-manual.md", "02-notes.txt", "03-versions.md")) {
            var file = java.nio.file.Path.of("../evaluation/fixtures", name);
            a.upload(path, java.nio.file.Files.readString(file), 200);
        }
        a.request("POST", path + "/analyze", null, 202);
        assertThat(a.awaitStage(path, "WAIT_CONFIRM").get("completed").asInt()).isEqualTo(5);
        a.upload(path, "cannot add", 409);
        var outline = a.request("GET", path + "/outline", null, 200);
        assertThat(outline.get("documents")).hasSize(3);
        var claims = outline.get("claims");
        assertThat(claims).hasSize(6);
        assertThat(claims.get(0).get("sources")).hasSize(2);
        assertThat(claims.get(0).get("review").asText()).isEqualTo("DISPUTED");
        assertThat(claims.get(5).get("conflictGroup"))
                .isEqualTo(claims.get(0).get("conflictGroup"));
        assertThat(claims.get(2).get("review").asText()).isEqualTo("ACCEPTED");
        assertThat(claims.get(3).get("review").asText()).isEqualTo("DEPENDENT");
        assertThat(claims.get(4).get("review").asText()).isEqualTo("OUT_OF_SCOPE");
        String url = path + "/search?q=" + URLEncoder.encode("成功", StandardCharsets.UTF_8);
        b.request("GET", url, null, 404);
        assertThat(a.request("GET", url, null, 200).get("hits").toString()).contains("成功后立即停止");
        var anchored =
                a.request("GET", url + "&conceptId=" + claims.get(0).get("conceptId"), null, 200);
        assertThat(anchored.at("/hits/0/bound").asBoolean()).isTrue();
        a.request("POST", path + "/confirm", null, 202);
        var finalState = a.awaitStage(path, "PARTIAL_SUCCESS");
        assertThat(finalState.path("completed").asInt()).isEqualTo(12);
        var pack = a.request("GET", path + "/artifacts", null, 200);
        assertThat(pack.at("/pack/points").toString())
                .doesNotContain("重试 3 次", "重试 5 次", "共投递四次")
                .contains("停止重试");
        assertThat(pack.get("report").asText()).contains("未决冲突", "不在目标版本", "合并 1 处");
        if ("true".equals(System.getenv("SF_TEST_QDRANT"))) {
            org.awaitility.Awaitility.await()
                    .atMost(java.time.Duration.ofSeconds(45))
                    .untilAsserted(
                            () -> {
                                assertThat(
                                                a.request("GET", url, null, 200)
                                                        .get("degraded")
                                                        .asBoolean())
                                        .isFalse();
                                for (var table :
                                        java.util.List.of("document_chunk", "knowledge_claim"))
                                    assertThat(
                                                    db.queryForObject(
                                                            "SELECT COUNT(*) FROM "
                                                                    + table
                                                                    + " WHERE project_id=? AND index_status='INDEXED'",
                                                            Integer.class,
                                                            project))
                                            .isPositive();
                            });
            assertThat(proxy.collections)
                    .containsExactlyInAnyOrder(
                            vectors.name(dev.studyforge.retrieval.VectorStore.Kind.CHUNKS),
                            vectors.name(dev.studyforge.retrieval.VectorStore.Kind.CLAIMS));
            // Simulate a lost SQL acknowledgement after Qdrant accepted the upsert.
            long owner =
                    db.queryForObject(
                            "SELECT user_id FROM project WHERE id=?", Long.class, project);
            long chunkId = claims.at("/0/sources/0/chunkId").asLong();
            db.update(
                    "UPDATE document_chunk SET index_status='PENDING',indexed_at=NULL WHERE id=?",
                    chunkId);
            sync.enqueue(project, 1, "REPLAY");
            var kind = dev.studyforge.retrieval.VectorStore.Kind.CHUNKS;
            org.awaitility.Awaitility.await()
                    .atMost(java.time.Duration.ofSeconds(25))
                    .untilAsserted(
                            () -> {
                                assertThat(
                                                db.queryForObject(
                                                        "SELECT index_status FROM document_chunk WHERE id=?",
                                                        String.class,
                                                        chunkId))
                                        .isEqualTo("INDEXED");
                                var found = vectors.search(kind, owner, project, 1, "投递", 20);
                                assertThat(
                                                found.stream()
                                                        .filter(hit -> hit.id() == chunkId)
                                                        .count())
                                        .isEqualTo(1);
                                assertThat(found).hasSize(outline.get("chunks").asInt());
                                assertThat(
                                                vectors.search(
                                                        kind, owner + 100000, project, 1, "投递", 20))
                                        .isEmpty();
                            });
        } else assertThat(anchored.get("degraded").asBoolean()).isTrue();
        a.request("DELETE", path, null, 204);
        a.request("GET", url, null, 404);
        if ("true".equals(System.getenv("SF_TEST_QDRANT"))) {
            long owner =
                    db.queryForObject(
                            "SELECT user_id FROM project WHERE id=?", Long.class, project);
            org.awaitility.Awaitility.await()
                    .atMost(java.time.Duration.ofSeconds(20))
                    .untilAsserted(
                            () -> {
                                for (var kind : dev.studyforge.retrieval.VectorStore.Kind.values())
                                    assertThat(vectors.search(kind, owner, project, 1, "投递", 5))
                                            .isEmpty();
                            });
        }
    }

    @Test
    @org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable(
            named = "SF_TEST_QDRANT",
            matches = "true")
    void vectorOutageDoesNotBlockExportAndIndexRecoversAfterCompletion() throws Exception {
        var a = new Browser();
        a.registerAndLogin();
        long project = a.request("POST", "/projects", DRAFT, 201).get("id").asLong();
        String path = "/projects/" + project;
        String url = path + "/search?q=" + URLEncoder.encode("投递成功", StandardCharsets.UTF_8);
        for (String name : java.util.List.of("01-manual.md", "02-notes.txt"))
            a.upload(
                    path,
                    java.nio.file.Files.readString(
                            java.nio.file.Path.of("../evaluation/fixtures", name)),
                    200);
        proxy.offline = true;
        try {
            a.request("POST", path + "/analyze", null, 202);
            a.awaitStage(path, "WAIT_CONFIRM");
            var fallback = a.request("GET", url, null, 200);
            assertThat(fallback.get("degraded").asBoolean()).isTrue();
            assertThat(fallback.get("hits").toString()).contains("停止重试");
            a.request("POST", path + "/confirm", null, 202);
            a.awaitStage(path, "PARTIAL_SUCCESS");
            var pack = a.request("GET", path + "/artifacts", null, 200);
            assertThat(pack.get("report").asText()).contains("检索降级");
            assertThat(pack.at("/pack/points/0/sources")).hasSize(2);
            assertThat(a.request("GET", path + "/outline", null, 200).get("exportId").asLong())
                    .isPositive();
        } finally {
            proxy.offline = false;
        }
        org.awaitility.Awaitility.await()
                .atMost(java.time.Duration.ofSeconds(40))
                .untilAsserted(
                        () -> {
                            assertThat(a.request("GET", url, null, 200).get("degraded").asBoolean())
                                    .isFalse();
                            for (String table :
                                    java.util.List.of("document_chunk", "knowledge_claim")) {
                                assertThat(
                                                db.queryForObject(
                                                        "SELECT COUNT(*) FROM "
                                                                + table
                                                                + " WHERE project_id=? AND index_status='INDEXED'",
                                                        Integer.class,
                                                        project))
                                        .isPositive();
                            }
                        });
        a.request("DELETE", path, null, 204);
    }

    @Test
    void editedPlanIsVersionedFrozenAndExecutedExactlyOnce() throws Exception {
        Browser a = new Browser(), b = new Browser();
        a.registerAndLogin();
        b.registerAndLogin();
        long id = a.request("POST", "/projects", DRAFT, 201).get("id").asLong();
        String path = "/projects/" + id;
        a.upload(path, "缓存是指用于加速访问的数据副本。\n\n队列是指按顺序保存消息的容器。", 200);
        a.request("POST", path + "/analyze", null, 202);
        var pending = a.awaitStage(path, "WAIT_CONFIRM");
        assertThat(pending.get("tasks").toString()).doesNotContain("GENERATE");
        assertThat(
                        db.queryForObject(
                                "SELECT COUNT(*) FROM artifact WHERE project_id=?",
                                Integer.class,
                                id))
                .isZero();
        var outline = a.request("GET", path + "/outline", null, 200);
        assertThat(outline.at("/plan/revision").asInt()).isZero();
        assertThat(outline.at("/usage/calls").asInt()).isEqualTo(1);
        long first = outline.at("/claims/0/conceptId").asLong();
        long second = outline.at("/claims/1/conceptId").asLong();
        String edited =
                """
            {"revision":0,"chapters":[
            {"title":"消息传递","focus":"顺序","conceptIds":[%d],"words":700,"questions":6},
            {"title":"缓存基础","focus":"加速访问","conceptIds":[%d],"words":300,"questions":1}]}
            """
                        .formatted(second, first);
        b.request("PUT", path + "/outline", edited, 404);
        a.request("PUT", path + "/outline", edited.replace("[" + first + "]", "[]"), 422);
        a.request("PUT", path + "/outline", edited.replace("[" + first + "]", "[9999999999]"), 422);
        a.request(
                "PUT",
                path + "/outline",
                edited.replace("[" + first + "]", "[" + second + "]"),
                422);
        a.request("PUT", path + "/outline", edited.replace(":6}", ":100}"), 422);
        var saved = a.request("PUT", path + "/outline", edited, 200);
        assertThat(saved.get("revision").asInt()).isEqualTo(1);
        assertThat(saved.at("/chapters/0/focus").asText()).isEqualTo("顺序");
        a.request("PUT", path + "/outline", edited, 409);
        a.request("POST", path + "/confirm", null, 409);
        String confirm = "{\"revision\":1}";
        a.request("POST", path + "/confirm", confirm, 202);
        a.request("POST", path + "/confirm", confirm, 202);
        a.request("PUT", path + "/outline", saved.toString(), 409);
        var done = a.awaitStage(path, "PARTIAL_SUCCESS");
        assertThat(done.get("version").asInt()).isEqualTo(1);
        assertThat(done.get("completed").asInt()).isEqualTo(done.get("total").asInt());
        assertThat(done.get("tasks").toString())
                .contains("CHAPTER:1", "CHAPTER:2", "QUIZ:1:1", "QUIZ:1:2", "QUIZ:2:1");
        var pack = a.request("GET", path + "/artifacts", null, 200).get("pack");
        assertThat(pack.at("/sections/0/title").asText()).isEqualTo("消息传递");
        assertThat(pack.at("/sections/1/paragraphs/0/text").asText()).contains("缓存");
        assertThat(pack.get("requested").asInt()).isEqualTo(7);
        assertThat(pack.get("questions")).hasSize(2);
        assertThat(
                        db.queryForList(
                                "SELECT target_key FROM sub_task WHERE project_id=? AND task_type='INDEX'",
                                String.class,
                                id))
                .containsExactly("KNOWLEDGE");
        assertThat(
                        db.queryForObject(
                                "SELECT COUNT(*) FROM export_file WHERE project_id=?",
                                Integer.class,
                                id))
                .isEqualTo(1);
        assertThat(
                        db.queryForObject(
                                "SELECT COUNT(*) FROM artifact WHERE project_id=? AND kind='QUESTION'",
                                Integer.class,
                                id))
                .isEqualTo(2);
    }

    @Test
    void projectBudgetStopsFurtherGeneration() throws Exception {
        var a = new Browser();
        a.registerAndLogin();
        long id = a.request("POST", "/projects", DRAFT, 201).get("id").asLong();
        String path = "/projects/" + id;
        a.upload(path, "投递成功后立即停止重试。", 200);
        a.request("POST", path + "/analyze", null, 202);
        a.awaitStage(path, "WAIT_CONFIRM");
        var usage =
                (com.fasterxml.jackson.databind.node.ObjectNode)
                        a.request("GET", path + "/outline", null, 200).get("usage");
        usage.put("tokens", usage.get("maxTokens").asLong());
        db.update("UPDATE project SET usage_json=? WHERE id=?", usage.toString(), id);
        a.request("POST", path + "/confirm", null, 202);
        var failed = a.awaitStage(path, "FAILED");
        assertThat(failed.get("tasks").toString()).contains("BUDGET_EXCEEDED");
        assertThat(
                        db.queryForObject(
                                "SELECT COUNT(*) FROM export_file WHERE project_id=?",
                                Integer.class,
                                id))
                .isZero();
    }

    @Test
    void repeatedAmbiguityStopsAfterTwoRepairsWithoutPublishingEmptyZip() throws Exception {
        var a = new Browser();
        a.registerAndLogin();
        String options =
                DRAFT.replace("handbook\":true", "handbook\":false")
                        .replace(":6000", ":0")
                        .replace(":20}", ":1}");
        long id = a.request("POST", "/projects", options, 201).get("id").asLong();
        String path = "/projects/" + id;
        a.upload(path, "消费失败后允许自动重试 3 次。", 200);
        a.request("POST", path + "/analyze", null, 202);
        a.awaitStage(path, "WAIT_CONFIRM");
        org.mockito.Mockito.doReturn(dev.studyforge.generation.Critic.Verdict.MULTIPLE_ANSWERS)
                .when(critic)
                .grade(
                        org.mockito.Mockito.argThat(t -> t != null && t.project() == id),
                        org.mockito.Mockito.any(),
                        org.mockito.Mockito.any());
        a.request("POST", path + "/confirm", null, 202);
        assertThat(a.awaitStage(path, "FAILED").path("tasks").toString())
                .contains("NO_DELIVERABLE");
        var report = a.request("GET", path + "/report", null, 200);
        assertThat(report.path("missingQuestions").asInt()).isEqualTo(1);
        assertThat(report.at("/issues/存在多个答案").asInt()).isEqualTo(3);
        assertThat(
                        db.queryForList(
                                """
            SELECT r.round_no FROM validation_record r JOIN artifact a ON r.artifact_id=a.id
            WHERE a.project_id=? ORDER BY r.round_no
            """,
                                Integer.class,
                                id))
                .containsExactly(0, 1, 2);
        assertThat(
                        db.queryForObject(
                                "SELECT COUNT(*) FROM export_file WHERE project_id=?",
                                Integer.class,
                                id))
                .isZero();
    }

    @Test
    @org.junit.jupiter.api.extension.ExtendWith(
            org.springframework.boot.test.system.OutputCaptureExtension.class)
    void traceAndMetricsAcrossTransientFailure(
            org.springframework.boot.test.system.CapturedOutput output) throws Exception {
        var a = new Browser();
        var endpoint = URI.create("http://127.0.0.1:" + port + "/ops/prometheus");
        var scrape = HttpRequest.newBuilder(endpoint);
        var body = HttpResponse.BodyHandlers.ofString();
        assertThat(a.client.send(scrape.build(), body).statusCode()).isEqualTo(401);
        var denied = a.request("GET", "/projects", null, 401);
        assertThat(denied.path("code").asText()).isEqualTo("UNAUTHORIZED");
        assertThat(denied.path("traceId").asText()).isEqualTo(a.trace);
        assertThat(denied.path("message").asText()).isNotBlank();
        a.registerAndLogin();
        assertThat(
                        a.client
                                .send(scrape.header("Authorization", "Bearer wrong").build(), body)
                                .statusCode())
                .isEqualTo(401);
        var bad = a.request("POST", "/projects", "{", 400);
        assertThat(bad.path("code").asText()).isEqualTo("INVALID_REQUEST");
        assertThat(bad.path("traceId").asText()).isEqualTo(a.trace);

        long id =
                a.request("POST", "/projects", DRAFT.replace(":20}", ":3}"), 201)
                        .get("id")
                        .asLong();
        String path = "/projects/" + id;
        a.upload(path, "缓存是指用于加速访问的数据副本。\\n\\n队列是指按顺序保存消息的容器。\\n\\n日志默认保留 5 天。", 200);
        a.request("POST", path + "/analyze", null, 202);
        a.awaitStage(path, "WAIT_CONFIRM");
        var failed = new java.util.concurrent.atomic.AtomicLong();
        org.mockito.Mockito.doAnswer(
                        call -> {
                            dev.studyforge.task.Tasks.Claim claim = call.getArgument(0);
                            if (claim.project() == id && failed.compareAndSet(0, claim.id()))
                                throw new dev.studyforge.generation.AgentClient.ModelFailure(
                                        "HTTP_503", false, "暂时不可用");
                            return call.callRealMethod();
                        })
                .when(executor)
                .execute(
                        org.mockito.Mockito.any(),
                        org.mockito.Mockito.anyString(),
                        org.mockito.Mockito.any());
        a.request("POST", path + "/confirm", null, 202);
        String trace = a.trace;
        a.awaitStage(path, "COMPLETED");
        String context =
                "trace=" + trace + " project=" + id + " task=" + failed.get() + " phase=GENERATE";
        String logs = output.getAll();
        var lines = logs.lines().filter(l -> l.contains(context)).toList();
        assertThat(lines)
                .anyMatch(l -> l.contains("code=MODEL_HTTP_503 next=retry"))
                .anyMatch(l -> l.contains("task claimed retries=1"))
                .anyMatch(l -> l.contains("model role="))
                .anyMatch(l -> l.contains("task finished outcome=success"));
        assertThat(
                        logs.contains(METRICS_TOKEN)
                                || logs.contains("demo-pass-42")
                                || logs.contains("用于加速访问的数据副本"))
                .isFalse();
        var response =
                HttpClient.newHttpClient()
                        .send(
                                scrape.setHeader("Authorization", "Bearer " + METRICS_TOKEN)
                                        .build(),
                                body);
        assertThat(response.statusCode()).isEqualTo(200);
        assertThat(response.body())
                .contains(
                        "studyforge_task_queue_seconds_count",
                        "studyforge_task_stage_seconds_count",
                        "studyforge_model_call_seconds_count",
                        "studyforge_model_tokens_total",
                        "studyforge_leases_expired",
                        "studyforge_cleanup_due",
                        "studyforge_cleanup_failed",
                        "studyforge_task_failures_total")
                .doesNotContain(trace, "用于加速访问的数据副本", "projectId", "userId", "taskId", "traceId");
        assertThat(
                        response.body()
                                .lines()
                                .filter(l -> l.startsWith("studyforge_task_failures_total")))
                .anyMatch(
                        l ->
                                l.contains("reason=\"MODEL\"")
                                        && l.contains("next=\"retry\"")
                                        && l.contains("phase=\"GENERATE\""));
    }

    @Test
    void stuckGeneratorLosesPublicationRightsAndCanBeReplayed() throws Exception {
        var a = new Browser();
        a.registerAndLogin();
        long id =
                a.request("POST", "/projects", DRAFT.replace(":20}", ":3}"), 201)
                        .get("id")
                        .asLong();
        String path = "/projects/" + id;
        a.upload(path, "缓存是指用于加速访问的数据副本。\n\n队列是指按顺序保存消息的容器。\n\n日志默认保留 5 天。", 200);
        a.request("POST", path + "/analyze", null, 202);
        a.awaitStage(path, "WAIT_CONFIRM");
        var entered = new java.util.concurrent.CountDownLatch(1);
        var interrupted = new java.util.concurrent.CountDownLatch(1);
        var first = new java.util.concurrent.atomic.AtomicBoolean(true);
        org.mockito.Mockito.doAnswer(
                        call -> {
                            var part = call.callRealMethod();
                            dev.studyforge.task.Tasks.Claim claim = call.getArgument(0);
                            if (claim.project() == id && first.compareAndSet(true, false)) {
                                entered.countDown();
                                try {
                                    Thread.sleep(30000);
                                } catch (InterruptedException expected) {
                                    interrupted.countDown();
                                }
                            }
                            // Deliberately return the stale output even after interruption.
                            return part;
                        })
                .when(executor)
                .execute(
                        org.mockito.Mockito.any(),
                        org.mockito.Mockito.anyString(),
                        org.mockito.Mockito.any());
        a.request("POST", path + "/confirm", null, 202);
        String original = a.trace;
        assertThat(entered.await(20, java.util.concurrent.TimeUnit.SECONDS)).isTrue();
        db.update(
                "UPDATE project SET deadline_at=? WHERE id=?",
                java.time.LocalDateTime.now(java.time.ZoneOffset.UTC).minusSeconds(1),
                id);
        a.awaitStage(path, "FAILED");
        assertThat(interrupted.await(10, java.util.concurrent.TimeUnit.SECONDS)).isTrue();
        var failure = a.request("GET", path + "/failures", null, 200).get(0);
        assertThat(failure.path("code").asText()).isEqualTo("DEADLINE_EXCEEDED");
        assertThat(failure.path("traceId").asText()).isEqualTo(original);
        assertThat(
                        db.queryForObject(
                                "SELECT COUNT(*) FROM export_file WHERE project_id=?",
                                Integer.class,
                                id))
                .isZero();
        a.request("POST", path + "/tasks/" + failure.path("taskId").asLong() + "/retry", null, 202);
        assertThat(a.trace).isNotEqualTo(original);
        assertThat(db.queryForObject("SELECT trace_id FROM project WHERE id=?", String.class, id))
                .isEqualTo(a.trace);
        a.awaitStage(path, "COMPLETED");
        assertThat(
                        db.queryForObject(
                                "SELECT COUNT(*) FROM export_file WHERE project_id=?",
                                Integer.class,
                                id))
                .isOne();
        assertThat(a.request("GET", path + "/failures", null, 200).at("/0/replayedAt").isTextual())
                .isTrue();
    }

    @Test
    void forgedReferenceIsRepairedWithoutDiscardingSiblingQuestions() throws Exception {
        var a = new Browser();
        a.registerAndLogin();
        long id =
                a.request("POST", "/projects", DRAFT.replace(":20}", ":3}"), 201)
                        .get("id")
                        .asLong();
        String path = "/projects/" + id;
        a.upload(path, "缓存是指用于加速访问的数据副本。\n\n队列是指按顺序保存消息的容器。\n\n日志默认保留 5 天。", 200);
        a.request("POST", path + "/analyze", null, 202);
        a.awaitStage(path, "WAIT_CONFIRM");
        org.mockito.Mockito.doAnswer(
                        call -> {
                            dev.studyforge.generation.AgentExecutor.Part part =
                                    (dev.studyforge.generation.AgentExecutor.Part)
                                            call.callRealMethod();
                            dev.studyforge.task.Tasks.Claim task = call.getArgument(0);
                            if (task.project() != id || !task.target().startsWith("QUIZ"))
                                return part;
                            var questions = new java.util.ArrayList<>(part.questions());
                            var q = questions.getFirst();
                            questions.set(
                                    0,
                                    new dev.studyforge.generation.StudyPack.Question(
                                            q.id(),
                                            q.type(),
                                            q.stem(),
                                            q.options(),
                                            q.answer(),
                                            q.explanation(),
                                            "E999"));
                            var num = questions.getLast();
                            questions.set(
                                    2,
                                    new dev.studyforge.generation.StudyPack.Question(
                                            num.id(),
                                            num.type(),
                                            num.stem(),
                                            num.options(),
                                            (num.answer() + 1) % 4,
                                            num.explanation(),
                                            num.evidenceId()));
                            return new dev.studyforge.generation.AgentExecutor.Part(
                                    part.evidence(), part.paragraphs(), questions, part.degraded());
                        })
                .when(executor)
                .execute(
                        org.mockito.Mockito.any(),
                        org.mockito.Mockito.anyString(),
                        org.mockito.Mockito.any());
        a.request("POST", path + "/confirm", null, 202);
        a.awaitStage(path, "COMPLETED");
        var report = a.request("GET", path + "/report", null, 200);
        assertThat(report.path("repaired").asInt()).isEqualTo(2);
        assertThat(report.at("/quiz/covered").asInt()).isEqualTo(3);
        assertThat(report.path("markdown").asText())
                .contains("引用不在已核验证据内", "独立作答不一致", "局部重规划", "学习目标核对", "对照版本差异");
        var result = a.request("GET", path + "/artifacts", null, 200);
        assertThat(result.toString()).doesNotContain("E999");
        assertThat(result.at("/pack/questions")).hasSize(3);
        assertThat(
                        db.queryForObject(
                                """
            SELECT COUNT(*) FROM artifact WHERE project_id=? AND kind='QUESTION' AND status='SUPERSEDED'
            """,
                                Integer.class,
                                id))
                .isEqualTo(2);
        assertThat(
                        db.queryForObject(
                                """
            SELECT COUNT(*) FROM artifact WHERE project_id=? AND kind='QUESTION' AND revision=1 AND status='ACCEPTED'
            """,
                                Integer.class,
                                id))
                .isEqualTo(1);
        assertThat(
                        db.queryForObject(
                                """
            SELECT MAX(r.round_no) FROM validation_record r JOIN artifact a ON r.artifact_id=a.id WHERE a.project_id=?
            """,
                                Integer.class,
                                id))
                .isEqualTo(1);
    }

    @Test
    void regenerationFencesStaleRequestsAndReusesOtherParts() throws Exception {
        var a = new Browser();
        var b = new Browser();
        a.registerAndLogin();
        b.registerAndLogin();
        long id =
                a.request("POST", "/projects", DRAFT.replace(":20}", ":10}"), 201)
                        .get("id")
                        .asLong();
        String path = "/projects/" + id;
        for (String name : java.util.List.of("01-cache.md", "02-queue.md"))
            a.upload(
                    path,
                    java.nio.file.Files.readString(
                            java.nio.file.Path.of("../evaluation/outline", name)),
                    200);
        a.request("POST", path + "/analyze", null, 202);
        a.awaitStage(path, "WAIT_CONFIRM");
        a.request("POST", path + "/confirm", null, 202);
        a.awaitStage(path, "PARTIAL_SUCCESS");
        var old = a.request("GET", path + "/outline", null, 200);
        int calls = old.at("/usage/calls").asInt();
        String request = "{\"version\":1,\"target\":\"QUIZ:2:1\"}";
        b.request("GET", path + "/report", null, 404);
        b.request("POST", path + "/regenerate", request, 404);
        a.request("POST", path + "/regenerate", request.replace("2:1", "2:8"), 400);
        a.request("POST", path + "/regenerate", request, 202);
        a.request("POST", path + "/regenerate", request, 409);
        a.request("GET", path + "/exports/" + old.get("exportId").asLong(), null, 404);
        var next = a.awaitStage(path, "PARTIAL_SUCCESS");
        assertThat(next.get("version").asInt()).isEqualTo(2);
        var card = a.request("GET", "/projects", null, 200).at("/items/0");
        assertThat(card.path("delivered").asInt()).isEqualTo(9);
        assertThat(card.path("requested").asInt()).isEqualTo(10);
        assertThat(b.request("GET", "/projects", null, 200).path("items")).isEmpty();
        assertThat(next.get("tasks").toString()).contains("QUIZ:2:1").doesNotContain("CHAPTER:1");
        var outline = a.request("GET", path + "/outline", null, 200);
        assertThat(outline.at("/usage/calls").asInt()).isEqualTo(calls + 1);
        assertThat(outline.get("exportId")).isNotEqualTo(old.get("exportId"));
        a.request("POST", path + "/regenerate", "{\"version\":2,\"target\":\"CHAPTER:1\"}", 202);
        a.awaitStage(path, "PARTIAL_SUCCESS");
        assertThat(a.request("GET", path + "/report", null, 200).get("version").asInt())
                .isEqualTo(3);
        assertThat(
                        db.queryForObject(
                                "SELECT COUNT(*) FROM export_file WHERE project_id=?",
                                Integer.class,
                                id))
                .isEqualTo(3);
        assertThat(
                        db.queryForObject(
                                """
            SELECT COUNT(*) FROM artifact WHERE project_id=? AND plan_version=3 AND kind='QUESTION' AND status='ACCEPTED'
            """,
                                Integer.class,
                                id))
                .isEqualTo(9);
    }

    @Autowired dev.studyforge.retrieval.Retrieval retrieval;

    @Test
    @org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable(
            named = "SF_TEST_QDRANT",
            matches = "true")
    void measureReleaseFixtures() throws Exception {
        var a = new Browser();
        a.registerAndLogin();
        long project = a.request("POST", "/projects", DRAFT, 201).path("id").asLong();
        String path = "/projects/" + project;
        for (var file : java.util.List.of("01-manual.md", "02-interview.md", "03-notes.txt"))
            a.upload(
                    path,
                    java.nio.file.Files.readString(
                            java.nio.file.Path.of("../evaluation/retrieval/a", file)),
                    200);
        a.request("POST", path + "/analyze", null, 202);
        a.awaitStage(path, "WAIT_CONFIRM");
        org.awaitility.Awaitility.await()
                .atMost(java.time.Duration.ofSeconds(45))
                .until(
                        () ->
                                db.queryForObject(
                                                "SELECT COUNT(*) FROM document_chunk WHERE project_id=? AND index_status<>'INDEXED'",
                                                Integer.class,
                                                project)
                                        == 0);
        new dev.studyforge.retrieval.ReleaseMetrics(db, retrieval, vectors).write(project);
    }

    @Test
    void rejectsInvalidCredentials() throws Exception {
        Browser browser = new Browser();
        browser.refresh();
        browser.request("POST", "/auth/register", "{\"username\":\"u\",\"password\":\"abc\"}", 400);
        browser.request("POST", "/auth/login", "username=invalid&password=bad", 401);
        assertThat(browser.refresh()).isEmpty();
    }

    @Test
    void invalidInputIsNotSaved() throws Exception {
        Browser a = new Browser();
        a.registerAndLogin();
        a.request("POST", "/projects", DRAFT.replace("true", "false"), 400);
        a.request("POST", "/projects", DRAFT.replace(":20}", ":101}"), 400);
        a.request("GET", "/projects?page=0", null, 400);
        assertThat(a.request("GET", "/projects", null, 200).path("total").asInt()).isZero();
    }

    @Test
    @org.junit.jupiter.api.Order(1) // Check readiness before the first send can create the topic.
    void livenessAndReadinessArePublicAndMinimal() throws Exception {
        var http = HttpClient.newHttpClient();
        var live = URI.create("http://127.0.0.1:" + port + "/health");
        assertThat(
                        http.send(
                                        HttpRequest.newBuilder(live).build(),
                                        HttpResponse.BodyHandlers.ofString())
                                .body())
                .isEqualTo("UP");
        org.awaitility.Awaitility.await()
                .atMost(java.time.Duration.ofSeconds(35))
                .untilAsserted(
                        () -> {
                            var res =
                                    http.send(
                                            HttpRequest.newBuilder(live.resolve("/ready")).build(),
                                            HttpResponse.BodyHandlers.ofString());
                            assertThat(res.statusCode()).isEqualTo(200);
                            assertThat(res.body()).isEqualTo("READY");
                        });
        var a = new Browser();
        a.registerAndLogin();
        var missing = a.request("GET", "/projects/1/search", null, 400);
        assertThat(missing.path("code").asText()).isEqualTo("INVALID_REQUEST");
        assertThat(missing.path("traceId").asText()).isEqualTo(a.trace);
    }

    @Test
    @org.junit.jupiter.api.Order(2) // Verify real delivery before waiting for task events.
    @org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable(
            named = "SF_TEST_TRANSPORT",
            matches = "rocket")
    void brokerDeliversMalformedPayloadTwiceButOnlyOneDigestIsStored(
            @org.springframework.beans.factory.annotation.Value("${studyforge.jobs.namespace}")
                    String namespace,
            @org.springframework.beans.factory.annotation.Value("${studyforge.jobs.namesrv}")
                    String namesrv,
            @Autowired io.micrometer.core.instrument.MeterRegistry meters)
            throws Exception {
        var sender =
                new org.apache.rocketmq.client.producer.DefaultMQProducer(
                        namespace + "_TestSender");
        sender.setNamesrvAddr(namesrv);
        sender.setVipChannelEnabled(false);
        var payload = ("{broken-" + UUID.randomUUID()).getBytes(StandardCharsets.UTF_8);
        var digest =
                java.util.HexFormat.of()
                        .formatHex(
                                java.security.MessageDigest.getInstance("SHA-256").digest(payload));
        var rejections = meters.counter("studyforge.incidents", "kind", "poison");
        double before = rejections.count();
        sender.start();
        try {
            for (int i = 0; i < 2; i++)
                sender.send(
                        new org.apache.rocketmq.common.message.Message(
                                namespace + "_Tasks", payload));
            org.awaitility.Awaitility.await()
                    .atMost(java.time.Duration.ofSeconds(35))
                    .until(() -> rejections.count() >= before + 2);
            assertThat(
                            db.queryForObject(
                                    "SELECT COUNT(*) FROM message_rejection WHERE digest=? AND reason='INVALID_JSON'",
                                    Integer.class,
                                    digest))
                    .isEqualTo(1);
        } finally {
            sender.shutdown();
        }
    }
}
