package dev.studyforge.project;

import dev.studyforge.document.SourceParser;
import dev.studyforge.generation.AgentExecutor;
import dev.studyforge.generation.PackExporter;
import dev.studyforge.generation.QualityReview;
import dev.studyforge.generation.StudyPack;
import dev.studyforge.infrastructure.ObjectStore;
import dev.studyforge.knowledge.Knowledge;
import dev.studyforge.knowledge.KnowledgeStore;
import dev.studyforge.retrieval.Retrieval;
import dev.studyforge.task.TaskWork;
import dev.studyforge.task.Tasks;
import java.util.*;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

@Service
@RequiredArgsConstructor
class PackageWork implements TaskWork {
    private final ProjectService projects;
    private final MaterialStore store;
    private final ObjectStore objects;
    private final ObjectJournal journal;
    private final SourceParser parser;
    private final dev.studyforge.knowledge.SemanticMerge merger;
    private final PackExporter exporter;
    private final KnowledgeStore knowledge;
    private final Retrieval retrieval;

    private final AgentExecutor executor;
    private final PlanService plans;
    private final QualityReview review;
    private final ReviewStore reviews;

    @Override
    public Prepared prepare(Tasks.Claim task) {
        long owner = task.owner(), id = task.project();
        var phase = task.type();
        var target = task.target();
        var project = projects.get(owner, id);
        return switch (phase) {
            case PARSE -> {
                var doc =
                        store.documents(id).stream()
                                .filter(
                                        d ->
                                                target.equals("ROOT")
                                                        || Long.toString(d.id()).equals(target))
                                .findFirst()
                                .orElseThrow();
                var name = doc.filename();
                var chunks =
                        parser.parse(
                                name.substring(name.lastIndexOf('.') + 1).toLowerCase(Locale.ROOT),
                                doc.verify(objects.get(doc.key())));
                var items = Knowledge.extract(chunks);
                yield new Prepared(
                        () -> store.parsed(id, doc.id(), chunks, items),
                        "{\"chunks\":" + chunks.size() + "}");
            }
            case MERGE -> {
                var merged = merger.merge(task, knowledge.candidates(id), project.getGoal());
                if (merged.isEmpty())
                    throw new ResponseStatusException(
                            HttpStatus.UNPROCESSABLE_ENTITY, "没有可用陈述，请更换资料");
                yield new Prepared(
                        () -> knowledge.save(id, merged), "{\"claims\":" + merged.size() + "}");
            }
            case PLAN -> {
                var plan = plans.suggest(task, project);
                yield new Prepared(
                        () -> plans.write(id, plan),
                        "{\"chapters\":" + plan.chapters().size() + "}");
            }
            case GENERATE -> {
                if (!target.equals("ROOT")) {
                    var part = executor.execute(task, project.getGoal(), plans.read(id));
                    yield new Prepared(
                            () -> store.savePart(id, task.version(), target, part),
                            "{\"evidence\":" + part.evidence().size() + "}");
                }
                var opts = project.getOptions();
                var claims = knowledge.claims(id);
                var chunks = store.chunks(id);
                String files =
                        String.join(
                                "、",
                                store.documents(id).stream()
                                        .map(MaterialStore.Document::filename)
                                        .toList());
                // Outlines created before M3 have no claim records.
                var pack =
                        claims.isEmpty()
                                ? StudyPack.build(
                                        project.getTitle(),
                                        project.getGoal(),
                                        files,
                                        opts.handbook(),
                                        opts.targetWords(),
                                        opts.questionCount(),
                                        chunks)
                                : StudyPack.fromClaims(
                                        project.getTitle(),
                                        project.getGoal(),
                                        files,
                                        StudyPack.chapterName(chunks),
                                        opts.handbook(),
                                        opts.targetWords(),
                                        opts.questionCount(),
                                        claims,
                                        retrieval.search(owner, id, project.getGoal(), null));
                yield new Prepared(
                        () -> store.generated(id, pack),
                        "{\"questions\":" + pack.questions().size() + "}");
            }
            case VALIDATE -> {
                var plan = plans.read(id);
                String files =
                        String.join(
                                "、",
                                store.documents(id).stream()
                                        .map(MaterialStore.Document::filename)
                                        .toList());
                if (plan == null) {
                    var pack = store.manifest(id, "STAGED");
                    validate(id, pack);
                    yield new Prepared(() -> store.accept(id), "{\"validated\":true}");
                }
                var draft = reviews.draft(id, task.version());
                var checked =
                        review.review(task, project.getGoal(), plan, draft.parts(), draft.reused());
                var pack =
                        executor.assemble(
                                id,
                                project.getTitle(),
                                project.getGoal(),
                                files,
                                plan,
                                checked.parts(),
                                checked.summary().markdown());
                boolean empty =
                        pack.questions().isEmpty()
                                && pack.sections().stream().allMatch(s -> s.paragraphs().isEmpty());
                if (!empty) validate(id, pack);
                yield new Prepared(
                        () -> reviews.publish(id, draft, checked, pack, !empty),
                        () -> {},
                        "{\"reviewed\":" + checked.trials().size() + "}",
                        false,
                        empty);
            }
            case EXPORT -> {
                var pack = store.manifest(id);
                byte[] zip =
                        exporter.zip(
                                pack,
                                id,
                                task.version(),
                                knowledge.claims(id).stream()
                                        .collect(
                                                java.util.stream.Collectors.toMap(
                                                        KnowledgeStore.Claim::conceptId,
                                                        KnowledgeStore.Claim::concept,
                                                        (a, b) -> a)));
                String key = journal.put(id, zip, "application/zip", true);
                yield new Prepared(
                        () -> store.published(id, task.version(), key, zip),
                        () -> journal.discard(key),
                        "{\"size\":" + zip.length + "}",
                        pack.questions().size() < pack.requested()
                                || (pack.handbook()
                                        && pack.sections().stream()
                                                .anyMatch(s -> s.paragraphs().isEmpty())));
            }
        };
    }

    private void validate(long id, StudyPack pack) {
        if (pack.points().isEmpty() || (!pack.handbook() && pack.questions().isEmpty()))
            throw new ResponseStatusException(HttpStatus.UNPROCESSABLE_ENTITY, "资料不足，无法生成可交付的学习包");
        var chunks = new HashMap<Integer, String>();
        if (pack.points().stream().anyMatch(p -> p.sources().isEmpty()))
            store.chunks(id).forEach(chunk -> chunks.put(chunk.seq(), chunk.text()));
        var texts = store.chunkTexts(id);
        var refs = new HashSet<String>();
        for (var point : pack.points()) {
            for (var source : point.sources()) {
                var body = texts.get(source.chunkId());
                if (body == null
                        || source.start() < 0
                        || source.end() < source.start()
                        || source.end() > body.length()
                        || !body.substring(source.start(), source.end()).equals(source.excerpt())
                        || !source.hash()
                                .equals(
                                        HexFormat.of()
                                                .formatHex(
                                                        MaterialStore.hash(
                                                                body.getBytes(
                                                                        java.nio.charset
                                                                                .StandardCharsets
                                                                                .UTF_8)))))
                    throw new ResponseStatusException(HttpStatus.UNPROCESSABLE_ENTITY, "原文证据已变化");
            }
            if (!refs.add(point.id())
                    || point.text().isBlank()
                    || (point.sources().isEmpty()
                            ? !chunks.getOrDefault(point.seq(), "").contains(point.text())
                            : !point.sources().getFirst().excerpt().equals(point.text())))
                throw new ResponseStatusException(HttpStatus.UNPROCESSABLE_ENTITY, "摘录与原文不一致");
        }
        for (var q : pack.questions()) {
            boolean validAnswer =
                    q.options().isEmpty()
                            ? q.answer() == -1
                            : q.answer() >= 0 && q.answer() < q.options().size();
            if (!refs.contains(q.evidenceId()) || !validAnswer)
                throw new ResponseStatusException(HttpStatus.UNPROCESSABLE_ENTITY, "题目引用或答案无效");
        }
    }
}
