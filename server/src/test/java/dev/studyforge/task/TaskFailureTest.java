package dev.studyforge.task;

import static org.assertj.core.api.Assertions.assertThat;

import dev.studyforge.generation.AgentClient.ModelFailure;
import dev.studyforge.generation.CallBudget;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

class TaskFailureTest {
    @Test
    void distinguishesReplayableErrorsFromPermanentErrors() {
        assertThat(TaskFailure.from(new ModelFailure("HTTP_503", false, "服务忙")))
                .isEqualTo(new TaskFailure("MODEL_HTTP_503", "服务忙", false));
        assertThat(TaskFailure.from(new ModelFailure("HTTP_401", true, "认证失败")).permanent())
                .isTrue();
        assertThat(TaskFailure.from(new CallBudget.Exhausted()).code())
                .isEqualTo("BUDGET_EXCEEDED");
        assertThat(
                        TaskFailure.from(
                                new ResponseStatusException(
                                        HttpStatus.UNPROCESSABLE_ENTITY, "无正文")))
                .isEqualTo(new TaskFailure("INVALID_INPUT", "无正文", true));
        var error = TaskFailure.from(new IllegalStateException("do not disclose"));
        assertThat(error.message()).doesNotContain("disclose");
        assertThat(error.permanent()).isTrue();
        var sql =
                TaskFailure.from(
                        new org.springframework.jdbc.BadSqlGrammarException(
                                "secret", "secret", new java.sql.SQLException()));
        assertThat(sql.permanent()).isTrue();
        assertThat(sql.message()).doesNotContain("secret");
        assertThat(
                        TaskFailure.from(
                                        new org.springframework.dao
                                                .DataAccessResourceFailureException("secret"))
                                .permanent())
                .isFalse();
        assertThat(
                        TaskFailure.from(
                                        new org.springframework.dao.CannotAcquireLockException(
                                                "secret"))
                                .permanent())
                .isFalse();
        assertThat(
                        TaskFailure.from(
                                        new org.springframework.dao.DuplicateKeyException("secret"))
                                .permanent())
                .isTrue();
        for (int status : new int[] {408, 429, 502, 503, 504}) {
            var http =
                    TaskFailure.from(
                            new ResponseStatusException(HttpStatus.valueOf(status), "secret"));
            assertThat(http.permanent()).isFalse();
            assertThat(http.message()).doesNotContain("secret");
        }
        assertThat(TaskFailure.from(new ResponseStatusException(HttpStatus.FORBIDDEN)).permanent())
                .isTrue();
    }
}
