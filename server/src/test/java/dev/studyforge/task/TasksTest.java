package dev.studyforge.task;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.ImportAutoConfiguration;
import org.springframework.boot.autoconfigure.data.redis.RedisAutoConfiguration;
import org.springframework.boot.test.autoconfigure.jdbc.AutoConfigureTestDatabase;
import org.springframework.boot.test.autoconfigure.jdbc.JdbcTest;
import org.springframework.context.annotation.Import;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;

@JdbcTest
@ActiveProfiles("test")
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@Import({Tasks.class, TaskRecovery.class, DispatchStore.class, ProgressRelay.class})
@ImportAutoConfiguration(RedisAutoConfiguration.class)
class TasksTest {
    @org.springframework.test.context.bean.override.mockito.MockitoBean ProgressStreams streams;
    @Autowired Tasks tasks;
    @Autowired DispatchStore dispatch;
    @Autowired TaskRecovery recovery;
    @Autowired JdbcTemplate db;
    @Autowired StringRedisTemplate redis;
    long owner, project;
    Tasks.Message parse;
    final AtomicInteger writes = new AtomicInteger();
    final TaskWork.Prepared result = new TaskWork.Prepared(writes::incrementAndGet, "{}");

    @BeforeEach
    void setup() {
        String login = UUID.randomUUID().toString().replace("-", "");
        db.update("INSERT INTO app_user(login_name,password_hash) VALUES(?, 'test')", login);
        owner = db.queryForObject("SELECT id FROM app_user WHERE login_name=?", Long.class, login);
        db.update(
                "INSERT INTO project(user_id,title,goal,options_json) VALUES(?,'t','g','{}')",
                owner);
        project = db.queryForObject("SELECT id FROM project WHERE user_id=?", Long.class, owner);
        db.update(
                """
                INSERT INTO document(project_id,filename,mime_type,byte_size,sha256,object_key,parse_status)
                VALUES(?,'f.txt','text/plain',1,?,'key','UPLOADED')
                """,
                project,
                new byte[32]);
        tasks.start(owner, project);
        parse = latest();
    }

    private void expireRun() {
        db.update(
                "UPDATE project SET deadline_at=? WHERE id=?",
                Tasks.now().minusSeconds(1),
                project);
    }

    @Test
    void renewalRequiresTheSameProjectVersionAsCompletion() {
        var worker = tasks.claim(parse);
        db.update("UPDATE project SET plan_version=plan_version+1 WHERE id=?", project);
        assertThat(tasks.renew(worker)).isFalse();
        assertThat(tasks.complete(worker, result)).isFalse();
        assertThat(writes).hasValue(0);
    }

    @Test
    void overdueRunRejectsHealthyHeartbeatAndLateResultThenReplaysOnce() {
        var worker = tasks.claim(parse);
        assertThat(tasks.renew(worker)).isTrue();
        expireRun();
        assertThat(tasks.renew(worker)).isFalse();
        assertThat(tasks.complete(worker, result)).isFalse();
        assertThat(recovery.overdue()).contains(project);
        recovery.expire(project);
        recovery.expire(project);
        assertThat(tasks.failures(owner, project))
                .singleElement()
                .satisfies(f -> assertThat(f.code()).isEqualTo("DEADLINE_EXCEEDED"));
        assertThat(tasks.snapshot(owner, project).status()).isEqualTo("FAILED");
        tasks.retry(owner, project, parse.id());
        recovery.expire(project);
        assertThat(tasks.failures(owner, project).getFirst().replayedAt()).isNotNull();
        assertThat(tasks.complete(worker, result)).isFalse();
        assertThat(tasks.complete(tasks.claim(parse), result)).isTrue();
        assertThat(writes).hasValue(1);
    }

    @Test
    void queueTimeCountsAndCanceledSiblingsShareNewWindow() {
        db.update(
                """
                INSERT INTO sub_task(project_id,plan_version,task_type,target_key,next_run_at)
                VALUES(?,0,'PARSE','sibling',?)
                """,
                project,
                Tasks.now());
        expireRun();
        assertThat(dispatch.due()).extracting(DispatchStore.Ready::message).doesNotContain(parse);
        assertThat(tasks.claim(parse)).isNull();
        recovery.expire(project);
        assertThat(tasks.snapshot(owner, project).tasks())
                .extracting(Tasks.Unit::status)
                .containsExactly("FAILED", "CANCELED");
        tasks.retry(owner, project, parse.id());
        assertThat(tasks.snapshot(owner, project).tasks())
                .extracting(Tasks.Unit::status)
                .containsExactly("PENDING", "PENDING");
    }

    @Test
    void stageChangesAndAutoRetriesDoNotResetDeadline() {
        var end = Tasks.now().plusSeconds(60);
        db.update("UPDATE project SET deadline_at=? WHERE id=?", end, project);
        tasks.fail(tasks.claim(parse), "TIMEOUT", "retry", false);
        makeDue();
        tasks.complete(tasks.claim(parse), result);
        assertThat(
                        db.queryForObject(
                                "SELECT deadline_at FROM project WHERE id=?",
                                java.time.LocalDateTime.class,
                                project))
                .isEqualTo(end);
        tasks.complete(tasks.claim(latest()), result);
        tasks.complete(tasks.claim(latest()), result);
        assertThat(
                        db.queryForObject(
                                "SELECT deadline_at FROM project WHERE id=?",
                                java.time.LocalDateTime.class,
                                project))
                .isEqualTo(end);
        assertThat(tasks.snapshot(owner, project).status()).isEqualTo("GENERATING");
        for (int i = 0; i < 3; i++)
            assertThat(tasks.complete(tasks.claim(latest()), result)).isTrue();
        assertThat(
                        db.queryForObject(
                                "SELECT deadline_at FROM project WHERE id=?",
                                java.time.LocalDateTime.class,
                                project))
                .isNull();
    }

    private Tasks.Message latest() {
        var t = tasks.snapshot(owner, project).tasks().getLast();
        return new Tasks.Message(t.id(), t.version());
    }

    private void makeDue() {
        db.update(
                "UPDATE sub_task SET next_run_at=? WHERE id=?",
                Tasks.now().minusSeconds(1),
                latest().id());
    }

    @Test
    void retryDoesNotReviveCanceledSiblingsFromAnotherVersion() {
        tasks.cancel(owner, project);
        db.update(
                """
                INSERT INTO sub_task(project_id,plan_version,task_type,status,target_key,next_run_at)
                VALUES(?,1,'GENERATE','CANCELED','old',?),(?,2,'GENERATE','CANCELED','new',?)
                """,
                project,
                Tasks.now(),
                project,
                Tasks.now());
        db.update("UPDATE project SET plan_version=2,stage='GENERATE' WHERE id=?", project);
        var current = latest();
        assertThat(current.version()).isEqualTo(2);
        tasks.retry(owner, project, current.id());
        assertThat(
                        db.queryForObject(
                                "SELECT status FROM sub_task WHERE project_id=? AND plan_version=1",
                                String.class,
                                project))
                .isEqualTo("CANCELED");
        assertThat(tasks.snapshot(owner, project).tasks())
                .extracting(Tasks.Unit::version)
                .containsExactly(0, 2);
    }

    @Test
    void lateBrokerConfirmationCannotChangeCanceledSnapshot() {
        assertThat(dispatch.reserve(parse.id())).isTrue();
        tasks.cancel(owner, project);
        var canceled = tasks.snapshot(owner, project);
        assertThat(canceled.status()).isEqualTo("CANCELED");
        dispatch.dispatched(parse.id(), "SENT");
        assertThat(tasks.snapshot(owner, project).tasks()).isEqualTo(canceled.tasks());
    }

    @Test
    void legacyPlanWaitsForOwnerAndResumesOnce() {
        db.update(
                "UPDATE project SET status='WAIT_CONFIRM',stage='OUTLINE',deadline_at=NULL WHERE id=?",
                project);
        db.update("UPDATE sub_task SET status='SUCCEEDED' WHERE project_id=?", project);
        assertThat(tasks.snapshot(owner, project).active()).isFalse();
        org.assertj.core.api.Assertions.assertThatThrownBy(
                        () -> tasks.resumeLegacy(owner + 1, project))
                .isInstanceOf(org.springframework.web.server.ResponseStatusException.class);
        tasks.resumeLegacy(owner, project);
        tasks.resumeLegacy(owner, project);
        assertThat(tasks.snapshot(owner, project).tasks())
                .filteredOn(u -> u.type() == Phase.GENERATE)
                .hasSize(1);
    }

    @Test
    void redeliveryAndAutomaticPlanningCommitOneResultPerStage() {
        tasks.start(owner, project);
        assertThat(dispatch.reserve(parse.id())).isTrue();
        assertThat(dispatch.reserve(parse.id())).isFalse();
        dispatch.dispatched(parse.id(), "SENT");
        db.update(
                "UPDATE sub_task SET dispatch_until=? WHERE id=?",
                Tasks.now().minusSeconds(1),
                parse.id());
        assertThat(dispatch.due()).extracting(DispatchStore.Ready::message).contains(parse);
        var first = tasks.claim(parse);
        assertThat(tasks.claim(parse)).isNull();
        assertThat(tasks.complete(first, result)).isTrue();
        assertThat(tasks.complete(first, result)).isFalse();
        tasks.complete(tasks.claim(latest()), result);
        tasks.complete(tasks.claim(latest()), result);
        assertThat(tasks.claim(parse)).isNull();
        for (var phase : new Phase[] {Phase.GENERATE, Phase.VALIDATE, Phase.EXPORT}) {
            var message = latest();
            var claim = tasks.claim(message);
            assertThat(claim.type()).isEqualTo(phase);
            assertThat(tasks.complete(claim, result)).isTrue();
            assertThat(tasks.claim(message)).isNull();
            assertThat(tasks.complete(claim, result)).isFalse();
        }
        assertThat(writes).hasValue(6);
        assertThat(tasks.snapshot(owner, project).tasks()).hasSize(6);
        assertThat(tasks.snapshot(owner, project).status()).isEqualTo("COMPLETED");
    }

    @Test
    void expiredWorkerCannotCommitEvenAfterReplacementIsRunning() {
        var old = tasks.claim(parse);
        assertThat(tasks.renew(old)).isTrue();
        db.update(
                "UPDATE sub_task SET lease_until=? WHERE id=?",
                Tasks.now().minusSeconds(1),
                parse.id());
        assertThat(tasks.renew(old)).isFalse();
        assertThat(tasks.complete(old, result)).isFalse();
        var expired =
                tasks.expired().stream()
                        .filter(row -> row.id() == old.id())
                        .findFirst()
                        .orElseThrow();
        tasks.fail(expired, "LEASE_EXPIRED", "expired", false);
        assertThat(tasks.claim(parse)).isNull();
        makeDue();
        var replacement = tasks.claim(parse);
        assertThat(replacement.token()).isNotEqualTo(old.token());
        tasks.fail(old, "ERROR", "old", true);
        assertThat(tasks.complete(old, result)).isFalse();
        assertThat(tasks.complete(replacement, result)).isTrue();
        assertThat(writes).hasValue(1);
    }

    @Test
    void cancellationAndNewVersionFenceLateWrites() {
        var old = tasks.claim(parse);
        tasks.cancel(owner, project);
        assertThat(tasks.claim(parse)).isNull();
        assertThat(tasks.renew(old)).isFalse();
        tasks.retry(owner, project, parse.id());
        var replacement = tasks.claim(parse);
        assertThat(tasks.complete(old, result)).isFalse();
        db.update("UPDATE project SET plan_version=1 WHERE id=?", project);
        assertThat(tasks.complete(replacement, result)).isFalse();
        assertThat(writes).hasValue(0);
    }

    @Test
    void transientFailureExhaustsThreeRetriesAndManualRetryPreservesEarlierResults() {
        tasks.complete(tasks.claim(parse), result);
        tasks.complete(tasks.claim(latest()), result);
        tasks.complete(tasks.claim(latest()), result);
        var message = latest();
        for (int i = 0; i <= 3; i++) {
            var claim = tasks.claim(message);
            assertThat(claim.retries()).isEqualTo(i);
            tasks.fail(claim, "TIMEOUT", "timeout", false);
            assertThat(tasks.claim(message)).isNull();
            makeDue();
        }
        var failed = tasks.snapshot(owner, project);
        assertThat(failed.status()).isEqualTo("FAILED");
        assertThat(failed.failed()).isEqualTo(1);
        tasks.retry(owner, project, message.id());
        assertThat(tasks.complete(tasks.claim(message), result)).isTrue();
        var recovered = tasks.snapshot(owner, project);
        assertThat(recovered.status()).isEqualTo("VALIDATING");
        assertThat(recovered.tasks())
                .extracting(Tasks.Unit::attempt)
                .containsExactly(1, 1, 1, 5, 0);
        assertThat(writes).hasValue(4);
    }

    @Test
    @EnabledIfEnvironmentVariable(named = "SF_TEST_TRANSPORT", matches = "rocket")
    void globalAndUserLimitsAreAtomic() {
        var limit = new RateLimit(redis, "StudyForgeTest" + UUID.randomUUID(), 2, 1);
        assertThat(limit.allow(1)).isTrue();
        assertThat(limit.allow(1)).isFalse();
        assertThat(limit.allow(2)).isTrue();
        assertThat(limit.allow(3)).isFalse();
    }

    @Test
    void rejectedBodiesAreDeduplicatedWithoutStoringRawContent() throws Exception {
        byte[] payload = "sensitive sample text".getBytes(java.nio.charset.StandardCharsets.UTF_8);
        dispatch.reject(payload, "INVALID_JSON");
        dispatch.reject(payload, "INVALID_JSON");
        var digest =
                db.queryForObject(
                        "SELECT digest FROM message_rejection WHERE reason='INVALID_JSON' AND digest=?",
                        String.class,
                        java.util.HexFormat.of()
                                .formatHex(
                                        java.security.MessageDigest.getInstance("SHA-256")
                                                .digest(payload)));
        assertThat(digest).matches("[a-f0-9]{64}");
    }

    @Test
    void transactionRollbackDoesNotPublishProgress() {
        recovery.changed(project);
        org.springframework.test.context.transaction.TestTransaction.flagForRollback();
        org.springframework.test.context.transaction.TestTransaction.end();
        org.mockito.Mockito.verifyNoInteractions(streams);
    }
}
