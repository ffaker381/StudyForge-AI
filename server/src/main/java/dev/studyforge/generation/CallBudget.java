package dev.studyforge.generation;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import dev.studyforge.task.Tasks.Claim;
import java.time.LocalDateTime;
import java.util.*;
import java.util.function.UnaryOperator;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

@Component
public class CallBudget {
    public static class Exhausted extends RuntimeException {}

    public record Event(
            String role,
            String target,
            String model,
            int input,
            int output,
            long millis,
            String code) {}

    public record Usage(int calls, long tokens, int maxCalls, long maxTokens, List<Event> events) {}

    private final JdbcTemplate db;
    private final TransactionTemplate tx;
    private final ObjectMapper json;
    private final int calls;
    private final long tokens;

    public CallBudget(
            JdbcTemplate db,
            TransactionTemplate tx,
            ObjectMapper json,
            @Value("${studyforge.model.call-budget}") int calls,
            @Value("${studyforge.model.token-budget}") long tokens) {
        this.db = db;
        this.tx = tx;
        this.json = json;
        this.calls = calls;
        this.tokens = tokens;
    }

    public Usage read(long project) {
        var raw =
                db.queryForObject(
                        "SELECT usage_json FROM project WHERE id=?", String.class, project);
        try {
            if (raw == null) return new Usage(0, 0, calls, tokens, List.of());
            var saved = json.readValue(raw, Usage.class);
            return new Usage(saved.calls, saved.tokens, calls, tokens, saved.events);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException(e);
        }
    }

    private LocalDateTime update(long project, UnaryOperator<Usage> action) {
        return tx.execute(
                status -> {
                    var deadline =
                            db.queryForObject(
                                    "SELECT deadline_at FROM project WHERE id=? FOR UPDATE",
                                    LocalDateTime.class,
                                    project);
                    var usage = action.apply(read(project));
                    try {
                        db.update(
                                "UPDATE project SET usage_json=? WHERE id=?",
                                json.writeValueAsString(usage),
                                project);
                    } catch (JsonProcessingException e) {
                        throw new IllegalStateException(e);
                    }
                    return deadline;
                });
    }

    LocalDateTime deadline(long project) {
        return db.queryForObject(
                "SELECT deadline_at FROM project WHERE id=?", LocalDateTime.class, project);
    }

    public LocalDateTime reserve(Claim claim, int amount) {
        return update(
                claim.project(),
                u -> {
                    if (db.queryForObject(
                                    """
                SELECT COUNT(*) FROM sub_task t JOIN project p ON p.id=t.project_id
                WHERE t.id=? AND t.project_id=? AND t.status='RUNNING'
                AND (p.deadline_at IS NULL OR p.deadline_at>?)
                AND run_token=? AND lease_until>?
                """,
                                    Integer.class,
                                    claim.id(),
                                    claim.project(),
                                    java.time.LocalDateTime.now(java.time.ZoneOffset.UTC),
                                    claim.token(),
                                    java.time.LocalDateTime.now(java.time.ZoneOffset.UTC))
                            == 0) throw new IllegalStateException("Inactive worker");
                    if (u.calls >= calls || u.tokens + amount > tokens) throw new Exhausted();
                    // A lost response keeps its conservative charge, including across process
                    // restarts.
                    return new Usage(u.calls + 1, u.tokens + amount, calls, tokens, u.events);
                });
    }

    public void settle(long project, int amount, Event event) {
        update(
                project,
                u -> {
                    var events = new ArrayList<>(u.events);
                    events.add(event);
                    long charge = event.input < 0 ? amount : (long) event.input + event.output;
                    return new Usage(u.calls, u.tokens - amount + charge, calls, tokens, events);
                });
    }
}
