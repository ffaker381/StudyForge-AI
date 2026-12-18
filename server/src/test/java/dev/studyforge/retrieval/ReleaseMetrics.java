package dev.studyforge.retrieval;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.ObjectMapper;
import dev.studyforge.document.SourceParser.Chunk;
import dev.studyforge.knowledge.Knowledge;
import java.nio.file.*;
import java.util.*;
import org.springframework.jdbc.core.JdbcTemplate;

/**
 * Production routes, fixed labels and an isolated fixture project. No benchmark API in the server.
 */
public record ReleaseMetrics(JdbcTemplate db, Retrieval retrieval, VectorStore vectors) {
    private static final Path BASE = Path.of("../evaluation/retrieval");

    private static Knowledge.Source source(int id, String text) {
        var c = new Chunk(id, "", null, id, text);
        var item = Knowledge.extract(List.of(c)).get(id).getFirst();
        return new Knowledge.Source(id, id, "demo", "demo", "", item);
    }

    public void write(long project) throws Exception {
        var pairs = new ArrayList<Object>();
        for (var row : Files.readAllLines(BASE.resolve("pairs.tsv"))) {
            var p = row.split("\t");
            float[] a = vectors.questionVector(p[1]), b = vectors.questionVector(p[2]);
            assertThat(a.length).isPositive();
            double dot = 0, x = 0, y = 0;
            for (int i = 0; i < a.length; i++) {
                dot += a[i] * b[i];
                x += a[i] * a[i];
                y += b[i] * b[i];
            }
            double similarity = dot / Math.sqrt(x * y);
            var merged = Knowledge.merge(List.of(source(1, p[1]), source(2, p[2])), "v2");
            boolean rules = merged.size() == 1;
            pairs.add(
                    Map.of(
                            "label",
                            p[0],
                            "exact",
                            p[1].equals(p[2]),
                            "cosine",
                            similarity,
                            "vector",
                            similarity >= 0.9,
                            "rules",
                            rules,
                            "union",
                            rules || similarity >= 0.9));
        }
        var chunks = new LinkedHashMap<Long, String>();
        var ids = new HashMap<String, Long>();
        db.query(
                """
                SELECT id,content,DENSE_RANK() OVER (ORDER BY document_id),seq
                FROM document_chunk WHERE project_id=? ORDER BY document_id,seq
                """,
                rs -> {
                    chunks.put(rs.getLong(1), rs.getString(2));
                    ids.put(rs.getInt(3) + ":" + rs.getInt(4), rs.getLong(1));
                },
                project);
        long user =
                db.queryForObject("SELECT user_id FROM project WHERE id=?", Long.class, project);
        var queries = new ArrayList<Object>();
        for (var row : Files.readAllLines(BASE.resolve("queries.tsv"))) {
            var p = row.split("\t");
            long gold = Objects.requireNonNull(ids.get(p[0]));
            long concept =
                    db.queryForObject(
                            """
                SELECT k.concept_id FROM knowledge_claim k JOIN claim_source s ON s.claim_id=k.id
                WHERE s.chunk_id=? LIMIT 1
                """,
                            Long.class,
                            gold);
            var methods = new LinkedHashMap<String, Object>();
            for (var name : List.of("keywords", "vector", "rrf", "bound")) {
                long start = System.nanoTime();
                List<Long> ranked =
                        switch (name) {
                            case "keywords" -> retrieval.keywords(project, p[2]);
                            case "vector" ->
                                    vectors
                                            .search(
                                                    VectorStore.Kind.CHUNKS,
                                                    user,
                                                    project,
                                                    1,
                                                    p[2],
                                                    5)
                                            .stream()
                                            .map(VectorStore.Match::id)
                                            .toList();
                            default -> {
                                var hits =
                                        retrieval.search(
                                                user,
                                                project,
                                                p[2],
                                                name.equals("bound") ? concept : null);
                                assertThat(hits.degraded()).isFalse();
                                yield hits.hits().stream().map(Retrieval.Hit::chunkId).toList();
                            }
                        };
                double ms = (System.nanoTime() - start) / 1e6;
                var top = ranked.stream().limit(5).toList();
                methods.put(
                        name,
                        Map.of(
                                "ms",
                                ms,
                                "rank",
                                top.indexOf(gold) + 1,
                                "context",
                                top.stream().map(chunks::get).toList()));
            }
            queries.add(
                    Map.of(
                            "id",
                            p[0],
                            "query",
                            p[2],
                            "gold",
                            chunks.get(gold),
                            "methods",
                            methods));
        }
        new ObjectMapper()
                .writerWithDefaultPrettyPrinter()
                .writeValue(
                        Path.of("target/m6-routes.json").toFile(),
                        Map.of("pairs", pairs, "queries", queries, "corpus", chunks.values()));
    }
}
