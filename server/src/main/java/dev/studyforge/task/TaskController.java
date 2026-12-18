package dev.studyforge.task;

import dev.studyforge.auth.Account;
import java.io.IOException;
import java.net.URI;
import lombok.RequiredArgsConstructor;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

@RestController
@RequestMapping("/api/v1/projects/{projectId}")
@RequiredArgsConstructor
class TaskController {
    private final Tasks tasks;

    private final ProgressStreams progress;

    @PostMapping("/analyze")
    ResponseEntity<Tasks.Snapshot> analyze(
            @AuthenticationPrincipal Account user, @PathVariable long projectId) {
        tasks.start(user.id(), projectId);
        return accepted(user, projectId);
    }

    @PostMapping("/confirm")
    ResponseEntity<Tasks.Snapshot> resumeLegacy(
            @AuthenticationPrincipal Account user, @PathVariable long projectId) {
        tasks.resumeLegacy(user.id(), projectId);
        return accepted(user, projectId);
    }

    @PostMapping("/cancel")
    Tasks.Snapshot cancel(@AuthenticationPrincipal Account user, @PathVariable long projectId) {
        tasks.cancel(user.id(), projectId);
        return status(user, projectId);
    }

    @PostMapping("/tasks/{taskId}/retry")
    ResponseEntity<Tasks.Snapshot> retry(
            @AuthenticationPrincipal Account user,
            @PathVariable long projectId,
            @PathVariable long taskId) {
        tasks.retry(user.id(), projectId, taskId);
        return accepted(user, projectId);
    }

    private ResponseEntity<Tasks.Snapshot> accepted(Account user, long projectId) {
        return ResponseEntity.accepted()
                .location(URI.create("/api/v1/projects/" + projectId + "/status"))
                .body(status(user, projectId));
    }

    @GetMapping("/failures")
    java.util.List<TaskRecovery.Failure> failures(
            @AuthenticationPrincipal Account user, @PathVariable long projectId) {
        return tasks.failures(user.id(), projectId);
    }

    @GetMapping("/status")
    Tasks.Snapshot status(@AuthenticationPrincipal Account user, @PathVariable long projectId) {
        return tasks.snapshot(user.id(), projectId);
    }

    @GetMapping(value = "/events", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    SseEmitter events(@AuthenticationPrincipal Account user, @PathVariable long projectId)
            throws IOException {
        return progress.subscribe(user.id(), projectId);
    }
}
