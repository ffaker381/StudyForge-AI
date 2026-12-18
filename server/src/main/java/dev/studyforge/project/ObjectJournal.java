package dev.studyforge.project;

import dev.studyforge.infrastructure.ObjectStore;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.UUID;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/** Only UUID keys issued by this application may be collected. No bucket-wide deletes. */
@Service
@Slf4j
class ObjectJournal {
    private final JdbcTemplate db;
    private final ObjectStore objects;
    private final int retentionDays;
    private static final int MAX_ATTEMPTS = 5;

    ObjectJournal(
            JdbcTemplate db,
            ObjectStore objects,
            @Value("${studyforge.objects.retention-days:-1}") int retentionDays) {
        this.db = db;
        this.objects = objects;
        this.retentionDays = retentionDays;
    }

    private static LocalDateTime now() {
        // Match due_at DATETIME(3) so immediate cleanup cannot round into the future.
        return LocalDateTime.now(ZoneOffset.UTC).truncatedTo(java.time.temporal.ChronoUnit.MILLIS);
    }

    // Autocommit the ticket before PUT. Never hold a database transaction during network I/O.
    @Transactional(propagation = Propagation.NEVER)
    public String put(long project, byte[] bytes, String type, boolean zip) {
        String key =
                project
                        + (zip ? "/exports/" : "/source/")
                        + UUID.randomUUID()
                        + (zip ? ".zip" : "");
        db.update(
                """
                INSERT INTO object_intent(object_key,project_id,reason,status,due_at)
                VALUES(?,?,'WRITE','OPEN',?)
                """,
                key,
                project,
                now().plusHours(3));
        objects.put(key, bytes, type);
        return key;
    }

    // Atomic with INSERT of document/export_file. A cleaner that won the race fences late
    // publishers.
    @Transactional(propagation = Propagation.MANDATORY)
    public void adopt(long project, String key) {
        if (db.update(
                        """
                DELETE FROM object_intent WHERE object_key=? AND project_id=? AND reason='WRITE' AND status='OPEN'
                """,
                        key,
                        project)
                != 1) throw new IllegalStateException("Object reservation expired");
    }

    void discard(String key) {
        db.update(
                """
                UPDATE object_intent SET status='READY',due_at=? WHERE object_key=? AND status='OPEN'
                """,
                now(),
                key);
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public void detach(long project, String key) {
        db.update(
                """
                INSERT INTO object_intent(object_key,project_id,reason,status,due_at)
                VALUES(?,?,'DETACH','READY',?)
                """,
                key,
                project,
                now());
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public void deleted(long project) {
        if (retentionDays < 0) return;
        var due = now().plusDays(retentionDays);
        for (String table : new String[] {"document", "export_file"}) {
            db.update(
                    """
                    INSERT INTO object_intent(object_key,project_id,reason,status,due_at)
                    SELECT object_key,project_id,'DELETE','READY',? FROM %s WHERE project_id=?
                    """
                            .formatted(table),
                    due,
                    project);
        }
    }

    record Ticket(String key, long project, String reason, int attempts) {}

    @Scheduled(fixedDelayString = "${studyforge.objects.poll-ms:15000}")
    void sweep() {
        var tickets =
                db.query(
                        """
                SELECT object_key,project_id,reason,attempts FROM object_intent
                WHERE status IN ('OPEN','READY','RUNNING') AND due_at<=? ORDER BY due_at LIMIT 32
                """,
                        (rs, i) ->
                                new Ticket(
                                        rs.getString(1),
                                        rs.getLong(2),
                                        rs.getString(3),
                                        rs.getInt(4)),
                        now());
        for (var ticket : tickets) collect(ticket);
    }

    void collect(Ticket ticket) {
        String token = UUID.randomUUID().toString();
        var time = now();
        int claimed =
                db.update(
                        """
                UPDATE object_intent SET status='RUNNING',run_token=?,due_at=?,attempts=attempts+1
                WHERE object_key=? AND project_id=? AND reason=? AND attempts=? AND due_at<=?
                  AND status IN ('OPEN','READY','RUNNING')
                """,
                        token,
                        time.plusMinutes(5),
                        ticket.key,
                        ticket.project,
                        ticket.reason,
                        ticket.attempts,
                        time);
        if (claimed == 0) return;
        String error = null;
        try {
            if (!safe(ticket)) error = "PROTECTED";
            else objects.remove(ticket.key);
        } catch (RuntimeException ex) {
            error = "REMOVE_FAILED";
        }
        if (error == null) {
            db.update(
                    "DELETE FROM object_intent WHERE object_key=? AND run_token=?",
                    ticket.key,
                    token);
            return;
        }
        boolean stop = ticket.attempts + 1 >= MAX_ATTEMPTS || error.equals("PROTECTED");
        int changed =
                db.update(
                        """
                UPDATE object_intent SET status=?,last_error=?,due_at=?,run_token=NULL
                WHERE object_key=? AND run_token=?
                """,
                        stop ? "FAILED" : "READY",
                        error,
                        now().plusSeconds(30L << Math.min(ticket.attempts, 4)),
                        ticket.key,
                        token);
        if (changed == 1 && stop)
            log.error(
                    "Object cleanup suspended project={} reason={} error={}",
                    ticket.project,
                    ticket.reason,
                    error);
    }

    private boolean safe(Ticket t) {
        String uuid = "[0-9a-f]{8}-(?:[0-9a-f]{4}-){3}[0-9a-f]{12}";
        if (!t.key.matches(t.project + "/(?:source/" + uuid + "|exports/" + uuid + "\\.zip)"))
            return false;
        boolean purge = "DELETE".equals(t.reason);
        if (purge
                && db.queryForObject(
                                "SELECT COUNT(*) FROM project WHERE id=? AND deleted_at IS NOT NULL",
                                Integer.class,
                                t.project)
                        != 1) return false;
        for (String table : new String[] {"document", "export_file"}) {
            if (db.queryForObject(
                            "SELECT COUNT(*) FROM "
                                    + table
                                    + " WHERE object_key=? AND (?=0 OR project_id<>?)",
                            Integer.class,
                            t.key,
                            purge ? 1 : 0,
                            t.project)
                    > 0) return false;
        }
        return true;
    }
}
