package dev.studyforge.task;

import static dev.studyforge.task.Tasks.now;

import dev.studyforge.task.Tasks.Message;
import java.util.List;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

/** Each reservation commits before network I/O. Sending and claiming never share a transaction. */
@Repository
@RequiredArgsConstructor
class DispatchStore {
    private final JdbcTemplate db;

    void reject(byte[] body, String reason) {
        try {
            var digest = java.security.MessageDigest.getInstance("SHA-256").digest(body);
            db.update(
                    "INSERT INTO message_rejection(digest,reason,rejected_at) VALUES(?,?,?)",
                    java.util.HexFormat.of().formatHex(digest),
                    reason,
                    now());
        } catch (org.springframework.dao.DuplicateKeyException recorded) {
            // Another delivery already persisted this digest.
        } catch (java.security.NoSuchAlgorithmException impossible) {
            throw new IllegalStateException(impossible);
        }
    }

    String type(Message message) {
        var types =
                db.queryForList(
                        "SELECT task_type FROM sub_task WHERE id=? AND plan_version=?",
                        String.class,
                        message.id(),
                        message.version());
        return types.isEmpty() ? null : types.getFirst();
    }

    record Ready(Message message, long owner, long project, String trace, String phase) {}

    List<Ready> due() {
        var time = now();
        return db.query(
                """
            SELECT t.id,t.plan_version,p.user_id,t.project_id,p.trace_id,t.task_type FROM sub_task t JOIN project p ON p.id=t.project_id
            WHERE p.deleted_at IS NULL AND t.task_type<>'INDEX' AND p.plan_version=t.plan_version AND t.status IN ('PENDING','RETRY_WAIT')
            AND (p.deadline_at IS NULL OR p.deadline_at>?) AND t.next_run_at<=? AND (t.dispatch_until IS NULL OR t.dispatch_until<=?)
            ORDER BY t.next_run_at,t.id LIMIT 32
            """,
                (rs, i) ->
                        new Ready(
                                new Message(rs.getLong(1), rs.getInt(2)),
                                rs.getLong(3),
                                rs.getLong(4),
                                rs.getString(5),
                                rs.getString(6)),
                time,
                time,
                time);
    }

    boolean reserve(long id) {
        var time = now();
        return db.update(
                        """
            UPDATE sub_task SET dispatch_status='SENDING',dispatch_until=? WHERE id=?
              AND status IN ('PENDING','RETRY_WAIT') AND next_run_at<=?
              AND (dispatch_until IS NULL OR dispatch_until<=?)
            """,
                        time.plusSeconds(15),
                        id,
                        time,
                        time)
                == 1;
    }

    void dispatched(long id, String status) {
        if ("SENT".equals(status)) {
            db.update(
                    """
                UPDATE sub_task SET dispatch_status='SENT' WHERE id=? AND dispatch_status='SENDING'
                  AND status IN ('PENDING','RETRY_WAIT')
                """,
                    id);
        } else {
            db.update(
                    """
                UPDATE sub_task SET dispatch_status=?,dispatch_until=NULL,next_run_at=?
                WHERE id=? AND status IN ('PENDING','RETRY_WAIT')
                """,
                    status,
                    now().plusSeconds(1),
                    id);
        }
    }
}
