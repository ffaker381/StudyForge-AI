package dev.studyforge.task;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

import com.fasterxml.jackson.databind.ObjectMapper;
import dev.studyforge.ops.ForgeMetrics;
import java.util.List;
import org.junit.jupiter.api.Test;

class SchedulerIsolationTest {
    @Test
    void retryOnlyTheRolledBackCommitAndHonorARevokedLease() {
        for (String result : List.of("ok", "revoked", "locked", "unknown")) {
            var tasks = mock(Tasks.class);
            var work = mock(TaskWork.class);
            var store = mock(DispatchStore.class);
            var message = new Tasks.Message(1, 1);
            var claim =
                    new Tasks.Claim(1, 1, 1, 1, Phase.GENERATE, "CHAPTER:1", "token", 0, null, 0);
            var prepared = new TaskWork.Prepared(() -> {}, mock(Runnable.class), "{}", false);
            when(store.type(message)).thenReturn("GENERATE");
            when(tasks.claim(message)).thenReturn(claim);
            when(work.prepare(claim)).thenReturn(prepared);
            var lock = new org.springframework.dao.CannotAcquireLockException("SQL");
            var call = when(tasks.complete(claim, prepared));
            if (result.equals("unknown")) call.thenThrow(new IllegalStateException());
            else if (result.equals("locked")) call.thenThrow(lock);
            else call.thenThrow(lock).thenReturn(result.equals("ok"));
            var metrics = mock(ForgeMetrics.class);
            var worker = new TaskWorker(tasks, work, store, metrics, null);
            try {
                worker.submit(message);
                verify(metrics, timeout(3000)).stage(eq("GENERATE"), anyString(), anyLong());
                verify(work).prepare(claim);
                verify(tasks, times(result.equals("unknown") ? 1 : 2)).complete(claim, prepared);
                if (result.equals("locked"))
                    verify(tasks)
                            .fail(eq(claim), eq("DATABASE_UNAVAILABLE"), anyString(), eq(false));
                else if (result.equals("unknown"))
                    verify(tasks).fail(eq(claim), eq("EXECUTION_ERROR"), anyString(), eq(true));
                else verify(tasks, never()).fail(any(), anyString(), anyString(), anyBoolean());
                verify(prepared.discard(), times(result.equals("revoked") ? 1 : 0)).run();
            } finally {
                worker.stop();
            }
        }
    }

    @Test
    void saturatedMergeDoesNotOccupyFileWorkers() throws Exception {
        var tasks = mock(Tasks.class);
        var store = mock(DispatchStore.class);
        var worker = new TaskWorker(tasks, null, store, mock(ForgeMetrics.class), null);
        var merge = new Tasks.Message(1, 0);
        var file = new Tasks.Message(2, 0);
        var entered = new java.util.concurrent.CountDownLatch(1);
        var release = new java.util.concurrent.CountDownLatch(1);
        when(store.type(merge)).thenReturn("MERGE");
        when(store.type(file)).thenReturn("PARSE");
        when(tasks.claim(merge))
                .thenAnswer(
                        i -> {
                            entered.countDown();
                            release.await(6, java.util.concurrent.TimeUnit.SECONDS);
                            return null;
                        });
        try {
            worker.submit(merge);
            assertThat(entered.await(3, java.util.concurrent.TimeUnit.SECONDS)).isTrue();
            for (int i = 0; i < 17; i++) worker.submit(merge);
            verify(store).dispatched(1, "BACKPRESSURE");
            worker.submit(file);
            verify(tasks, timeout(2000)).claim(file);
        } finally {
            release.countDown();
            worker.stop();
        }
    }

    @Test
    void brokenRowDoesNotBlockNextDispatch() {
        var store = mock(DispatchStore.class);
        var worker = mock(TaskWorker.class);
        var a = new Tasks.Message(1, 0);
        var b = new Tasks.Message(2, 0);
        when(store.due())
                .thenReturn(
                        List.of(
                                new DispatchStore.Ready(a, 1, 3, null, "PLAN"),
                                new DispatchStore.Ready(b, 1, 4, null, "PLAN")));
        when(store.reserve(1)).thenThrow(new IllegalStateException());
        when(store.reserve(2)).thenReturn(true);
        var dispatcher =
                new TaskDispatcher(
                        store,
                        worker,
                        null,
                        new ObjectMapper(),
                        mock(ForgeMetrics.class),
                        "local",
                        "test",
                        "");
        dispatcher.dispatch();
        verify(worker).submit(b);
    }

    @Test
    void recoveryContinuesAfterBadProject() {
        var recovery = mock(TaskRecovery.class);
        var tasks = mock(Tasks.class);
        when(recovery.overdue()).thenReturn(List.of(1L, 2L));
        doThrow(new IllegalStateException()).when(recovery).expire(1);
        var worker = new TaskWorker(tasks, null, null, mock(ForgeMetrics.class), recovery);
        try {
            worker.recover();
            verify(recovery).expire(2);
            verify(tasks).expired();
        } finally {
            worker.stop();
        }
    }

    @Test
    void poisonRequiresDurableRecordWhileDependencyErrorsAreRedelivered() {
        var store = mock(DispatchStore.class);
        var worker = mock(TaskWorker.class);
        var dispatcher =
                new TaskDispatcher(
                        store,
                        worker,
                        null,
                        new ObjectMapper(),
                        mock(ForgeMetrics.class),
                        "local",
                        "test",
                        "");
        var broken = "{bad".getBytes();
        doThrow(new IllegalStateException()).doNothing().when(store).reject(broken, "INVALID_JSON");
        assertThat(dispatcher.receive(broken)).isFalse();
        assertThat(dispatcher.receive(broken)).isTrue();
        for (var raw :
                List.of(
                        "null",
                        "{}",
                        "{\"id\":1,\"version\":-1}",
                        "{\"id\":1.2,\"version\":0}",
                        "{\"id\":2,\"version\":0} true",
                        "{\"id\":1,\"id\":2,\"version\":0}"))
            assertThat(dispatcher.receive(raw.getBytes())).isTrue();
        verifyNoInteractions(worker);
        var valid = "{\"id\":42,\"version\":0}".getBytes();
        doThrow(new IllegalStateException())
                .doNothing()
                .when(worker)
                .submit(new Tasks.Message(42, 0));
        assertThat(dispatcher.receive(valid)).isFalse();
        assertThat(dispatcher.receive(valid)).isTrue();
    }

    @Test
    void oneRenewalExceptionDoesNotAbortOtherHeartbeats() throws Exception {
        var tasks = mock(Tasks.class);
        var store = mock(DispatchStore.class);
        var ready = new java.util.concurrent.CountDownLatch(2);
        var finish = new java.util.concurrent.CountDownLatch(1);
        when(store.type(any())).thenReturn("PLAN");
        when(tasks.claim(any()))
                .thenAnswer(
                        call -> {
                            Tasks.Message msg = call.getArgument(0);
                            return new Tasks.Claim(
                                    msg.id(),
                                    0,
                                    1,
                                    msg.id(),
                                    Phase.PLAN,
                                    "ROOT",
                                    "token" + msg.id(),
                                    0,
                                    null,
                                    0);
                        });
        when(tasks.renew(any())).thenThrow(new IllegalStateException()).thenReturn(true);
        var worker =
                new TaskWorker(
                        tasks,
                        c -> {
                            ready.countDown();
                            try {
                                finish.await(5, java.util.concurrent.TimeUnit.SECONDS);
                            } catch (InterruptedException ex) {
                                Thread.currentThread().interrupt();
                            }
                            return new TaskWork.Prepared(() -> {}, "{}");
                        },
                        store,
                        mock(ForgeMetrics.class),
                        null);
        try {
            worker.submit(new Tasks.Message(1, 0));
            worker.submit(new Tasks.Message(2, 0));
            assertThat(ready.await(3, java.util.concurrent.TimeUnit.SECONDS)).isTrue();
            worker.heartbeat();
            verify(tasks, times(2)).renew(any());
        } finally {
            finish.countDown();
            worker.stop();
        }
    }
}
