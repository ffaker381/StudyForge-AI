package dev.studyforge.project;

import dev.studyforge.auth.Account;
import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import java.time.*;
import java.util.List;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

@RestController
@RequestMapping("/api/v1/projects")
@RequiredArgsConstructor
class ProjectController {
    private final ProjectService service;

    private final dev.studyforge.generation.AgentClient agent;
    private final MaterialStore materials;

    record Settings(int limit, boolean remote, boolean loopback, String model) {}

    @GetMapping("/settings")
    Settings settings() {
        return new Settings(materials.limit(), agent.remote(), agent.loopback(), agent.modelName());
    }

    record Draft(
            @NotBlank @Size(max = 120) String title,
            @NotBlank @Size(max = 2000) String goal,
            @NotNull Project.Options options) {}

    record View(
            long id,
            String title,
            String goal,
            Project.Options options,
            String status,
            Instant createdAt,
            Instant updatedAt,
            int requested,
            Integer delivered) {
        static View from(Project project, ProjectService.Counts counts) {
            return new View(
                    project.getId(),
                    project.getTitle(),
                    project.getGoal(),
                    project.getOptions(),
                    project.getStatus(),
                    project.getCreatedAt().toInstant(ZoneOffset.UTC),
                    project.getUpdatedAt().toInstant(ZoneOffset.UTC),
                    counts == null ? project.getOptions().questionCount() : counts.requested(),
                    counts != null
                                    && List.of("COMPLETED", "PARTIAL_SUCCESS")
                                            .contains(project.getStatus())
                            ? counts.delivered()
                            : null);
        }
    }

    record Page(List<View> items, long total, int page, int size) {}

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    View create(@AuthenticationPrincipal Account user, @Valid @RequestBody Draft draft) {
        var opts = draft.options();
        if (!opts.handbook() && !opts.quiz()) throw bad("至少选择一种输出");
        if (opts.handbook() && (opts.targetWords() < 1 || opts.targetWords() > 100000)) {
            throw bad("手册目标字数范围为 1 至 100000");
        }
        if (opts.quiz() && (opts.questionCount() < 1 || opts.questionCount() > 100)) {
            throw bad("题目数量范围为 1 至 100");
        }
        var selected =
                new Project.Options(
                        opts.handbook(),
                        opts.quiz(),
                        opts.handbook() ? opts.targetWords() : 0,
                        opts.quiz() ? opts.questionCount() : 0);
        return View.from(service.create(user.id(), draft.title(), draft.goal(), selected), null);
    }

    @GetMapping
    Page list(
            @AuthenticationPrincipal Account user,
            @RequestParam(defaultValue = "1") int page,
            @RequestParam(defaultValue = "12") int size) {
        if (page < 1 || size < 1 || size > 100) throw bad("页码从 1 开始，每页最多 100 条");
        var result = service.page(user.id(), page, size);
        return new Page(
                result.items().stream()
                        .map(p -> View.from(p, result.counts().get(p.getId())))
                        .toList(),
                result.total(),
                page,
                size);
    }

    @GetMapping("/{id}")
    View get(@AuthenticationPrincipal Account user, @PathVariable long id) {
        var project = service.get(user.id(), id);
        return View.from(project, service.counts(user.id(), List.of(project)).get(id));
    }

    @DeleteMapping("/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void delete(@AuthenticationPrincipal Account user, @PathVariable long id) {
        service.delete(user.id(), id);
    }

    private ResponseStatusException bad(String reason) {
        return new ResponseStatusException(HttpStatus.BAD_REQUEST, reason);
    }
}
