package dev.studyforge.generation;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import dev.studyforge.generation.StudyPack.Point;
import dev.studyforge.retrieval.Retrieval;
import dev.studyforge.task.Tasks.Claim;
import java.util.*;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.client.RestClientException;

/** Persist ranked chunk IDs, never the content. All batches share the first committed ranking. */
@Component
@RequiredArgsConstructor
class EvidenceSelector {
    private final Retrieval retrieval;
    private final dev.studyforge.ops.ForgeMetrics metrics;
    private final JdbcTemplate db;
    private final TransactionTemplate tx;
    private final ObjectMapper json;

    record Rank(List<Long> chunks, boolean degraded) {}

    private Map<String, Rank> read(long project, boolean lock) {
        String raw =
                db.queryForObject(
                        "SELECT evidence_rank_json FROM project WHERE id=?"
                                + (lock ? " FOR UPDATE" : ""),
                        String.class,
                        project);
        if (raw == null) return new LinkedHashMap<>();
        try {
            return json.readValue(raw, new TypeReference<LinkedHashMap<String, Rank>>() {});
        } catch (JsonProcessingException invalid) {
            throw new IllegalStateException("Invalid evidence order", invalid);
        }
    }

    Rank select(Claim task, Plan plan, int chapter, String goal) {
        String key = plan.revision() + ":" + chapter;
        var existing = read(task.project(), false).get(key);
        if (existing != null) return existing;
        var selected = lookup(task, plan.chapters().get(chapter), goal);
        // Retrieval and embedding run outside the project lock. The winning task must still own its
        // lease.
        return tx.execute(
                status -> {
                    var ranks = read(task.project(), true);
                    if (ranks.containsKey(key)) return ranks.get(key);
                    ranks.put(key, selected);
                    try {
                        var now = java.time.LocalDateTime.now(java.time.ZoneOffset.UTC);
                        int written =
                                db.update(
                                        """
                    UPDATE project SET evidence_rank_json=?
                    WHERE id=? AND user_id=? AND plan_version=? AND deleted_at IS NULL AND status='GENERATING'
                      AND (deadline_at IS NULL OR deadline_at>?)
                      AND EXISTS(SELECT 1 FROM sub_task WHERE id=? AND project_id=? AND plan_version=?
                        AND task_type='GENERATE' AND status='RUNNING' AND run_token=? AND lease_until>?)
                    """,
                                        json.writeValueAsString(ranks),
                                        task.project(),
                                        task.owner(),
                                        task.version(),
                                        now,
                                        task.id(),
                                        task.project(),
                                        task.version(),
                                        task.token(),
                                        now);
                        if (written != 1)
                            throw new IllegalStateException("Expired generation lease");
                        return selected;
                    } catch (JsonProcessingException invalid) {
                        throw new IllegalStateException(invalid);
                    }
                });
    }

    static String query(Plan.Chapter chapter, String intent) {
        return String.join(
                        " ",
                        clip(chapter.title(), 80),
                        clip(chapter.focus(), 110),
                        clip(intent, 108))
                .strip();
    }

    private static String clip(String text, int max) {
        if (text.length() <= max) return text;
        return text.substring(0, Character.isHighSurrogate(text.charAt(max - 1)) ? max - 1 : max);
    }

    Rank lookup(Claim task, Plan.Chapter chapter, String goal) {
        var scores = new LinkedHashMap<Long, Double>();
        boolean degraded = false;
        for (var query : GoalReview.queries(chapter, goal)) {
            if (Thread.currentThread().isInterrupted())
                throw new IllegalStateException("Interrupted retrieval");
            try {
                var result = retrieval.search(task.owner(), task.project(), query, null);
                degraded |= result.degraded();
                var ids =
                        result.hits().stream()
                                .map(Retrieval.Hit::chunkId)
                                .distinct()
                                .limit(32)
                                .toList();
                for (int i = 0; i < ids.size(); i++)
                    scores.merge(ids.get(i), 1.0 / (61 + i), Double::sum);
            } catch (RestClientException | IllegalStateException offline) {
                if (Thread.currentThread().isInterrupted()) throw offline;
                degraded = true;
            }
        }
        metrics.decision(
                degraded
                        ? dev.studyforge.ops.ForgeMetrics.Decision.RETRIEVAL_DEGRADED
                        : dev.studyforge.ops.ForgeMetrics.Decision.RETRIEVAL_OK);
        return new Rank(
                scores.entrySet().stream()
                        .sorted(Map.Entry.<Long, Double>comparingByValue().reversed())
                        .limit(32)
                        .map(Map.Entry::getKey)
                        .toList(),
                degraded);
    }

    private static int rankOf(Point point, Map<Long, Integer> position) {
        int best = Integer.MAX_VALUE;
        for (var source : point.sources())
            best = Math.min(best, position.getOrDefault(source.chunkId(), Integer.MAX_VALUE));
        return best;
    }

    static List<Point> order(Plan.Chapter chapter, List<Point> points, Rank rank) {
        var allowed = new HashSet<>(chapter.conceptIds());
        var position = new HashMap<Long, Integer>();
        for (int i = 0; i < rank.chunks.size(); i++) position.putIfAbsent(rank.chunks.get(i), i);
        var focus = chapter.focus().strip();
        var sorted =
                points.stream()
                        .filter(p -> allowed.contains(p.conceptId()) && !p.sources().isEmpty())
                        .sorted(
                                Comparator.comparingInt((Point p) -> rankOf(p, position))
                                        .thenComparing(
                                                p -> !focus.isEmpty() && !p.text().contains(focus)))
                        .toList();
        // Apply coverage and diversity only within bands of three hits. Unranked points come last.
        var bands = new LinkedHashMap<Integer, List<Point>>();
        for (var p : sorted)
            bands.computeIfAbsent(rankOf(p, position) / 3, k -> new ArrayList<>()).add(p);
        var seen = new HashSet<Long>();
        var files = new HashSet<String>();
        var result = new ArrayList<Point>();
        for (var band : bands.values()) {
            var repeated = new ArrayList<Point>();
            var other = new ArrayList<Point>();
            for (var p : band) {
                if (!seen.add(p.conceptId())) {
                    other.add(p);
                    continue;
                }
                boolean fresh = p.sources().stream().anyMatch(e -> !files.contains(e.filename()));
                (fresh ? result : repeated).add(p);
                p.sources().forEach(e -> files.add(e.filename()));
            }
            result.addAll(repeated);
            result.addAll(other);
        }
        return result;
    }

    static List<Point> book(List<Point> ranked, int words) {
        int available = 8000;
        var sources = new ArrayList<Point>();
        for (var point : ranked) {
            if (words <= 0 || sources.size() >= 200) break;
            int chars = point.text().length();
            if (chars > available) continue;
            sources.add(point);
            words -= chars;
            available -= chars;
        }
        return sources;
    }
}
