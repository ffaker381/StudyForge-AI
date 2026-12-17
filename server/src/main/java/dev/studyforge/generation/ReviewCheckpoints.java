package dev.studyforge.generation;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import dev.studyforge.task.Tasks.Claim;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.*;
import java.util.function.Supplier;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Memoize local decisions, never global acceptance. Duplicate detection runs again in slot order.
 */
@Component
@RequiredArgsConstructor
class ReviewCheckpoints {
    private final JdbcTemplate db;
    private final TransactionTemplate tx;
    private final ObjectMapper json;
    private final AgentClient agent;

    private record Key(String item, int round, String operation) {}

    private record Entry(String input, String value, String checksum) {}

    Session open(Claim claim, Plan plan) {
        return new Session(claim, plan);
    }

    final class Session {
        private final Claim claim;
        private final String scope;
        private final Map<Key, Entry> entries = new HashMap<>();

        Session(Claim claim, Plan plan) {
            this.claim = claim;
            scope =
                    hash(
                            encode(
                                    List.of(
                                            "review-v2",
                                            claim.project(),
                                            claim.version(),
                                            plan,
                                            agent.providerIdentity(),
                                            AgentClient.PROMPT_VERSION)));
            db.query(
                    """
                    SELECT item_key,round_no,operation,input_hash,result_json,result_hash
                    FROM review_checkpoint WHERE project_id=? AND plan_version=? AND model=? AND prompt_version=?
                    AND created_at>=?
                    """,
                    rs -> {
                        entries.put(
                                new Key(rs.getString(1), rs.getInt(2), rs.getString(3)),
                                new Entry(rs.getString(4), rs.getString(5), rs.getString(6)));
                    },
                    claim.project(),
                    claim.version(),
                    agent.modelName(),
                    AgentClient.PROMPT_VERSION,
                    LocalDateTime.now(ZoneOffset.UTC).minusDays(1));
        }

        <T> T compute(
                String item,
                int round,
                String operation,
                Object input,
                Class<T> type,
                Supplier<T> action) {
            var key = new Key(item, round, operation);
            String fingerprint = hash(scope + encode(key) + encode(input));
            var entry = entries.get(key);
            if (entry != null
                    && fingerprint.equals(entry.input)
                    && hash(fingerprint + entry.value).equals(entry.checksum)) {
                try {
                    T value = json.readValue(entry.value, type);
                    if (cacheable(value)) return value;
                } catch (JsonProcessingException ignored) {
                    // A damaged checkpoint is a miss. Never approve on a decode error.
                }
            }
            T result = action.get();
            if (cacheable(result)) {
                String value = encode(result);
                var saved = new Entry(fingerprint, value, hash(fingerprint + value));
                save(claim, key, saved);
                entries.put(key, saved);
            }
            return result;
        }
    }

    private boolean cacheable(Object result) {
        return result != null
                && result != Critic.Verdict.BUDGET
                && result != Critic.Verdict.UNVERIFIED;
    }

    private void save(Claim claim, Key key, Entry entry) {
        tx.executeWithoutResult(
                status -> {
                    // Same lock order as Tasks.complete. A canceled or replaced worker cannot
                    // overwrite a newer decision.
                    var deadlines =
                            db.queryForList(
                                    """
                    SELECT deadline_at FROM project WHERE id=? AND plan_version=? AND deleted_at IS NULL
                    AND status='VALIDATING' AND stage='VALIDATE' FOR UPDATE
                    """,
                                    LocalDateTime.class,
                                    claim.project(),
                                    claim.version());
                    var now = LocalDateTime.now(ZoneOffset.UTC);
                    if (deadlines.isEmpty()
                            || (deadlines.getFirst() != null && !deadlines.getFirst().isAfter(now))
                            || db.queryForList(
                                            """
                        SELECT id FROM sub_task WHERE id=? AND project_id=? AND plan_version=? AND task_type='VALIDATE'
                        AND status='RUNNING' AND run_token=? AND lease_until>? FOR UPDATE
                        """,
                                            Long.class,
                                            claim.id(),
                                            claim.project(),
                                            claim.version(),
                                            claim.token(),
                                            now)
                                    .isEmpty()) throw new StaleReview();
                    db.update(
                            """
                    DELETE FROM review_checkpoint WHERE project_id=? AND plan_version=? AND item_key=?
                    AND round_no=? AND operation=?
                    """,
                            claim.project(),
                            claim.version(),
                            key.item,
                            key.round,
                            key.operation);
                    db.update(
                            """
                    INSERT INTO review_checkpoint(project_id,plan_version,item_key,round_no,operation,model,
                    prompt_version,input_hash,result_json,result_hash,created_at) VALUES(?,?,?,?,?,?,?,?,?,?,?)
                    """,
                            claim.project(),
                            claim.version(),
                            key.item,
                            key.round,
                            key.operation,
                            agent.modelName(),
                            AgentClient.PROMPT_VERSION,
                            entry.input,
                            entry.value,
                            entry.checksum,
                            now);
                });
    }

    static class StaleReview extends RuntimeException {}

    private String encode(Object value) {
        try {
            return json.writeValueAsString(value);
        } catch (JsonProcessingException e) {
            throw new IllegalArgumentException("Invalid checkpoint input", e);
        }
    }

    private static String hash(String data) {
        try {
            return HexFormat.of()
                    .formatHex(
                            MessageDigest.getInstance("SHA-256")
                                    .digest(data.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new AssertionError(e);
        }
    }
}
