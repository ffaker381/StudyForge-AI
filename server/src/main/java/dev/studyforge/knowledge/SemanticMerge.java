package dev.studyforge.knowledge;

import dev.studyforge.generation.AgentClient;
import dev.studyforge.generation.CallBudget;
import dev.studyforge.knowledge.Knowledge.*;
import dev.studyforge.retrieval.VectorStore;
import dev.studyforge.task.Tasks.Claim;
import java.util.*;
import java.util.regex.Pattern;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/** Optional semantic adjudication. Pair decisions never propagate along a similarity chain. */
@Component
@Slf4j
public class SemanticMerge {
    static final int LIMIT = 96;
    private final VectorStore vectors;
    private final AgentClient agent;
    private final CallBudget budget;
    private final boolean enabled;

    public SemanticMerge(
            VectorStore vectors,
            AgentClient agent,
            CallBudget budget,
            @Value("${studyforge.model.semantic-merge:false}") boolean enabled) {
        this.vectors = vectors;
        this.agent = agent;
        this.budget = budget;
        this.enabled = enabled;
    }

    record Pair(int id, String a, String b) {}

    record Match(int left, int right, double score) {}

    enum Relation {
        EQUIVALENT,
        CONFLICT,
        SUPPLEMENT,
        DIFFERENT_SCOPE,
        UNRELATED,
        UNCERTAIN
    }

    record Vote(int id, Relation relation) {}

    record Response(List<Vote> votes) {}

    private static final Pattern PROTECTED =
            Pattern.compile("[0-9零一二三四五六七八九十百千万不无非未否禁仅只]|不能|必须|可能|默认|至少|至多|最多|如果|当.+时|除非|或者|否则");

    public List<Merged> merge(Claim task, List<Source> sources, String goal) {
        var base = Knowledge.merge(sources, goal);
        if (!enabled || !agent.remote() || base.size() < 2) return base;
        var usage = budget.read(task.project());
        if (usage.maxCalls() - usage.calls() < 3
                || usage.maxTokens() - usage.tokens() < 12000
                || usage.events().stream().anyMatch(e -> "MERGE".equals(e.role()))) return base;
        List<Match> matches;
        try {
            matches = shortlist(base);
        } catch (RuntimeException unavailable) {
            if (Thread.currentThread().isInterrupted()) throw unavailable;
            log.warn("Semantic candidates unavailable, preserving rule evidence");
            return base;
        }
        if (matches.isEmpty()) return base;
        var input = new ArrayList<Pair>();
        for (var m : matches)
            input.add(
                    new Pair(
                            input.size() + 1,
                            base.get(m.left).first().item().quote(),
                            base.get(m.right).first().item().quote()));
        try {
            var result =
                    agent.run(
                            task,
                            "MERGE",
                            """
            分类同一主题下的陈述对。只在事实、主体、限制、范围完全一致且能互相推出时选 EQUIVALENT。
            同一条件下明确矛盾选 CONFLICT，互补选 SUPPLEMENT，范围不同选 DIFFERENT_SCOPE，
            无关选 UNRELATED，无法确定选 UNCERTAIN。逐对返回原编号，每对恰好一次。
            只输出 {"votes":[{"id":1,"relation":"UNCERTAIN"}]}。
            """,
                            input,
                            Response.class,
                            () -> new Response(List.of()));
            return apply(base, matches, result);
        } catch (AgentClient.ModelFailure ex) {
            if (Set.of("INTERRUPTED", "DEADLINE").contains(ex.code)) throw ex;
            log.warn("Semantic adjudication skipped code={}", ex.code);
            return base;
        } catch (CallBudget.Exhausted exhausted) {
            return base;
        }
    }

    List<Match> shortlist(List<Merged> base) {
        var buckets = new LinkedHashMap<List<String>, List<Integer>>();
        int seen = 0;
        for (int i = 0; i < base.size() && seen < LIMIT; i++) {
            var m = base.get(i);
            var c = m.first().item();
            if (!m.review().equals("ACCEPTED")
                    || !c.facet().equals("TEXT")
                    || c.quote().length() > 120
                    || PROTECTED.matcher(c.quote()).find()
                    || c.concept().length() < 2) continue;
            // Require an explicit shared subject. Avoid the truncated sentence fallback key.
            if (!c.quote().strip().startsWith(c.concept())
                    || c.quote().length() <= c.concept().length() + 2) continue;
            buckets.computeIfAbsent(List.of(c.scope(), c.concept()), key -> new ArrayList<>())
                    .add(i);
            seen++;
        }
        var matches = new ArrayList<Match>();
        for (var group : buckets.values()) {
            if (group.size() < 2) continue;
            var embeddings = new HashMap<Integer, float[]>();
            for (int i : group) {
                if (Thread.currentThread().isInterrupted())
                    throw new IllegalStateException("Canceled");
                var src = base.get(i).first();
                var v = vectors.questionVector(src.item().quote());
                if (v.length == 0) return List.of();
                var nearby = new ArrayList<Match>();
                for (var e : embeddings.entrySet()) {
                    if (base.get(e.getKey()).first().filename().equals(src.filename())) continue;
                    double score = cosine(v, e.getValue());
                    if (score >= 0.86) nearby.add(new Match(e.getKey(), i, score));
                }
                nearby.stream().sorted(ORDER).limit(2).forEach(matches::add);
                embeddings.put(i, v);
            }
        }
        return matches.stream().sorted(ORDER).limit(8).toList();
    }

    private static final Comparator<Match> ORDER =
            Comparator.comparingDouble(Match::score)
                    .reversed()
                    .thenComparingInt(Match::left)
                    .thenComparingInt(Match::right);

    private static double cosine(float[] a, float[] b) {
        double dot = 0, x = 0, y = 0;
        for (int i = 0; i < a.length; i++) {
            dot += a[i] * b[i];
            x += a[i] * a[i];
            y += b[i] * b[i];
        }
        return dot / Math.sqrt(x * y);
    }

    static List<Merged> apply(List<Merged> base, List<Match> matches, Response response) {
        if (response == null || response.votes == null || response.votes.size() != matches.size())
            return base;
        var votes = new HashMap<Integer, Relation>();
        for (var v : response.votes) {
            if (v == null
                    || v.id < 1
                    || v.id > matches.size()
                    || v.relation == null
                    || votes.put(v.id, v.relation) != null) return base;
        }
        var updated = new ArrayList<>(base);
        var touched = new HashSet<Integer>();
        // Never merge either side of a reported contradiction.
        for (int i = 0; i < matches.size(); i++) {
            if (votes.get(i + 1) != Relation.CONFLICT) continue;
            var m = matches.get(i);
            var group =
                    UUID.nameUUIDFromBytes(
                                    List.of(
                                                    base.get(m.left).first().item().concept(),
                                                    base.get(m.left).first().item().scope())
                                            .toString()
                                            .getBytes(java.nio.charset.StandardCharsets.UTF_8))
                            .toString();
            for (int index : List.of(m.left, m.right)) {
                if (touched.add(index)) {
                    var item = base.get(index);
                    updated.set(
                            index,
                            new Merged(
                                    item.first(), item.sources(), "CONFLICT", "DISPUTED", group));
                }
            }
        }
        for (int i = 0; i < matches.size(); i++) {
            var m = matches.get(i);
            if (votes.get(i + 1) != Relation.EQUIVALENT
                    || touched.contains(m.left)
                    || touched.contains(m.right)) continue;
            touched.add(m.left);
            touched.add(m.right);
            var left = base.get(m.left);
            var combined = new ArrayList<>(left.sources());
            combined.addAll(base.get(m.right).sources());
            updated.set(m.left, new Merged(left.first(), combined, "EQUIVALENT", "ACCEPTED", null));
            updated.set(m.right, null);
        }
        updated.removeIf(Objects::isNull);
        return updated;
    }
}
