package dev.studyforge.generation;

import static dev.studyforge.generation.Critic.Verdict.*;

import dev.studyforge.generation.AgentExecutor.Part;
import dev.studyforge.generation.Critic.Verdict;
import dev.studyforge.generation.StudyPack.*;
import dev.studyforge.knowledge.KnowledgeStore;
import dev.studyforge.ops.ForgeMetrics;
import dev.studyforge.ops.ForgeMetrics.Decision;
import dev.studyforge.retrieval.Retrieval;
import dev.studyforge.retrieval.VectorStore;
import dev.studyforge.task.Tasks;
import java.nio.charset.StandardCharsets;
import java.security.*;
import java.util.*;
import java.util.function.Supplier;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

/**
 * One review context per lease. Only the version-fenced commit publishes the resulting revisions.
 */
@Service
@RequiredArgsConstructor
public class QualityReview {
    private final ReviewCheckpoints checkpoints;
    private final ForgeMetrics metrics;
    private final ChapterReplanner replanner;
    private final Critic critic;
    private final AgentClient agent;
    private final KnowledgeStore knowledge;
    private final Retrieval retrieval;
    private final VectorStore vectors;
    private final JdbcTemplate db;
    private static final int MAX_ROUNDS = 2;

    public record Trial(
            String target,
            String key,
            int round,
            Verdict verdict,
            String action,
            Question question,
            Point source) {}

    public record Coverage(int total, int covered, List<String> missing) {}

    public record Summary(
            int version,
            int repaired,
            int excluded,
            int missingQuestions,
            int missingChapters,
            int conflicts,
            Coverage handbook,
            Coverage quiz,
            Map<String, Integer> issues,
            String markdown) {}

    public record Result(
            Map<String, Part> parts, List<Trial> trials, Summary summary, String model) {}

    record Slot(Plan.Job job, int index, Question original, Point source, boolean reused) {}

    record Raw(String text, String hash) {}

    public Result review(
            Tasks.Claim task, String goal, Plan plan, Map<String, Part> parts, Set<String> reused) {
        return new Session(task, plan, parts, reused).run(goal);
    }

    private final class Session {
        final Tasks.Claim task;
        final ReviewCheckpoints.Session saved;
        final Plan plan;
        final Map<String, Part> input;
        final Set<String> reused;
        final Map<String, Point> points = new LinkedHashMap<>();
        final Map<String, Part> accepted = new LinkedHashMap<>();
        final List<Trial> trials = new ArrayList<>();
        final List<Slot> slots = new ArrayList<>();
        final Set<String> used = new HashSet<>();
        final Set<Long> covered = new HashSet<>();
        final Map<Long, String> names = new LinkedHashMap<>();
        final QuestionSet unique = new QuestionSet(vectors::questionVector);
        final Map<String, String> previousIds = new HashMap<>();
        final Map<String, Verdict> failures = new HashMap<>();
        final List<String> adjustments = new ArrayList<>();
        int conflicts;
        boolean exhausted;

        Session(Tasks.Claim task, Plan plan, Map<String, Part> input, Set<String> reused) {
            this.task = task;
            saved = checkpoints.open(task, plan);
            this.plan = plan;
            this.input = input;
            this.reused = reused;
            var originals = new HashMap<Long, Raw>();
            db.query(
                    """
                SELECT c.id,c.content,c.content_hash FROM document_chunk c
                JOIN document d ON d.id=c.document_id AND d.project_id=c.project_id
                WHERE c.project_id=? AND d.parse_status='READY'
                """,
                    rs -> {
                        originals.put(
                                rs.getLong(1),
                                new Raw(rs.getString(2), HexFormat.of().formatHex(rs.getBytes(3))));
                    },
                    task.project());
            int ordinal = 0;
            var groups = new HashSet<String>();
            for (var c : knowledge.claims(task.project())) {
                if (c.conflictGroup() != null) groups.add(c.conflictGroup());
                if (!"ACCEPTED".equals(c.review())) continue;
                var point = AgentExecutor.point(c, ++ordinal);
                names.put(c.conceptId(), c.concept());
                if (verified(point, originals)) points.put(point.id(), point);
            }
            conflicts = groups.size();
        }

        Result run(String goal) {
            for (var job : plan.jobs()) {
                var part = Objects.requireNonNull(input.get(job.key()));
                if (job.book()) chapter(job, part);
                else prepareQuiz(job, part);
            }
            // Resolve collisions across batches before spending a single replacement slot.
            slots.sort(
                    Comparator.comparing(Slot::reused)
                            .reversed()
                            .thenComparingInt(
                                    s -> s.source() == null ? 0 : -s.source().sources().size()));
            var outcomes = new HashMap<String, Question>();
            for (var slot : slots) check(slot, 0, slot.original(), slot.source(), outcomes);
            for (int round = 1; round <= MAX_ROUNDS; round++) {
                var changes = adjust(outcomes, round);
                var reserved = new HashSet<String>();
                changes.values().forEach(p -> reserved.add(p.id()));
                for (var slot : slots) {
                    if (slot.reused() || outcomes.containsKey(key(slot)) || exhausted) continue;
                    var cause = failures.get(key(slot));
                    if (cause == BUDGET) continue;
                    var candidate = changes.get(key(slot));
                    if (candidate == null
                            || used.contains(candidate.id())
                            || !allowed(slot.job(), candidate))
                        candidate = replacement(slot, cause, round, reserved);
                    var chosen = candidate;
                    if (candidate == null) continue;
                    try {
                        var q =
                                saved.compute(
                                        key(slot),
                                        round,
                                        "REPAIR",
                                        List.of(slot, candidate, cause),
                                        Question.class,
                                        () -> rewrite(slot, chosen, cause));
                        check(slot, round, q, candidate, outcomes);
                    } catch (CallBudget.Exhausted ex) {
                        exhausted = true;
                        log(slot, round, BUDGET, null, candidate);
                    } catch (AgentClient.ModelFailure failure) {
                        throw failure;
                    } catch (IllegalStateException invalid) {
                        log(slot, round, UNVERIFIED, null, candidate);
                    }
                }
            }
            for (var job : plan.jobs())
                if (!job.book()) {
                    var questions = new ArrayList<Question>();
                    var evidence = new ArrayList<Point>();
                    for (int n = 0; n < job.count(); n++) {
                        var q = outcomes.get(job.key() + ":" + (n + 1));
                        if (q == null) continue;
                        questions.add(
                                new Question(
                                        "Q" + (job.offset() + n + 1),
                                        q.type(),
                                        q.stem(),
                                        q.options(),
                                        q.answer(),
                                        q.explanation(),
                                        q.evidenceId()));
                        evidence.add(points.get(q.evidenceId()));
                    }
                    accepted.put(
                            job.key(),
                            new Part(
                                    evidence,
                                    List.of(),
                                    questions,
                                    input.get(job.key()).degraded()));
                }
            var goals = GoalReview.check(goal, accepted.values());
            goals.forEach(
                    g ->
                            metrics.decision(
                                    g.evidenceId() == null
                                            ? Decision.GOAL_UNCONFIRMED
                                            : Decision.GOAL_MATCHED));
            var report =
                    new ReviewReport(
                            task.version(),
                            plan,
                            accepted,
                            trials,
                            names,
                            conflicts,
                            adjustments,
                            goals);
            return new Result(accepted, trials, report.summary(), agent.modelName());
        }

        private boolean allowed(Plan.Job job, Point point) {
            return point != null
                    && plan.chapters().get(job.chapter()).conceptIds().contains(point.conceptId())
                    && point.equals(points.get(point.id()));
        }

        private Map<String, Point> verifiedInputs(Plan.Job job, Part part) {
            var valid = new LinkedHashMap<String, Point>();
            for (var p : part.evidence()) if (allowed(job, p)) valid.put(p.id(), p);
            return valid;
        }

        private Verdict assess(Supplier<Verdict> call) {
            if (exhausted) return BUDGET;
            try {
                return call.get();
            } catch (CallBudget.Exhausted ex) {
                exhausted = true;
                return BUDGET;
            } catch (AgentClient.ModelFailure failure) {
                throw failure;
            } catch (IllegalStateException ex) {
                return UNVERIFIED;
            }
        }

        private void chapter(Plan.Job job, Part part) {
            var inputs = verifiedInputs(job, part);
            var paragraphs = new ArrayList<Paragraph>();
            var refs = new LinkedHashSet<Point>();
            boolean copy = reused.contains(job.key());
            // The model may stop early, reorder evidence or cite the same item twice.
            var byId = new LinkedHashMap<String, Paragraph>();
            var extras = new ArrayDeque<Paragraph>();
            for (var value : part.paragraphs()) {
                if (value == null) continue;
                if (!inputs.containsKey(value.evidenceId())
                        || byId.putIfAbsent(value.evidenceId(), value) != null) extras.add(value);
            }
            int i = 0;
            for (Point source : inputs.values()) {
                String key = job.key() + ":" + (++i);
                var paragraph = byId.get(source.id());
                if (paragraph == null) paragraph = extras.poll();
                for (int round = 0; round <= MAX_ROUNDS; round++) {
                    final Point ref = source;
                    final Paragraph current = paragraph;
                    Verdict result =
                            paragraph == null
                                    ? MISSING_PARAGRAPH
                                    : !source.id().equals(paragraph.evidenceId())
                                            ? INVALID_CITATION
                                            : copy
                                                    ? PASS
                                                    : saved.compute(
                                                            key,
                                                            round,
                                                            "PARAGRAPH",
                                                            List.of(current, ref),
                                                            Verdict.class,
                                                            () ->
                                                                    assess(
                                                                            () ->
                                                                                    critic
                                                                                            .paragraph(
                                                                                                    task,
                                                                                                    current,
                                                                                                    ref)));
                    boolean stop =
                            result == PASS || copy || result == BUDGET || round == MAX_ROUNDS;
                    trials.add(
                            new Trial(
                                    job.key(),
                                    key,
                                    round,
                                    result,
                                    result == PASS
                                            ? (copy ? "REUSE" : "ACCEPT")
                                            : stop ? "EXCLUDE" : "REWRITE",
                                    null,
                                    source));
                    if (result == PASS) {
                        paragraphs.add(paragraph);
                        refs.add(source);
                        break;
                    }
                    if (stop) break;
                    // A literal excerpt is the most conservative paragraph repair.
                    paragraph = new Paragraph(source.text(), source.id());
                }
            }
            if (inputs.isEmpty() || !extras.isEmpty()) {
                trials.add(
                        new Trial(
                                job.key(),
                                job.key() + ":" + (i + 1),
                                0,
                                INVALID_CITATION,
                                "EXCLUDE",
                                null,
                                null));
            }
            accepted.put(
                    job.key(), new Part(List.copyOf(refs), paragraphs, List.of(), part.degraded()));
        }

        private void prepareQuiz(Plan.Job job, Part part) {
            var inputs = verifiedInputs(job, part);
            var ids = new HashSet<String>();
            // Accepted batches are compact. Preserve the original slot across gaps on regeneration.
            var bySlot = new HashMap<String, Question>();
            boolean copy = reused.contains(job.key());
            if (copy) part.questions().forEach(q -> bySlot.put(q.id(), q));
            for (int i = 0; i < job.count(); i++) {
                var q =
                        copy
                                ? bySlot.get("Q" + (job.offset() + i + 1))
                                : i < part.questions().size() ? part.questions().get(i) : null;
                var point = q == null ? null : inputs.get(q.evidenceId());
                if (q != null && !ids.add(q.id()))
                    q =
                            new Question(
                                    null,
                                    q.type(),
                                    q.stem(),
                                    q.options(),
                                    q.answer(),
                                    q.explanation(),
                                    q.evidenceId());
                slots.add(new Slot(job, i, q, point, copy));
            }
        }

        private String key(Slot s) {
            return s.job().key() + ":" + (s.index() + 1);
        }

        private void check(
                Slot slot, int round, Question q, Point source, Map<String, Question> results) {
            var result = Critic.structure(q);
            if (result == PASS && (source == null || !source.id().equals(q.evidenceId())))
                result = INVALID_CITATION;
            if (result == PASS && !slot.reused())
                result =
                        saved.compute(
                                key(slot),
                                round,
                                "QUESTION",
                                List.of(q, source),
                                Verdict.class,
                                () -> assess(() -> critic.grade(task, q, source)));
            if (result == PASS && !unique.add(q, source)) result = DUPLICATE;
            if (result == PASS) {
                results.put(key(slot), q);
                used.add(source.id());
                covered.add(source.conceptId());
            }
            log(slot, round, result, q, source);
        }

        private void log(Slot s, int round, Verdict result, Question q, Point source) {
            if (source != null) previousIds.put(key(s), source.id());
            failures.put(key(s), result);
            String action =
                    result == PASS
                            ? (s.reused() ? "REUSE" : "ACCEPT")
                            : round == MAX_ROUNDS || s.reused() || result == BUDGET
                                    ? "EXCLUDE"
                                    : result == INSUFFICIENT_EVIDENCE || result == INVALID_CITATION
                                            ? "RETRIEVE_MORE"
                                            : result == DUPLICATE || result == MISSING
                                                    ? "REFILL"
                                                    : "REWRITE";
            trials.add(new Trial(s.job().key(), key(s), round, result, action, q, source));
        }

        private Map<String, Point> adjust(Map<String, Question> outcomes, int round) {
            var changes = new HashMap<String, Point>();
            if (exhausted) return changes;
            var byChapter = new LinkedHashMap<Integer, List<Slot>>();
            for (var slot : slots) {
                if (slot.reused() || outcomes.containsKey(key(slot))) continue;
                var reason = failures.get(key(slot));
                if (reason == BUDGET
                        || !(Set.of(MISSING, DUPLICATE, INVALID_CITATION, INSUFFICIENT_EVIDENCE)
                                        .contains(reason)
                                || round > 1)) continue;
                byChapter.computeIfAbsent(slot.job().chapter(), i -> new ArrayList<>()).add(slot);
            }
            for (var group : byChapter.entrySet()) {
                var chapter = plan.chapters().get(group.getKey());
                var gaps = new ArrayList<ChapterReplanner.Gap>();
                var options = new LinkedHashMap<String, Point>();
                for (var slot : group.getValue().stream().limit(8).toList()) {
                    var cause = failures.get(key(slot));
                    var previous = previousIds.get(key(slot));
                    gaps.add(new ChapterReplanner.Gap(key(slot), cause, previous));
                    var suggested = replacement(slot, cause, round, Set.of());
                    if (suggested != null) options.put(suggested.id(), suggested);
                }
                var job = group.getValue().getFirst().job();
                for (var p : candidates(job)) {
                    if (options.size() >= 12) break;
                    options.putIfAbsent(p.id(), p);
                }
                if (options.isEmpty()) continue;
                var decision =
                        replanner.plan(
                                task,
                                saved,
                                group.getKey(),
                                round,
                                chapter,
                                gaps,
                                List.copyOf(options.values()),
                                covered);
                metrics.decision(
                        switch (decision.mode()) {
                            case "模型分配" -> Decision.REPLAN_MODEL;
                            case "规则分配" -> Decision.REPLAN_LOCAL;
                            default -> Decision.REPLAN_FALLBACK;
                        });
                for (var a : decision.assignments()) {
                    var p = options.get(a.evidenceId());
                    if (p != null) changes.put(a.slot(), p);
                }
                adjustments.add(
                        "第"
                                + (group.getKey() + 1)
                                + "章第"
                                + round
                                + "轮 · "
                                + decision.mode()
                                + "，重新分配 "
                                + decision.assignments().size()
                                + " 个题位");
            }
            return changes;
        }

        private List<Point> candidates(Plan.Job job) {
            return points.values().stream()
                    .filter(
                            p ->
                                    allowed(job, p)
                                            && !used.contains(p.id())
                                            && p.text().length() <= 300
                                            && StudyPack.question(p, 1) != null)
                    .sorted(Comparator.comparing((Point p) -> covered.contains(p.conceptId())))
                    .toList();
        }

        private Point replacement(Slot slot, Verdict cause, int round, Set<String> reserved) {
            // A bad question can be rewritten from a sound reference. A bad reference must change.
            Point original = points.get(previousIds.get(key(slot)));
            boolean reusable =
                    original != null
                            && !used.contains(original.id())
                            && !reserved.contains(original.id())
                            && Set.of(
                                            FORMAT,
                                            OPTIONS,
                                            WRONG_ANSWER,
                                            MULTIPLE_ANSWERS,
                                            CONTRADICTION)
                                    .contains(cause);
            if (round == 1 && reusable) return original;
            var candidates =
                    candidates(slot.job()).stream()
                            .filter(
                                    p ->
                                            !reserved.contains(p.id())
                                                    && !p.id().equals(previousIds.get(key(slot))))
                            .toList();
            if (candidates.isEmpty()) return reusable ? original : null;
            if (cause == INVALID_CITATION || cause == INSUFFICIENT_EVIDENCE) {
                var chapter = plan.chapters().get(slot.job().chapter());
                var target = candidates.getFirst().conceptId();
                try {
                    var result =
                            retrieval.search(
                                    task.owner(),
                                    task.project(),
                                    EvidenceSelector.query(
                                            chapter,
                                            names.getOrDefault(target, "") + " " + cause.reason),
                                    target);
                    for (var hit : result.hits())
                        for (var candidate : candidates)
                            if (candidate.sources().stream()
                                    .anyMatch(e -> e.chunkId() == hit.chunkId())) return candidate;
                    return result.degraded() ? candidates.getFirst() : null;
                } catch (org.springframework.web.client.RestClientException
                        | IllegalStateException offline) {
                    if (Thread.currentThread().isInterrupted()) throw offline;
                    return candidates.getFirst();
                }
            }
            return candidates.getFirst();
        }

        private Question rewrite(Slot slot, Point p, Verdict cause) {
            int ordinal = slot.job().offset() + slot.index() + 1;
            var local = StudyPack.question(p, ordinal);
            if (!agent.remote()) return local;
            // For an explicit definition, constrain the repair to the verified term, never the
            // conclusion.
            String[] definition = p.text().split("是指|指的是", 2);
            if (definition.length == 2 && definition[0].strip().matches("[^，。！？,!?]{2,36}")) {
                String stem = "根据资料，“" + definition[0].strip() + "”具体指什么？";
                var answer =
                        agent.run(
                                task,
                                "REPAIR",
                                """
                        使用给定 stem 提问，原样保留 stem 和 evidenceId。仅根据 source 写出简洁、完整的参考答案。
                        保留条件和可能性，不得引入新信息或重复题干。
                        返回 {"id":"Q1","type":"SHORT","stem":"给定题干","options":[],"answer":-1,
                        "explanation":"参考答案","evidenceId":"给定引用编号"}。
                        """,
                                Map.of("stem", stem, "source", p.text(), "evidenceId", p.id()),
                                Question.class,
                                () -> local);
                if (Critic.structure(answer) != PASS || !"SHORT".equals(answer.type())) return null;
                return new Question(
                        "Q" + ordinal,
                        "SHORT",
                        stem,
                        List.of(),
                        -1,
                        answer.explanation(),
                        answer.evidenceId());
            }
            return agent.run(
                    task,
                    "REPAIR",
                    """
                    上一题因 defect 未通过。仅根据 source 改写为一道简答题，题干只询问原文直接描述的行为或边界，不追问原因，不能直接给出答案。参考答案保留关键限定词，保留给定 evidenceId。
                    返回 {"id":"Q1","type":"SHORT","stem":"题干","options":[],"answer":-1,
                    "explanation":"原文支持的参考答案","evidenceId":"E1"}。
                    仅允许 SHORT，options 为 []，answer 为整数 -1。
                    题干必须是一个以问号结尾的简短问题，严禁把原句作为题干。
                    """,
                    Map.of(
                            "evidenceId",
                            p.id(),
                            "source",
                            p.text(),
                            "defect",
                            cause.name(),
                            "focus",
                            plan.chapters().get(slot.job().chapter()).focus()),
                    Question.class,
                    () -> local);
        }
    }

    static boolean verified(Point point, Map<Long, Raw> originals) {
        if (point.sources().isEmpty() || !point.text().equals(point.sources().getFirst().excerpt()))
            return false;
        for (var e : point.sources()) {
            var raw = originals.get(e.chunkId());
            if (raw == null
                    || !raw.hash().equals(e.hash())
                    || e.start() < 0
                    || e.end() <= e.start()
                    || e.end() > raw.text().length()
                    || !raw.text().substring(e.start(), e.end()).equals(e.excerpt())) return false;
            try {
                var digest =
                        MessageDigest.getInstance("SHA-256")
                                .digest(raw.text().getBytes(StandardCharsets.UTF_8));
                if (!raw.hash().equals(HexFormat.of().formatHex(digest))) return false;
            } catch (NoSuchAlgorithmException impossible) {
                throw new IllegalStateException(impossible);
            }
        }
        return true;
    }
}
