package dev.studyforge.task;

import dev.studyforge.ops.ForgeMetrics;
import dev.studyforge.ops.TraceScope;
import jakarta.annotation.PreDestroy;
import java.util.concurrent.*;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

@Slf4j
@Component
@RequiredArgsConstructor
class TaskWorker {
    private final Tasks tasks;
    private final TaskWork work;
    private final DispatchStore dispatch;
    private final ForgeMetrics metrics;
    private final TaskRecovery recovery;
    private final ConcurrentMap<String, Running> running = new ConcurrentHashMap<>();

    private static final class Running {
        final Tasks.Claim claim;
        private Thread preparing = Thread.currentThread();

        Running(Tasks.Claim claim) {
            this.claim = claim;
        }

        synchronized void stopPreparing() {
            if (preparing != null) preparing.interrupt();
        }

        synchronized void finishedPreparing() {
            preparing = null;
            Thread.interrupted(); // never interrupt a database commit or a reused pool thread
        }
    }

    private final ExecutorService io = pool("file", 2);
    private final ExecutorService merge = pool("merge", 1);
    private final ExecutorService generation = pool("generate", 2);

    private static ExecutorService pool(String name, int size) {
        return new ThreadPoolExecutor(
                size,
                size,
                0,
                TimeUnit.SECONDS,
                new ArrayBlockingQueue<>(16),
                Thread.ofPlatform().name("studyforge-" + name + "-", 1).factory());
    }

    // Queueing does not start a lease. Unclaimed deliveries remain recoverable in MySQL.
    void submit(Tasks.Message message) {
        var type = dispatch.type(message);
        if (type == null) return;
        var executor =
                switch (type) {
                    case "MERGE" -> merge;
                    case "PLAN", "GENERATE", "VALIDATE" -> generation;
                    default -> io;
                };
        try {
            executor.execute(() -> execute(message));
        } catch (RejectedExecutionException full) {
            dispatch.dispatched(message.id(), "BACKPRESSURE");
        }
    }

    private void execute(Tasks.Message message) {
        var claim = tasks.claim(message);
        if (claim == null) return;
        try (var scope =
                TraceScope.task(
                        claim.traceId(), claim.project(), claim.id(), claim.type().name())) {
            metrics.queue(claim.type().name(), claim.queueMillis());
            run(claim);
        }
    }

    private void run(Tasks.Claim claim) {
        var start = System.nanoTime();
        String outcome = "failed";
        log.info("task claimed retries={}", claim.retries());
        var active = new Running(claim);
        running.put(claim.token(), active);
        try {
            TaskWork.Prepared prepared;
            try {
                prepared = work.prepare(claim);
            } finally {
                active.finishedPreparing();
            }
            if (!complete(claim, prepared)) {
                outcome = "stale";
                prepared.discard().run();
            } else if (!prepared.empty()) outcome = "success";
        } catch (RuntimeException ex) {
            var failure = TaskFailure.from(ex);
            log.warn(
                    "task failure code={} type={} location={}",
                    failure.code(),
                    ex.getClass().getSimpleName(),
                    dev.studyforge.FailurePolicy.location(ex));
            tasks.fail(claim, failure.code(), failure.message(), failure.permanent());
        } finally {
            running.remove(claim.token());
            metrics.stage(claim.type().name(), outcome, System.nanoTime() - start);
            log.info("task finished outcome={}", outcome);
        }
    }

    private boolean complete(Tasks.Claim claim, TaskWork.Prepared prepared) {
        try {
            return tasks.complete(claim, prepared);
        } catch (org.springframework.dao.CannotAcquireLockException contention) {
            // The transactional proxy has rolled back. Only replay the DB-only part publication.
            if (claim.type() != Phase.GENERATE || claim.target().equals("ROOT")) throw contention;
            log.warn("generation commit lock conflict, retrying publication once");
            return tasks.complete(claim, prepared);
        }
    }

    private void isolate(String kind, long id, Runnable action) {
        try {
            action.run();
        } catch (RuntimeException ex) {
            metrics.incident(kind);
            log.warn(
                    "maintenance failed kind={} id={} type={}",
                    kind,
                    id,
                    ex.getClass().getSimpleName());
        }
    }

    @Scheduled(fixedDelay = 2000)
    void heartbeat() {
        running.forEach(
                (token, active) ->
                        isolate(
                                "renew",
                                active.claim.id(),
                                () -> {
                                    if (!tasks.renew(active.claim) && running.remove(token, active))
                                        active.stopPreparing();
                                }));
    }

    @Scheduled(fixedDelay = 1000)
    void recover() {
        isolate(
                "recovery",
                0,
                () -> {
                    for (long project : recovery.overdue())
                        isolate("recovery", project, () -> recovery.expire(project));
                });
        isolate(
                "recovery",
                0,
                () -> {
                    for (var claim : tasks.expired())
                        isolate(
                                "recovery",
                                claim.id(),
                                () -> tasks.fail(claim, "LEASE_EXPIRED", "执行超时，租约已过期", false));
                });
    }

    @PreDestroy
    void stop() {
        merge.shutdownNow();
        generation.shutdownNow();
        io.shutdownNow();
    }
}
