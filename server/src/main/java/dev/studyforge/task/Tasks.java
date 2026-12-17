package dev.studyforge.task;

import static dev.studyforge.task.Phase.*;

import dev.studyforge.generation.Plan;
import java.time.*;
import java.util.*;
import java.util.concurrent.ThreadLocalRandom;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

/**
 * Acquire project before task rows on every state transition. No network calls in these
 * transactions.
 */
@Service
public class Tasks {
    public record Message(long id, int version) {}

    record ProjectRow(long owner, int version, String status, String stage) {}

    public record Unit(
            long id,
            int version,
            Phase type,
            String target,
            String status,
            int attempt,
            int retryCount,
            String errorCode,
            String errorMessage,
            String dispatchStatus,
            LocalDateTime createdAt,
            LocalDateTime updatedAt) {}

    public record Snapshot(
            long projectId,
            int version,
            String status,
            String stage,
            int completed,
            int total,
            int failed,
            List<Unit> tasks,
            Instant time) {
        public boolean active() {
            return Arrays.stream(Phase.values()).anyMatch(p -> p.projectState.equals(status));
        }
    }

    public record Claim(
            long id,
            int version,
            long owner,
            long project,
            Phase type,
            String target,
            String token,
            int retries,
            String traceId,
            long queueMillis) {}

    private final JdbcTemplate db;
    private final int lease;

    private final TaskRecovery recovery;

    public Tasks(
            JdbcTemplate db,
            TaskRecovery recovery,
            @Value("${studyforge.jobs.lease-seconds}") int lease) {
        this.db = db;
        this.recovery = recovery;
        this.lease = Math.max(6, lease);
    }

    static LocalDateTime now() {
        // Match DATETIME(3) so an immediate claim cannot fall before a rounded-up due time.
        return LocalDateTime.now(ZoneOffset.UTC).truncatedTo(java.time.temporal.ChronoUnit.MILLIS);
    }

    private ProjectRow project(long id, Long owner, boolean lock) {
        var rows =
                db.query(
                        "SELECT user_id,plan_version,status,stage FROM project WHERE id=? AND deleted_at IS NULL"
                                + (lock ? " FOR UPDATE" : ""),
                        (rs, i) ->
                                new ProjectRow(
                                        rs.getLong(1),
                                        rs.getInt(2),
                                        rs.getString(3),
                                        rs.getString(4)),
                        id);
        if (rows.isEmpty() || (owner != null && rows.getFirst().owner() != owner))
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "项目不存在");
        return rows.getFirst();
    }

    private ResponseStatusException conflict() {
        return new ResponseStatusException(HttpStatus.CONFLICT, "当前状态不允许此操作，请刷新项目");
    }

    public Snapshot snapshot(long owner, long projectId) {
        // One statement gives SSE and polling the same consistent view, including an empty draft.
        return db.query(
                """
                SELECT p.plan_version AS current_version,p.status AS project_status,p.stage,
                       t.id,t.plan_version,t.task_type,t.target_key,t.status,t.attempt,t.retry_count,
                       t.error_code,t.error_message,t.dispatch_status,t.created_at,t.updated_at
                FROM project p LEFT JOIN sub_task t ON t.project_id=p.id AND t.task_type<>'INDEX'
                     AND (t.plan_version=0 OR t.plan_version=p.plan_version)
                WHERE p.id=? AND p.user_id=? AND p.deleted_at IS NULL ORDER BY t.id
                """,
                rs -> {
                    if (!rs.next())
                        throw new ResponseStatusException(HttpStatus.NOT_FOUND, "项目不存在");
                    var p =
                            new ProjectRow(
                                    owner,
                                    rs.getInt("current_version"),
                                    rs.getString("project_status"),
                                    rs.getString("stage"));
                    var units = new ArrayList<Unit>();
                    do {
                        if (rs.getObject("id") != null)
                            units.add(
                                    new Unit(
                                            rs.getLong("id"),
                                            rs.getInt("plan_version"),
                                            Phase.valueOf(rs.getString("task_type")),
                                            rs.getString("target_key"),
                                            rs.getString("status"),
                                            rs.getInt("attempt"),
                                            rs.getInt("retry_count"),
                                            rs.getString("error_code"),
                                            rs.getString("error_message"),
                                            rs.getString("dispatch_status"),
                                            rs.getObject("created_at", LocalDateTime.class),
                                            rs.getObject("updated_at", LocalDateTime.class)));
                    } while (rs.next());
                    return summarize(projectId, p, units);
                },
                projectId,
                owner);
    }

    private Snapshot summarize(long projectId, ProjectRow p, List<Unit> units) {
        int done = (int) units.stream().filter(t -> t.status.equals("SUCCEEDED")).count();
        int failed = (int) units.stream().filter(t -> t.status.equals("FAILED")).count();
        int parseCount = (int) units.stream().filter(t -> t.type == PARSE).count();
        boolean legacy = units.stream().anyMatch(t -> t.type == PARSE && t.target.equals("ROOT"));
        int generation = (int) units.stream().filter(t -> t.type == GENERATE).count();
        boolean planned =
                units.stream().anyMatch(t -> t.type == PLAN) || p.status.equals("ANALYZING");
        int total =
                Math.max(1, parseCount)
                        + (legacy ? 0 : 1)
                        + (planned ? 1 : 0)
                        + (p.version == 0 ? 0 : generation + 2);
        if (Set.of("COMPLETED", "PARTIAL_SUCCESS").contains(p.status)) done = total; // M1 imports
        return new Snapshot(
                projectId, p.version, p.status, p.stage, done, total, failed, units, Instant.now());
    }

    private void state(long id, int version, String status, String stage) {
        boolean active = Arrays.stream(values()).anyMatch(p -> p.projectState.equals(status));
        db.update(
                """
            UPDATE project SET status=?,stage=?,plan_version=?,lock_version=lock_version+1,
              deadline_at=CASE WHEN ?=1 THEN deadline_at ELSE NULL END WHERE id=?
            """,
                status,
                stage,
                version,
                active ? 1 : 0,
                id);
    }

    private void enqueue(long id, int version, Phase phase) {
        state(id, version, phase.projectState, phase.name());
        db.update(
                """
            INSERT INTO sub_task(project_id,plan_version,task_type,next_run_at) VALUES(?,?,?,?)
            """,
                id,
                version,
                phase.name(),
                now());
    }

    @Transactional
    public void start(long owner, long projectId, Phase phase) {
        start(owner, projectId, phase, 0);
    }

    @Transactional
    public void start(long owner, long projectId, Phase phase, int revision) {
        var p = project(projectId, owner, true);
        if (phase == PARSE) {
            if (!p.status.equals("DRAFT")) return;
            var docs =
                    db.queryForList(
                            "SELECT id FROM document WHERE project_id=? ORDER BY id",
                            Long.class,
                            projectId);
            if (docs.isEmpty()) throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "请先上传资料");
            recovery.begin(projectId);
            state(projectId, 0, "ANALYZING", "PARSE");
            for (long doc : docs)
                db.update(
                        """
                    INSERT INTO sub_task(project_id,plan_version,task_type,target_key,next_run_at)
                    VALUES(?,0,'PARSE',?,?)
                    """,
                        projectId,
                        Long.toString(doc),
                        now());
        } else {
            var plan =
                    Plan.read(
                            db.queryForObject(
                                    "SELECT plan_json FROM project WHERE id=?",
                                    String.class,
                                    projectId));
            if (plan != null && plan.revision() != revision) throw conflict();
            if (p.version > 1) throw conflict();
            if (p.version == 1) return;
            if (!p.status.equals("WAIT_CONFIRM")) throw conflict();
            recovery.begin(projectId);
            if (plan == null) { // M3 drafts predate editable outlines.
                enqueue(projectId, 1, GENERATE);
                return;
            }
            var jobs = plan.jobs();
            if (jobs.isEmpty()) throw conflict();
            state(projectId, 1, GENERATE.projectState, GENERATE.name());
            for (var job : jobs)
                db.update(
                        """
                INSERT INTO sub_task(project_id,plan_version,task_type,target_key,next_run_at)
                VALUES(?,1,'GENERATE',?,?)
                """,
                        projectId,
                        job.key(),
                        now());
        }
    }

    /**
     * Copy verified inputs, never a previous manifest or ZIP. Old tokens cannot commit to this
     * version.
     */
    @Transactional
    public void regenerate(long owner, long projectId, int version, String target) {
        var p = project(projectId, owner, true);
        if (p.version != version || !Set.of("COMPLETED", "PARTIAL_SUCCESS").contains(p.status))
            throw conflict();
        var plan =
                Plan.read(
                        db.queryForObject(
                                "SELECT plan_json FROM project WHERE id=?",
                                String.class,
                                projectId));
        if (plan == null || plan.jobs().stream().noneMatch(j -> j.key().equals(target)))
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "请选择已确认大纲中的章节或题批");
        recovery.begin(projectId);
        int next = version + 1;
        int copied =
                db.update(
                        """
            INSERT INTO artifact(project_id,plan_version,kind,item_key,content_json,evidence_json,status)
            SELECT project_id,?,kind,item_key,content_json,evidence_json,'REUSED'
              FROM artifact WHERE project_id=? AND plan_version=? AND kind IN ('CHAPTER','QUIZ_BATCH')
              AND item_key<>? AND status='ACCEPTED'
            """,
                        next,
                        projectId,
                        version,
                        target);
        if (copied != plan.jobs().size() - 1) throw conflict();
        db.update(
                """
            INSERT INTO sub_task(project_id,plan_version,task_type,target_key,next_run_at)
            VALUES(?,?,'GENERATE',?,?)
            """,
                projectId,
                next,
                target,
                now());
        state(projectId, next, GENERATE.projectState, GENERATE.name());
    }

    @Transactional
    public void cancel(long owner, long projectId) {
        var p = project(projectId, owner, true);
        if (p.status.equals("CANCELED")) return;
        if (cancelPending(projectId) == 0) throw conflict();
        state(projectId, p.version, "CANCELED", p.stage);
        recovery.changed(projectId);
    }

    public int cancelPending(long projectId) {
        return db.update(
                """
            UPDATE sub_task SET status='CANCELED',run_token=NULL,lease_until=NULL,dispatch_until=NULL
            WHERE project_id=? AND task_type<>'INDEX' AND status IN ('RUNNING','PENDING','RETRY_WAIT')
            """,
                projectId);
    }

    @Transactional
    public void retry(long owner, long projectId, long id) {
        var p = project(projectId, owner, true);
        if (!Set.of("FAILED", "CANCELED").contains(p.status)) throw conflict();
        int changed =
                db.update(
                        """
            UPDATE sub_task SET status='PENDING',dispatch_status='NEW',dispatch_until=NULL,retry_count=0,
              next_run_at=?,error_message=NULL,error_code=NULL
            WHERE id=? AND project_id=? AND plan_version=? AND task_type=? AND status=?
              AND (error_code IS NULL OR error_code<>'NO_DELIVERABLE')
            """,
                        now(),
                        id,
                        projectId,
                        p.version,
                        p.stage,
                        p.status);
        if (changed == 0) throw conflict();
        if (Set.of("PARSE", "GENERATE").contains(p.stage)) {
            db.update(
                    """
                    UPDATE sub_task SET status='PENDING',next_run_at=?,dispatch_status='NEW',retry_count=0,
                      error_code=NULL,error_message=NULL WHERE project_id=? AND plan_version=? AND task_type=? AND status='CANCELED'
                    """,
                    now(),
                    projectId,
                    p.version,
                    p.stage);
        }
        recovery.replay(id);
        recovery.begin(projectId);
        state(projectId, p.version, Phase.valueOf(p.stage).projectState, p.stage);
    }

    public List<TaskRecovery.Failure> failures(long owner, long projectId) {
        project(projectId, owner, false);
        return recovery.history(owner, projectId);
    }

    @Transactional
    public Claim claim(Message message) {
        var ids =
                db.queryForList(
                        "SELECT project_id FROM sub_task WHERE id=? AND plan_version=?",
                        Long.class,
                        message.id,
                        message.version);
        if (ids.isEmpty()) return null;
        long projectId = ids.getFirst();
        var rows =
                db.query(
                        """
              SELECT user_id,stage,status,deadline_at FROM project WHERE id=? AND plan_version=? AND deleted_at IS NULL FOR UPDATE
              """,
                        (rs, i) -> {
                            var deadline = rs.getObject("deadline_at", LocalDateTime.class);
                            if (deadline != null && !deadline.isAfter(now())) return null;
                            return new ProjectRow(
                                    rs.getLong(1),
                                    message.version,
                                    rs.getString(3),
                                    rs.getString(2));
                        },
                        projectId,
                        message.version);
        if (rows.isEmpty() || rows.getFirst() == null) return null;
        var p = rows.getFirst();
        Phase phase =
                Arrays.stream(values())
                        .filter(t -> t.projectState.equals(p.status) && t.name().equals(p.stage))
                        .findFirst()
                        .orElse(null);
        if (phase == null) return null;
        String token = UUID.randomUUID().toString();
        var time = now();
        int changed =
                db.update(
                        """
            UPDATE sub_task SET status='RUNNING',dispatch_status='RECEIVED',run_token=?,lease_until=?,
              attempt=attempt+1, error_code=NULL,error_message=NULL
            WHERE id=? AND plan_version=? AND task_type=? AND status IN ('PENDING','RETRY_WAIT') AND next_run_at<=?
            """,
                        token,
                        time.plusSeconds(lease),
                        message.id,
                        message.version,
                        phase.name(),
                        time);
        if (changed == 0) return null;
        recovery.changed(projectId);
        return db.queryForObject(
                """
                SELECT t.target_key,t.retry_count,p.trace_id,t.next_run_at FROM sub_task t
                JOIN project p ON p.id=t.project_id WHERE t.id=? FOR UPDATE
                """,
                (rs, i) ->
                        new Claim(
                                message.id,
                                message.version,
                                p.owner,
                                projectId,
                                phase,
                                rs.getString(1),
                                token,
                                rs.getInt(2),
                                rs.getString(3),
                                Duration.between(rs.getObject(4, LocalDateTime.class), time)
                                        .toMillis()),
                message.id);
    }

    boolean renew(Claim c) {
        var time = now();
        return db.update(
                        """
            UPDATE sub_task SET lease_until=? WHERE id=? AND status='RUNNING' AND run_token=? AND lease_until>?
            AND EXISTS (SELECT 1 FROM project WHERE id=? AND deleted_at IS NULL AND (deadline_at IS NULL OR deadline_at>?))
            """,
                        time.plusSeconds(lease),
                        c.id,
                        c.token,
                        time,
                        c.project,
                        time)
                == 1;
    }

    private boolean current(Claim c) {
        // Read the clock after obtaining the project lock, even when another transaction held it
        // for a long time.
        return Boolean.TRUE.equals(
                db.query(
                        """
            SELECT deadline_at FROM project WHERE id=? AND deleted_at IS NULL AND plan_version=? AND status=? AND stage=? FOR UPDATE
            """,
                        rs -> {
                            if (!rs.next()) return false;
                            var deadline = rs.getObject("deadline_at", LocalDateTime.class);
                            return deadline == null || deadline.isAfter(now());
                        },
                        c.project,
                        c.version,
                        c.type.projectState,
                        c.type.name()));
    }

    @Transactional
    public boolean complete(Claim c, TaskWork.Prepared work) {
        if (!current(c)) return false;
        if (db.update(
                        """
            UPDATE sub_task SET status='SUCCEEDED',checkpoint_json=?,run_token=NULL,lease_until=NULL
            WHERE id=? AND status='RUNNING' AND run_token=? AND lease_until>?
            """,
                        work.checkpoint(),
                        c.id,
                        c.token,
                        now())
                != 1) return false;
        work.commit().run();
        recovery.changed(c.project);
        if (work.empty()) {
            db.update(
                    "UPDATE sub_task SET status='FAILED',error_code='NO_DELIVERABLE',error_message='没有通过审核的可交付内容，请查看质量报告' WHERE id=?",
                    c.id);
            recovery.archive(c.id);
            state(c.project, c.version, "FAILED", c.type.name());
            return true;
        }
        switch (c.type) {
            case PARSE -> {
                int remaining =
                        db.queryForObject(
                                """
                    SELECT COUNT(*) FROM sub_task WHERE project_id=? AND task_type='PARSE' AND status<>'SUCCEEDED'
                    """,
                                Integer.class,
                                c.project);
                if (remaining == 0) enqueue(c.project, 0, MERGE);
            }
            case MERGE -> enqueue(c.project, 0, PLAN);
            case PLAN -> state(c.project, 0, "WAIT_CONFIRM", "OUTLINE");
            case GENERATE -> {
                int remaining =
                        db.queryForObject(
                                """
                    SELECT COUNT(*) FROM sub_task WHERE project_id=? AND plan_version=? AND task_type='GENERATE'
                    AND status<>'SUCCEEDED'
                    """,
                                Integer.class,
                                c.project,
                                c.version);
                if (remaining == 0) enqueue(c.project, c.version, VALIDATE);
            }
            case VALIDATE -> enqueue(c.project, c.version, EXPORT);
            case EXPORT ->
                    state(
                            c.project,
                            c.version,
                            work.partial() ? "PARTIAL_SUCCESS" : "COMPLETED",
                            "EXPORT");
        }
        return true;
    }

    List<Claim> expired() {
        return db.query(
                """
            SELECT t.*,p.user_id,p.trace_id FROM sub_task t JOIN project p ON p.id=t.project_id
             WHERE t.task_type<>'INDEX' AND t.status='RUNNING' AND t.lease_until<=? AND p.deleted_at IS NULL LIMIT 64
            """,
                (rs, i) ->
                        new Claim(
                                rs.getLong("id"),
                                rs.getInt("plan_version"),
                                rs.getLong("user_id"),
                                rs.getLong("project_id"),
                                Phase.valueOf(rs.getString("task_type")),
                                rs.getString("target_key"),
                                rs.getString("run_token"),
                                rs.getInt("retry_count"),
                                rs.getString("trace_id"),
                                0),
                now());
    }

    @Transactional
    public void fail(Claim c, String code, String error, boolean permanent) {
        if (!current(c)) return;
        boolean expired = "LEASE_EXPIRED".equals(code);
        boolean retry = !permanent && c.retries < 3;
        var time = now();
        var next =
                time.plusSeconds(1L << c.retries)
                        .plusNanos(ThreadLocalRandom.current().nextInt(500_000_000));
        int n =
                db.update(
                        """
            UPDATE sub_task SET status=?,dispatch_status='NEW',dispatch_until=NULL,next_run_at=?,
              retry_count=?,run_token=NULL,lease_until=NULL,error_code=?,error_message=?
            WHERE id=? AND status='RUNNING' AND run_token=? AND
            """
                                + (expired ? "lease_until<=?" : "lease_until>?"),
                        retry ? "RETRY_WAIT" : "FAILED",
                        next,
                        c.retries + (retry ? 1 : 0),
                        code,
                        error,
                        c.id,
                        c.token,
                        time);
        if (n == 1 && retry) recovery.retrying(c, code);
        if (n == 1 && !retry) {
            recovery.archive(c.id);
            cancelPending(c.project);
            state(c.project, c.version, "FAILED", c.type.name());
        }
    }
}
