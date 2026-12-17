package dev.studyforge.retrieval;

import dev.studyforge.document.SourceParser.Chunk;
import dev.studyforge.generation.StudyPack;
import dev.studyforge.retrieval.VectorStore.Kind;
import java.util.*;
import java.util.stream.Collectors;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.web.client.RestClientException;

@Service
@RequiredArgsConstructor
public class Retrieval {
    private final JdbcTemplate db;
    private final VectorStore vectors;

    public record Hit(
            long chunkId,
            String filename,
            String location,
            String text,
            boolean bound,
            double score) {}

    public record Result(boolean degraded, List<Hit> hits) {}

    public static Map<Long, Double> fuse(List<Long> lexical, List<Long> semantic) {
        var ranks = new LinkedHashMap<Long, Double>();
        for (var route : List.of(lexical, semantic)) {
            int i = 0;
            for (long id : new LinkedHashSet<>(route))
                ranks.merge(id, 1.0 / (60 + ++i), Double::sum);
        }
        return ranks;
    }

    List<Long> keywords(long project, String query) {
        var ids = new LinkedHashSet<Long>();
        ids.addAll(
                db.queryForList(
                        """
                SELECT id FROM document_chunk WHERE project_id=? AND (LOCATE(?,content)>0 OR LOCATE(?,heading_path)>0)
                ORDER BY document_id,seq LIMIT 24
                """,
                        Long.class,
                        project,
                        query,
                        query));
        if (Boolean.TRUE.equals(
                db.execute(
                        (org.springframework.jdbc.core.ConnectionCallback<Boolean>)
                                conn ->
                                        "MySQL"
                                                .equals(
                                                        conn.getMetaData()
                                                                .getDatabaseProductName())))) {
            ids.addAll(
                    db.queryForList(
                            """
                SELECT id FROM document_chunk WHERE project_id=? AND MATCH(content) AGAINST(? IN NATURAL LANGUAGE MODE)
                ORDER BY MATCH(content) AGAINST(? IN NATURAL LANGUAGE MODE) DESC,id LIMIT 24
                """,
                            Long.class,
                            project,
                            query,
                            query));
        }
        return List.copyOf(ids);
    }

    public Result search(long user, long project, String query, Long concept) {
        var bound = new LinkedHashSet<Long>();
        if (concept != null)
            bound.addAll(
                    db.queryForList(
                            """
                SELECT s.chunk_id FROM claim_source s JOIN knowledge_claim k ON k.id=s.claim_id
                WHERE k.project_id=? AND k.concept_id=? AND k.review_status='ACCEPTED' ORDER BY s.id LIMIT 20
                """,
                            Long.class,
                            project,
                            concept));
        var lexical = keywords(project, query);
        var semantic = new ArrayList<Long>();
        boolean degraded = !vectors.ensure();
        if (!degraded) {
            try {
                var matches = vectors.search(Kind.CHUNKS, user, project, 1, query, 24);
                var valid =
                        new HashSet<>(
                                db.queryForList(
                                        """
                        SELECT id FROM document_chunk WHERE project_id=? AND index_status='INDEXED' AND index_version=1
                        """,
                                        Long.class,
                                        project));
                for (var m : matches)
                    if (valid.contains(m.id()) && m.version() == 1) semantic.add(m.id());
                // A hit on a canonical statement brings its original, verified source locations.
                var neighbors = vectors.search(Kind.CLAIMS, user, project, 1, query, 5);
                for (var neighbor : neighbors) {
                    var sources =
                            db.queryForList(
                                    """
                        SELECT s.chunk_id FROM knowledge_claim k JOIN claim_source s ON s.claim_id=k.id
                        WHERE k.id=? AND k.project_id=? AND k.index_version=? AND k.index_status='INDEXED'
                          AND k.review_status='ACCEPTED' ORDER BY s.id LIMIT 3
                        """,
                                    Long.class,
                                    neighbor.id(),
                                    project,
                                    neighbor.version());
                    for (var id : sources)
                        if (valid.contains(id) && !semantic.contains(id)) semantic.add(id);
                }
                degraded =
                        semantic.isEmpty()
                                || db.queryForObject(
                                                """
                    SELECT COUNT(*) FROM document_chunk WHERE project_id=? AND index_status<>'INDEXED'
                    """,
                                                Integer.class,
                                                project)
                                        > 0;
            } catch (RestClientException | IllegalStateException ex) {
                vectors.unavailable();
                degraded = true;
            }
        }
        var scores = fuse(lexical, semantic);
        var order = new LinkedHashSet<>(bound);
        scores.entrySet().stream()
                .sorted(Map.Entry.<Long, Double>comparingByValue().reversed())
                .limit(12)
                .forEach(e -> order.add(e.getKey()));
        if (order.isEmpty()) return new Result(degraded, List.of());
        // Prefer original hits. Add at most one neighbouring paragraph on either side of the best
        // two.
        for (long anchor : order.stream().limit(2).toList()) {
            order.addAll(
                    db.queryForList(
                            """
                SELECT b.id FROM document_chunk a JOIN document_chunk b ON a.document_id=b.document_id
                 AND b.seq BETWEEN a.seq-1 AND a.seq+1 WHERE a.id=? AND b.project_id=? ORDER BY b.seq
                """,
                            Long.class,
                            anchor,
                            project));
        }
        var args = new ArrayList<Object>(List.of(user, project));
        args.addAll(order);
        var marks = order.stream().map(x -> "?").collect(Collectors.joining(","));
        var rows =
                db
                        .query(
                                """
                SELECT c.*,d.filename FROM document_chunk c JOIN document d ON d.id=c.document_id AND d.project_id=c.project_id
                JOIN project p ON p.id=c.project_id WHERE p.user_id=? AND p.id=? AND p.deleted_at IS NULL
                AND d.parse_status='READY' AND c.id IN (
                """
                                        + marks
                                        + ")",
                                (rs, i) -> {
                                    long id = rs.getLong("id");
                                    var chunk =
                                            new Chunk(
                                                    rs.getInt("seq"),
                                                    rs.getString("heading_path"),
                                                    rs.getObject("page_start", Integer.class),
                                                    rs.getInt("paragraph_no"),
                                                    rs.getString("content"));
                                    return new Hit(
                                            id,
                                            rs.getString("filename"),
                                            StudyPack.locate(chunk),
                                            chunk.text(),
                                            bound.contains(id),
                                            scores.getOrDefault(id, 0.0));
                                },
                                args.toArray())
                        .stream()
                        .collect(Collectors.toMap(Hit::chunkId, h -> h));
        var hits = new ArrayList<Hit>();
        int budget = 8000;
        for (long id : order) {
            var hit = rows.get(id);
            if (hit == null || hit.text.length() > budget) continue;
            hits.add(hit);
            budget -= hit.text.length();
        }
        return new Result(degraded, hits);
    }
}
