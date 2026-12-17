package dev.studyforge.task;

import static dev.studyforge.task.Tasks.now;

import dev.studyforge.ops.TraceScope;
import java.time.LocalDateTime;
import java.util.List;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** A user action starts a new time window. Automatic retries share the existing deadline. */
@Service
public class TaskRecovery {
    private final JdbcTemplate db;
    private final int seconds;
    private final ApplicationEventPublisher events;

    TaskRecovery(
            JdbcTemplate db,
            ApplicationEventPublisher events,
            @Value("${studyforge.jobs.deadline-seconds:1800}") int seconds) {
        if (seconds < 1)
            throw new IllegalArgumentException("TASK_DEADLINE_SECONDS must be positive");
        this.db = db;
        this.events = events;
        this.seconds = seconds;
    }

    record Changed(long project) {}

    void changed(long project) {
        events.publishEvent(new Changed(project));
    }

    void begin(long project) {
        changed(project);
        String trace = TraceScope.id() == null ? TraceScope.fresh() : TraceScope.id();
        db.update(
                "UPDATE project SET deadline_at=?,trace_id=? WHERE id=?",
                now().plusSeconds(seconds),
                trace,
                project);
        events.publishEvent(new Started(project, trace));
    }

    @org.springframework.context.event.EventListener(
            org.springframework.boot.context.event.ApplicationReadyEvent.class)
    public void initializeLegacyRuns() {
        // Active projects created before V8 get a full window on first recovery.
        db.update(
                """
                UPDATE project SET deadline_at=? WHERE deadline_at IS NULL AND deleted_at IS NULL
                AND status IN ('ANALYZING','GENERATING','VALIDATING','EXPORTING')
                """,
                now().plusSeconds(seconds));
    }

    List<Long> overdue() {
        return db.queryForList(
                """
                SELECT id FROM project WHERE deadline_at<=? AND deleted_at IS NULL
                ORDER BY deadline_at LIMIT 32
                """,
                Long.class,
                now());
    }

    @Transactional
    public void expire(long project) {
        // Recheck after locking. A stale sweep must not cancel a replay or a new version.
        var rows =
                db.queryForList(
                        """
                SELECT plan_version FROM project WHERE id=? AND deleted_at IS NULL AND deadline_at<=?
                AND status IN ('ANALYZING','GENERATING','VALIDATING','EXPORTING') FOR UPDATE
                """,
                        Integer.class,
                        project,
                        now());
        if (rows.isEmpty()) return;
        int version = rows.getFirst();
        var ids =
                db.queryForList(
                        """
                SELECT id FROM sub_task WHERE project_id=? AND plan_version=? AND task_type<>'INDEX'
                AND status IN ('PENDING','RETRY_WAIT','RUNNING')
                ORDER BY CASE WHEN status='RUNNING' THEN 0 ELSE 1 END,id FOR UPDATE
                """,
                        Long.class,
                        project,
                        version);
        if (ids.isEmpty()) return;
        long first = ids.getFirst();
        db.update(
                """
                UPDATE sub_task SET status='CANCELED',run_token=NULL,lease_until=NULL,dispatch_until=NULL
                WHERE project_id=? AND plan_version=? AND task_type<>'INDEX'
                AND status IN ('PENDING','RETRY_WAIT','RUNNING')
                """,
                project,
                version);
        db.update(
                """
                UPDATE sub_task SET status='FAILED',error_code='DEADLINE_EXCEEDED',
                error_message='任务超过总时限，已停止运行，可手动重试' WHERE id=?
                """,
                first);
        archive(first);
        db.update(
                """
                UPDATE project SET status='FAILED',deadline_at=NULL,lock_version=lock_version+1 WHERE id=?
                """,
                project);
    }

    record Started(long project, String trace) {}

    record Failed(
            long project, long task, String phase, String trace, String code, boolean retry) {}

    record Replayed(long task, String previous, String trace) {}

    void retrying(Tasks.Claim c, String code) {
        changed(c.project());
        events.publishEvent(
                new Failed(c.project(), c.id(), c.type().name(), c.traceId(), code, true));
    }

    void archive(long id) {
        var failed =
                db.queryForObject(
                        """
                SELECT p.id,t.task_type,p.trace_id,t.error_code FROM sub_task t JOIN project p ON p.id=t.project_id
                WHERE t.id=? AND t.status='FAILED' FOR UPDATE
                """,
                        (rs, i) ->
                                new Failed(
                                        rs.getLong(1),
                                        id,
                                        rs.getString(2),
                                        rs.getString(3),
                                        rs.getString(4),
                                        false),
                        id);
        db.update(
                """
                INSERT INTO task_failure(project_id,task_id,plan_version,task_type,attempt,error_code,failed_at,trace_id)
                SELECT project_id,id,plan_version,task_type,attempt,error_code,?,? FROM sub_task WHERE id=? AND status='FAILED'
                """,
                now(),
                failed.trace(),
                id);
        events.publishEvent(failed);
        changed(failed.project());
    }

    void replay(long id) {
        var previous =
                db.queryForList(
                        "SELECT trace_id FROM task_failure WHERE task_id=? AND replayed_at IS NULL FOR UPDATE",
                        String.class,
                        id);
        if (!previous.isEmpty())
            events.publishEvent(new Replayed(id, previous.getFirst(), TraceScope.id()));
        db.update(
                "UPDATE task_failure SET replayed_at=? WHERE task_id=? AND replayed_at IS NULL",
                now(),
                id);
    }

    public record Failure(
            long taskId,
            int version,
            String phase,
            int attempt,
            String code,
            LocalDateTime failedAt,
            LocalDateTime replayedAt,
            String traceId) {}

    List<Failure> history(long owner, long project) {
        return db.query(
                """
                SELECT f.* FROM task_failure f JOIN project p ON p.id=f.project_id
                WHERE p.user_id=? AND p.id=? AND p.deleted_at IS NULL ORDER BY f.id DESC LIMIT 100
                """,
                (rs, i) ->
                        new Failure(
                                rs.getLong("task_id"),
                                rs.getInt("plan_version"),
                                rs.getString("task_type"),
                                rs.getInt("attempt"),
                                rs.getString("error_code"),
                                rs.getObject("failed_at", LocalDateTime.class),
                                rs.getObject("replayed_at", LocalDateTime.class),
                                rs.getString("trace_id")),
                owner,
                project);
    }
}
