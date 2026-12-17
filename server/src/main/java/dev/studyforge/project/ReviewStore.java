package dev.studyforge.project;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import dev.studyforge.generation.*;
import dev.studyforge.generation.AgentExecutor.Part;
import dev.studyforge.generation.QualityReview.*;
import dev.studyforge.retrieval.IndexSync;
import java.util.*;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

@Repository
@RequiredArgsConstructor
class ReviewStore {
    private final JdbcTemplate db;
    private final ObjectMapper json;
    private final IndexSync sync;

    record Draft(Map<String, Part> parts, Set<String> reused) {}

    Draft draft(long project, int version) {
        var parts = new LinkedHashMap<String, Part>();
        var reused = new HashSet<String>();
        db.query(
                """
            SELECT item_key,content_json,status FROM artifact WHERE project_id=? AND plan_version=?
             AND kind IN ('CHAPTER','QUIZ_BATCH') AND status IN ('STAGED','REUSED') ORDER BY id
            """,
                rs -> {
                    String key = rs.getString(1);
                    parts.put(key, decode(rs.getString(2), Part.class));
                    if ("REUSED".equals(rs.getString(3))) reused.add(key);
                },
                project,
                version);
        return new Draft(parts, reused);
    }

    Summary summary(long project) {
        var rows =
                db.queryForList(
                        """
            SELECT a.content_json FROM artifact a JOIN project p ON p.id=a.project_id AND p.plan_version=a.plan_version
            WHERE p.id=? AND p.deleted_at IS NULL AND a.kind='REPORT' AND a.status='ACCEPTED'
            """,
                        String.class,
                        project);
        return rows.isEmpty() ? null : decode(rows.getFirst(), Summary.class);
    }

    private <T> T decode(String raw, Class<T> type) {
        try {
            return json.readValue(raw, type);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException(e);
        }
    }

    private String encode(Object value) {
        try {
            return json.writeValueAsString(value);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException(e);
        }
    }

    private long item(
            long project,
            int version,
            String kind,
            String key,
            int revision,
            String state,
            Object content,
            Object refs) {
        db.update(
                """
            INSERT INTO artifact(project_id,plan_version,kind,item_key,revision,content_json,evidence_json,status)
            VALUES(?,?,?,?,?,?,?,?)
            """,
                project,
                version,
                kind,
                key,
                revision,
                encode(content),
                encode(refs),
                state);
        return db.queryForObject(
                """
            SELECT id FROM artifact WHERE project_id=? AND plan_version=? AND kind=? AND item_key=? AND revision=?
            """,
                Long.class,
                project,
                version,
                kind,
                key,
                revision);
    }

    // Runs exclusively inside Tasks.complete, after checking the version, lease and run token.
    void publish(long project, Draft draft, Result result, StudyPack pack, boolean deliverable) {
        int version = result.summary().version();
        // Atomic with publication. On rollback, the next lease can resume.
        db.update(
                "DELETE FROM review_checkpoint WHERE project_id=? AND plan_version=?",
                project,
                version);
        var containers = new HashMap<String, Long>();
        for (var entry : result.parts().entrySet()) {
            String key = entry.getKey();
            var part = entry.getValue();
            String kind = key.startsWith("CHAPTER:") ? "CHAPTER" : "QUIZ_BATCH";
            boolean changed = !part.equals(draft.parts().get(key));
            if (db.update(
                            """
                UPDATE artifact SET status=? WHERE project_id=? AND plan_version=? AND item_key=? AND kind=?
                AND status IN ('STAGED','REUSED')
                """,
                            changed ? "SUPERSEDED" : "ACCEPTED",
                            project,
                            version,
                            key,
                            kind)
                    != 1) throw new IllegalStateException("Draft missing");
            long container =
                    changed
                            ? item(
                                    project,
                                    version,
                                    kind,
                                    key,
                                    2,
                                    "ACCEPTED",
                                    part,
                                    part.evidence())
                            : db.queryForObject(
                                    """
                        SELECT id FROM artifact WHERE project_id=? AND plan_version=? AND item_key=? AND kind=? AND status='ACCEPTED'
                        """,
                                    Long.class,
                                    project,
                                    version,
                                    key,
                                    kind);
            containers.put(key, container);
        }
        var finalRound = new HashMap<String, Integer>();
        for (var t : result.trials()) finalRound.put(t.key(), t.round());
        var questions = new HashMap<String, StudyPack.Question>();
        pack.questions().forEach(q -> questions.put(q.evidenceId(), q));
        for (var t : result.trials()) {
            long id = containers.get(t.target());
            boolean pass = t.verdict() == Critic.Verdict.PASS;
            boolean last = t.round() == finalRound.get(t.key());
            if (t.question() != null) {
                var value = pass ? questions.get(t.question().evidenceId()) : t.question();
                id =
                        item(
                                project,
                                version,
                                "QUESTION",
                                t.key(),
                                t.round() + 1,
                                pass ? "ACCEPTED" : last ? "REJECTED" : "SUPERSEDED",
                                value,
                                t.source() == null ? List.of() : t.source());
            }
            String action = last && !pass ? "EXCLUDE" : t.action();
            db.update(
                    """
                INSERT INTO validation_record(artifact_id,round_no,check_type,verdict,issues_json,action,model,usage_json)
                VALUES(?,?,?,?,?,?,?,?)
                """,
                    id,
                    t.round(),
                    t.key(),
                    pass ? "PASS" : "FAIL",
                    encode(pass ? List.of() : List.of(t.verdict().name())),
                    action,
                    result.model(),
                    encode(Map.of("version", version, "target", t.target())));
        }
        item(project, version, "REPORT", "ROOT", 1, "ACCEPTED", result.summary(), List.of());
        if (!deliverable) return;
        item(
                project,
                version,
                "MANIFEST",
                "ROOT",
                1,
                "ACCEPTED",
                pack,
                pack.points().stream().map(StudyPack.Point::id).toList());
        if (db.update(
                        """
                UPDATE artifact SET index_status='PENDING' WHERE project_id=? AND plan_version=?
                AND kind='QUESTION' AND status='ACCEPTED'
                """,
                        project,
                        version)
                > 0) sync.enqueue(project, version, "QUIZ");
    }
}
