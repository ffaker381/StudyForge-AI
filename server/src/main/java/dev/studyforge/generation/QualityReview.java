package dev.studyforge.generation;

import static dev.studyforge.generation.Critic.Verdict.*;

import dev.studyforge.generation.AgentExecutor.Part;
import dev.studyforge.generation.Critic.Verdict;
import dev.studyforge.generation.StudyPack.*;
import dev.studyforge.knowledge.FactRules;
import dev.studyforge.knowledge.KnowledgeStore;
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
    private final Critic critic;
    private final AgentClient agent;
    private final KnowledgeStore knowledge;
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

    public Result review(Tasks.Claim task, Plan plan, Map<String, Part> parts, Set<String> reused) {
        return new Session(task, plan, parts, reused).run();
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
        final Map<String, Question> outcomes = new HashMap<>();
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

        Result run() {
            reviewOriginals();
            for (int round = 1; round <= MAX_ROUNDS && !exhausted; round++) {
                var pending =
                        slots.stream()
                                .filter(
                                        s ->
                                                !s.reused()
                                                        && !outcomes.containsKey(key(s))
                                                        && failures.get(key(s)) != BUDGET)
                                .toList();
                if (pending.isEmpty()) break;
                repair(pending, round);
            }
            return finish();
        }

        private void reviewOriginals() {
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
            for (var slot : slots) check(slot, 0, slot.original(), slot.source());
        }

        private void repair(List<Slot> pending, int round) {
            var byChapter = new LinkedHashMap<Integer, List<Slot>>();
            for (var slot : pending)
                byChapter.computeIfAbsent(slot.job().chapter(), i -> new ArrayList<>()).add(slot);
            for (var group : byChapter.values()) {
                if (exhausted) return;
                var sources = assignSources(group);
                for (var slot : group) {
                    if (exhausted) return;
                    var source = sources.get(key(slot));
                    if (source != null) repairOne(slot, round, failures.get(key(slot)), source);
                }
            }
        }

        private void repairOne(Slot slot, int round, Verdict cause, Point source) {
            try {
                var q =
                        saved.compute(
                                key(slot),
                                round,
                                "REPAIR",
                                List.of(slot, source, cause),
                                Question.class,
                                () -> rewrite(slot, source, cause));
                check(slot, round, q, source);
            } catch (CallBudget.Exhausted ex) {
                exhausted = true;
                log(slot, round, BUDGET, null, source);
            } catch (AgentClient.ModelFailure failure) {
                throw failure;
            } catch (IllegalStateException invalid) {
                log(slot, round, UNVERIFIED, null, source);
            }
        }

        private Result finish() {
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
            var report = new ReviewReport(task.version(), plan, accepted, trials, names, conflicts);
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
            var refs = new ArrayList<Point>();
            boolean copy = reused.contains(job.key());
            // The model may stop early, reorder evidence or cite the same item twice.
            var byId = new HashMap<String, Paragraph>();
            boolean extra = false;
            for (var value : part.paragraphs()) {
                if (value == null) continue;
                if (!inputs.containsKey(value.evidenceId())
                        || byId.putIfAbsent(value.evidenceId(), value) != null) extra = true;
            }
            int i = 0;
            for (var source : inputs.values()) {
                String key = job.key() + ":" + (++i);
                var paragraph = byId.get(source.id());
                Verdict outcome;
                if (paragraph == null) outcome = MISSING_PARAGRAPH;
                else if (copy || source.text().equals(paragraph.text())) outcome = PASS;
                else
                    outcome =
                            saved.compute(
                                    key,
                                    0,
                                    "PARAGRAPH",
                                    List.of(paragraph, source),
                                    Verdict.class,
                                    () -> assess(() -> critic.paragraph(task, paragraph, source)));
                String action =
                        outcome == PASS
                                ? (copy ? "REUSE" : "ACCEPT")
                                : (copy ? "EXCLUDE" : "EXCERPT");
                trials.add(new Trial(job.key(), key, 0, outcome, action, null, source));
                if (outcome == PASS) paragraphs.add(paragraph);
                else {
                    if (copy) continue;
                    // The source passed offset, digest, status and chapter checks before selection.
                    paragraphs.add(new Paragraph(source.text(), source.id()));
                    trials.add(new Trial(job.key(), key, 1, PASS, "ACCEPT", null, source));
                }
                refs.add(source);
            }
            if (inputs.isEmpty() || extra)
                trials.add(
                        new Trial(
                                job.key(),
                                job.key() + ":" + (i + 1),
                                0,
                                INVALID_CITATION,
                                "EXCLUDE",
                                null,
                                null));
            accepted.put(job.key(), new Part(refs, paragraphs, List.of(), part.degraded()));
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

        private void check(Slot slot, int round, Question q, Point source) {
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
                outcomes.put(key(slot), q);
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
                                    : canRewrite(result) ? "REWRITE" : "REFILL";
            trials.add(new Trial(s.job().key(), key(s), round, result, action, q, source));
        }

        private boolean canRewrite(Verdict cause) {
            return switch (cause) {
                case FORMAT,
                        OPTIONS,
                        WRONG_ANSWER,
                        MULTIPLE_ANSWERS,
                        CONTRADICTION,
                        INSUFFICIENT_EVIDENCE ->
                        true;
                default -> false;
            };
        }

        private Map<String, Point> assignSources(List<Slot> chapter) {
            var result = new HashMap<String, Point>();
            var gaps = new ArrayList<RepairMatcher.Gap>();
            var reserved = new HashSet<>(used);
            for (var slot : chapter) {
                var id = key(slot);
                var previous = previousIds.get(id);
                var original = points.get(previous);
                if (canRewrite(failures.get(id))
                        && allowed(slot.job(), original)
                        && reserved.add(previous)) result.put(id, original);
                else gaps.add(new RepairMatcher.Gap(id, previous));
            }
            if (!gaps.isEmpty()) {
                var job = chapter.getFirst().job();
                var candidates =
                        points.values().stream()
                                .filter(
                                        p ->
                                                allowed(job, p)
                                                        && !reserved.contains(p.id())
                                                        && p.text().length() <= 300
                                                        && StudyPack.question(p, 1) != null)
                                .toList();
                result.putAll(RepairMatcher.match(gaps, candidates, covered));
            }
            return result;
        }

        private Question rewrite(Slot slot, Point source, Verdict cause) {
            int ordinal = slot.job().offset() + slot.index() + 1;
            if (!agent.remote()) return StudyPack.question(source, ordinal);
            var def = FactRules.definition(source.text());
            String stem = def != null && def.explicit() ? "根据资料，“" + def.term() + "”具体指什么？" : "";
            var answer =
                    agent.run(
                            task,
                            "REPAIR",
                            """
                    根据 source 改写未通过的题目，保留 evidenceId、条件和限定词。只出一道简答题。
                    若 stem 非空则原样使用，否则只问原文直接说明的内容，题干以问号结尾，不泄露答案。
                    只输出 {"id":"Q1","type":"SHORT","stem":"题干","options":[],"answer":-1,
                    "explanation":"原文支持的参考答案","evidenceId":"E1"}。
                    """,
                            Map.of(
                                    "stem",
                                    stem,
                                    "source",
                                    source.text(),
                                    "evidenceId",
                                    source.id(),
                                    "defect",
                                    cause.name()),
                            Question.class,
                            () -> StudyPack.question(source, ordinal));
            if (Critic.structure(answer) != PASS || !"SHORT".equals(answer.type())) return null;
            return new Question(
                    "Q" + ordinal,
                    "SHORT",
                    stem.isEmpty() ? answer.stem() : stem,
                    List.of(),
                    -1,
                    answer.explanation(),
                    answer.evidenceId());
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
