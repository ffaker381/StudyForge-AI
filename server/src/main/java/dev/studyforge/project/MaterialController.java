package dev.studyforge.project;

import static org.springframework.http.HttpStatus.*;

import dev.studyforge.auth.Account;
import dev.studyforge.generation.AgentClient;
import dev.studyforge.generation.CallBudget;
import dev.studyforge.generation.Plan;
import dev.studyforge.generation.StudyPack;
import dev.studyforge.infrastructure.ObjectStore;
import dev.studyforge.knowledge.KnowledgeStore;
import dev.studyforge.retrieval.Retrieval;
import java.io.IOException;
import java.util.*;
import lombok.RequiredArgsConstructor;
import org.springframework.http.*;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.web.server.ResponseStatusException;

@RestController
@RequestMapping("/api/v1/projects/{projectId}")
@RequiredArgsConstructor
class MaterialController {
    private final ProjectService projects;
    private final MaterialStore store;
    private final KnowledgeStore knowledge;
    private final Retrieval retrieval;
    private final PlanService plans;
    private final ReviewStore reviews;
    private final AgentClient agent;
    private final CallBudget budget;
    private final ObjectStore objects;
    private final ObjectJournal journal;
    private static final Map<String, String> TYPES =
            Map.of("pdf", "application/pdf", "md", "text/markdown", "txt", "text/plain");

    record Source(long id, String name, long size, String state) {}

    record Workspace(
            Source source,
            String status,
            String chapter,
            int chunks,
            Long exportId,
            List<Source> documents,
            int limit,
            List<KnowledgeStore.Claim> claims,
            Plan plan,
            CallBudget.Usage usage,
            boolean remote,
            boolean loopback,
            String model,
            String promptVersion,
            dev.studyforge.generation.QualityReview.Summary quality) {}

    record Result(StudyPack pack, String report) {}

    record Evidence(String id, String filename, String location, String content, String excerpt) {}

    @GetMapping("/outline")
    Workspace outline(@AuthenticationPrincipal Account user, @PathVariable long projectId) {
        Project project = projects.get(user.id(), projectId);
        var docs =
                store.documents(projectId).stream()
                        .map(d -> new Source(d.id(), d.filename(), d.size(), d.state()))
                        .toList();
        var doc = docs.isEmpty() ? null : docs.getFirst();
        var chunks = store.chunks(projectId);
        return new Workspace(
                doc,
                project.getStatus(),
                StudyPack.chapterName(chunks),
                chunks.size(),
                store.exported(projectId).map(MaterialStore.FileRef::id).orElse(null),
                docs,
                store.limit(),
                knowledge.claims(projectId),
                plans.read(projectId),
                budget.read(projectId),
                agent.remote(),
                agent.loopback(),
                agent.modelName(),
                AgentClient.PROMPT_VERSION,
                reviews.summary(projectId));
    }

    @PutMapping("/outline")
    Plan edit(
            @AuthenticationPrincipal Account user,
            @PathVariable long projectId,
            @RequestBody Plan plan) {
        return plans.edit(user.id(), projectId, plan);
    }

    @PostMapping("/documents")
    Workspace upload(
            @AuthenticationPrincipal Account user,
            @PathVariable long projectId,
            @RequestParam("file") MultipartFile file)
            throws IOException {
        Project project = projects.get(user.id(), projectId);
        String name = Objects.toString(file.getOriginalFilename(), "").strip();
        int dot = name.lastIndexOf('.');
        String type = TYPES.get(name.substring(dot + 1).toLowerCase(Locale.ROOT));
        if (type == null
                || dot < 1
                || name.length() > 255
                || name.contains("/")
                || name.contains("\\")
                || name.codePoints().anyMatch(Character::isISOControl)
                || file.isEmpty()) {
            throw new ResponseStatusException(BAD_REQUEST, "请上传非空 PDF、MD 或 TXT 文件");
        }
        byte[] hash;
        try (var input = file.getInputStream()) {
            var digest = java.security.MessageDigest.getInstance("SHA-256");
            try (var stream = new java.security.DigestInputStream(input, digest)) {
                stream.transferTo(java.io.OutputStream.nullOutputStream());
            }
            hash = digest.digest();
        } catch (java.security.NoSuchAlgorithmException impossible) {
            throw new IllegalStateException(impossible);
        }
        if (store.documents(projectId).stream().anyMatch(d -> Arrays.equals(d.hash(), hash)))
            return outline(user, projectId);
        if (!"DRAFT".equals(project.getStatus()))
            throw new ResponseStatusException(CONFLICT, "已开始分析，不能添加资料");
        byte[] bytes = file.getBytes();
        String key = journal.put(projectId, bytes, type, false);
        if (!store.attach(projectId, name, type, key, bytes, hash)) journal.discard(key);
        return outline(user, projectId);
    }

    @DeleteMapping("/documents/{id}")
    @ResponseStatus(NO_CONTENT)
    void remove(
            @AuthenticationPrincipal Account user,
            @PathVariable long projectId,
            @PathVariable long id) {
        projects.get(user.id(), projectId);
        store.detach(projectId, id);
    }

    @GetMapping("/search")
    Retrieval.Result search(
            @AuthenticationPrincipal Account user,
            @PathVariable long projectId,
            @RequestParam String q,
            @RequestParam(required = false) Long conceptId) {
        projects.get(user.id(), projectId);
        if (q.isBlank() || q.length() > 300)
            throw new ResponseStatusException(BAD_REQUEST, "请输入 1 到 300 字的检索词");
        return retrieval.search(user.id(), projectId, q.strip(), conceptId);
    }

    @GetMapping("/report")
    Object report(@AuthenticationPrincipal Account user, @PathVariable long projectId) {
        projects.get(user.id(), projectId);
        var summary = reviews.summary(projectId);
        if (summary == null) throw new ResponseStatusException(NOT_FOUND, "当前版本尚无审核报告");
        return summary;
    }

    @GetMapping("/artifacts")
    Result artifacts(@AuthenticationPrincipal Account user, @PathVariable long projectId) {
        projects.get(user.id(), projectId);
        var pack = store.manifest(projectId);
        return new Result(pack, pack.report());
    }

    @GetMapping("/evidence/{id}")
    Evidence evidence(
            @AuthenticationPrincipal Account user,
            @PathVariable long projectId,
            @PathVariable String id) {
        projects.get(user.id(), projectId);
        var pack = store.manifest(projectId);
        var point =
                pack.points().stream()
                        .filter(p -> p.id().equals(id))
                        .findFirst()
                        .orElseThrow(() -> new ResponseStatusException(NOT_FOUND, "引用不存在"));
        if (!point.sources().isEmpty()) {
            var src = point.sources().getFirst();
            var original = store.byId(projectId, src.chunkId());
            return new Evidence(id, src.filename(), src.location(), original.text(), src.excerpt());
        }
        var chunk = store.evidenceChunk(projectId, point.seq());
        return new Evidence(
                id, pack.filename(), StudyPack.locate(chunk), chunk.text(), point.text());
    }

    @GetMapping("/exports/{id}")
    ResponseEntity<byte[]> download(
            @AuthenticationPrincipal Account user,
            @PathVariable long projectId,
            @PathVariable long id) {
        projects.get(user.id(), projectId);
        var file =
                store.exported(projectId)
                        .filter(item -> item.id() == id)
                        .orElseThrow(() -> new ResponseStatusException(NOT_FOUND, "学习包不存在"));
        return ResponseEntity.ok()
                .contentType(MediaType.parseMediaType("application/zip"))
                .header(
                        HttpHeaders.CONTENT_DISPOSITION,
                        "attachment; filename=studyforge-" + projectId + ".zip")
                .body(file.verify(objects.get(file.key())));
    }
}
