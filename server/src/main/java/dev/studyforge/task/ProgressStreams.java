package dev.studyforge.task;

import java.io.IOException;
import java.time.Instant;
import java.util.Set;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;
import lombok.RequiredArgsConstructor;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

/** A notification is only an invalidation. Serialized reads of the primary fence delayed events. */
@Component
@RequiredArgsConstructor
class ProgressStreams {
    private final Tasks tasks;
    private final ConcurrentMap<Long, Group> groups = new ConcurrentHashMap<>();

    SseEmitter subscribe(long owner, long project) throws IOException {
        var stream = new SseEmitter(120_000L);
        attach(owner, project, stream);
        return stream;
    }

    void attach(long owner, long project, SseEmitter stream) throws IOException {
        var first = tasks.snapshot(owner, project);
        send(stream, first);
        if (!first.active()) {
            stream.complete();
            return;
        }
        var client = new Client(project, stream, first);
        groups.compute(
                project,
                (id, group) -> {
                    if (group == null) group = new Group(owner, id);
                    if (group.owner != owner)
                        throw new IllegalStateException("Project owner changed");
                    group.clients.add(client);
                    return group;
                });
        stream.onCompletion(client::remove);
        stream.onTimeout(client::finish);
        stream.onError(error -> client.remove());
        // Reconcile a commit racing the first SELECT and listener registration.
        refresh(project);
    }

    private static void send(SseEmitter stream, Tasks.Snapshot snapshot) throws IOException {
        stream.send(SseEmitter.event().name("progress").data(snapshot));
    }

    void refresh(long project) {
        var group = groups.get(project);
        if (group != null) group.request();
    }

    @Scheduled(fixedDelay = 10000)
    void reconcile() {
        groups.values().forEach(Group::request);
    }

    private final class Group {
        final long owner, project;
        final Set<Client> clients = ConcurrentHashMap.newKeySet();
        private boolean running, dirty;

        Group(long owner, long project) {
            this.owner = owner;
            this.project = project;
        }

        synchronized void request() {
            if (running) {
                dirty = true;
                return;
            }
            running = true;
            Thread.startVirtualThread(this::drain);
        }

        private void drain() {
            while (true) {
                // Do not deliver an in-flight read to a subscriber that joined after it began.
                var batch = clients.toArray(Client[]::new);
                try {
                    var current = tasks.snapshot(owner, project);
                    for (var client : batch) client.offer(current);
                } catch (RuntimeException deletedOrUnavailable) {
                    for (var client : batch) client.finish();
                }
                synchronized (this) {
                    if (!dirty || clients.isEmpty()) {
                        running = false;
                        return;
                    }
                    dirty = false;
                }
            }
        }
    }

    private final class Client {
        private final long project;
        private final SseEmitter stream;
        private final AtomicBoolean closed = new AtomicBoolean();
        private Tasks.Snapshot last, pending;
        private boolean sending;

        Client(long project, SseEmitter stream, Tasks.Snapshot first) {
            this.project = project;
            this.stream = stream;
            last = first;
        }

        synchronized void offer(Tasks.Snapshot next) {
            if (closed.get() || !last.active()) return;
            if (next.version() < last.version()) return;
            if (next.version() == last.version()
                    && next.tasks().equals(last.tasks())
                    && next.status().equals(last.status())
                    && java.util.Objects.equals(next.stage(), last.stage())
                    && last.time().plusSeconds(10).isAfter(Instant.now())) return;
            pending = last = next;
            if (!sending) {
                sending = true;
                Thread.startVirtualThread(this::write);
            }
        }

        private void write() {
            while (!closed.get()) {
                Tasks.Snapshot next;
                synchronized (this) {
                    next = pending;
                    if (next == null) {
                        sending = false;
                        return;
                    }
                    pending = null;
                }
                try {
                    send(stream, next);
                } catch (IOException | RuntimeException disconnected) {
                    finish();
                    return;
                }
                if (!next.active()) {
                    finish();
                    return;
                }
            }
        }

        void remove() {
            if (!closed.compareAndSet(false, true)) return;
            groups.computeIfPresent(
                    project,
                    (id, group) -> {
                        group.clients.remove(this);
                        return group.clients.isEmpty() ? null : group;
                    });
        }

        void finish() {
            remove();
            stream.complete();
        }
    }
}
