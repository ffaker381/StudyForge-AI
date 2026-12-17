package dev.studyforge.task;

/** Prepare outside a transaction. Only the current lease holder may commit. */
public interface TaskWork {
    record Prepared(
            Runnable commit, Runnable discard, String checkpoint, boolean partial, boolean empty) {
        public Prepared(Runnable commit, Runnable discard, String checkpoint, boolean partial) {
            this(commit, discard, checkpoint, partial, false);
        }

        public Prepared(Runnable commit, String checkpoint) {
            this(commit, () -> {}, checkpoint, false);
        }
    }

    Prepared prepare(Tasks.Claim claim);
}
