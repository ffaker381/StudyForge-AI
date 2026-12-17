package dev.studyforge.retrieval;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import dev.studyforge.retrieval.VectorStore.*;
import java.time.*;
import java.util.*;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClientException;

/**
 * Independent durable outbox. Index work must survive plan confirmation and terminal project
 * states.
 */
@Component
@RequiredArgsConstructor
@Slf4j
public class IndexSync {
    private final JdbcTemplate db;
    private final ObjectMapper json;
    private final VectorStore vectors;
    private final dev.studyforge.ops.ForgeMetrics metrics;

    private record Job(long id, long project, long owner, boolean deleted, int retries) {}

    // Keep the durable work recoverable after long outages; cap delay rather than dropping it.
    static long backoff(int retries) {
        return Math.min(900L, 6L << Math.clamp(retries, 0, 8));
    }

    private static LocalDateTime now() {
        return LocalDateTime.now(ZoneOffset.UTC);
    }

    public void enqueue(long project, int plan, String key) {
        db.update(
                """
            INSERT INTO sub_task(project_id,plan_version,task_type,target_key,next_run_at)
            VALUES(?,?,'INDEX',?,?)
            """,
                project,
                plan,
                key,
                now());
    }

    @Scheduled(fixedDelay = 550)
    public void tick() {
        if (!vectors.enabled()) return;
        var jobs =
                db.query(
                        """
            SELECT t.id,t.project_id,p.user_id,p.deleted_at,t.retry_count FROM sub_task t JOIN project p ON t.project_id=p.id
            WHERE task_type='INDEX' AND ((t.status IN ('PENDING','RETRY_WAIT') AND t.next_run_at<=?)
             OR (t.status='RUNNING' AND t.lease_until<=?)) ORDER BY next_run_at,t.id LIMIT 4
            """,
                        (rs, i) ->
                                new Job(
                                        rs.getLong(1),
                                        rs.getLong(2),
                                        rs.getLong(3),
                                        rs.getTimestamp(4) != null,
                                        rs.getInt(5)),
                        now(),
                        now());
        for (var job : jobs) {
            try {
                run(job);
            } catch (RuntimeException ex) {
                metrics.incident("index");
                log.warn(
                        "index update deferred task={} type={}",
                        job.id,
                        ex.getClass().getSimpleName());
            }
        }
    }

    private void run(Job job) {
        var token = UUID.randomUUID().toString();
        if (db.update(
                        """
                UPDATE sub_task SET status='RUNNING',run_token=?,lease_until=?,attempt=attempt+1
                WHERE id=? AND ((status IN ('PENDING','RETRY_WAIT') AND next_run_at<=?)
                    OR (status='RUNNING' AND lease_until<=?))
                """,
                        token,
                        now().plusMinutes(2),
                        job.id,
                        now(),
                        now())
                != 1) return;
        String status = "SUCCEEDED";
        String error = null;
        try {
            if (!vectors.ensure()) throw new IllegalStateException("Offline");
            if (job.deleted) vectors.purge(job.owner, job.project);
            else {
                for (var kind : Kind.values()) {
                    var batch = entries(job.project, kind);
                    if (batch.isEmpty()) continue;
                    try {
                        vectors.upsert(kind, job.owner, job.project, batch);
                    } catch (RuntimeException ex) {
                        mark(kind, job.project, batch, "FAILED");
                        throw ex;
                    }
                    mark(kind, job.project, batch, "INDEXED");
                    if (batch.size() == 16) status = "PENDING";
                }
                if (db.queryForObject(
                        "SELECT deleted_at IS NOT NULL FROM project WHERE id=?",
                        Boolean.class,
                        job.project)) vectors.purge(job.owner, job.project);
            }
        } catch (RuntimeException ex) {
            if (ex instanceof RestClientException) vectors.unavailable();
            error = "INDEX_RETRY";
            status = "RETRY_WAIT";
            metrics.incident("index");
            if (job.retries == 4)
                log.warn("index repeatedly failing task={} project={}", job.id, job.project);
            log.debug("Index job {} deferred ({})", job.id, ex.getClass().getSimpleName());
        }
        db.update(
                """
                UPDATE sub_task SET status=?,next_run_at=?,run_token=NULL,lease_until=NULL,error_code=?,retry_count=?
                WHERE id=? AND run_token=?
                """,
                status,
                now().plusSeconds(error == null ? 0 : backoff(job.retries)),
                error,
                error == null ? 0 : Math.min(job.retries + 1, 30),
                job.id,
                token);
    }

    private void mark(Kind k, long project, List<Entry> rows, String status) {
        db.batchUpdate(
                "UPDATE "
                        + k.table
                        + " SET index_status=?,indexed_at=? WHERE project_id=? AND id=? "
                        + "AND index_version=? AND index_status IN ('PENDING','FAILED')",
                rows,
                16,
                (ps, row) -> {
                    ps.setString(1, status);
                    ps.setObject(2, "INDEXED".equals(status) ? now() : null);
                    ps.setLong(3, project);
                    ps.setLong(4, row.id());
                    ps.setInt(5, row.version());
                });
    }

    List<Entry> entries(long project, Kind k) {
        String sql =
                switch (k) {
                    case CHUNKS -> "SELECT x.* FROM document_chunk x";
                    case CLAIMS ->
                            "SELECT x.*,n.name FROM knowledge_claim x JOIN knowledge_concept n ON n.id=x.concept_id";
                    case QUESTIONS ->
                            "SELECT x.* FROM artifact x JOIN project p ON x.project_id=p.id AND x.plan_version=p.plan_version"
                                    + " AND x.kind='QUESTION' AND x.status='ACCEPTED'";
                };
        return db.query(
                sql
                        + " WHERE x.project_id=? AND x.index_status IN ('PENDING','FAILED') ORDER BY x.id LIMIT 16",
                (rs, i) -> {
                    long id = rs.getLong("id");
                    int version = rs.getInt("index_version");
                    return switch (k) {
                        case CHUNKS ->
                                new Entry(
                                        id,
                                        version,
                                        rs.getString("heading_path")
                                                + " "
                                                + rs.getString("content"),
                                        Map.of(
                                                "documentId",
                                                rs.getLong("document_id"),
                                                "seq",
                                                rs.getInt("seq")));
                        case CLAIMS ->
                                new Entry(
                                        id,
                                        version,
                                        rs.getString("name")
                                                + " "
                                                + rs.getString("statement")
                                                + " "
                                                + rs.getString("conditions_json"),
                                        Map.of(
                                                "conceptId",
                                                rs.getLong("concept_id"),
                                                "reviewStatus",
                                                rs.getString("review_status")));
                        case QUESTIONS -> {
                            try {
                                var q = json.readTree(rs.getString("content_json"));
                                var evidence = json.readTree(rs.getString("evidence_json"));
                                var ids =
                                        evidence.has("conceptId")
                                                ? List.of(evidence.get("conceptId").asLong())
                                                : List.of();
                                yield new Entry(
                                        id,
                                        version,
                                        q.get("stem").asText()
                                                + " "
                                                + q.get("explanation").asText(),
                                        Map.of(
                                                "planVersion",
                                                rs.getInt("plan_version"),
                                                "itemKey",
                                                rs.getString("item_key"),
                                                "conceptIds",
                                                ids));
                            } catch (JsonProcessingException ex) {
                                throw new IllegalStateException(ex);
                            }
                        }
                    };
                },
                project);
    }
}
