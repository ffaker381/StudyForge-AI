package dev.studyforge;

import static org.assertj.core.api.Assertions.assertThat;

import dev.studyforge.ops.TraceScope;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

class ApiErrorsTest {
    @Test
    void preservesMessagesButHidesUnexpectedDetails() {
        var errors = new ApiErrors();
        try (var scope = TraceScope.request()) {
            assertThat(errors.tooLarge().code()).isEqualTo("UPLOAD_TOO_LARGE");
            assertThat(errors.duplicate().code()).isEqualTo("CONFLICT");
            assertThat(errors.duplicate().message()).doesNotContain("用户名");
            var status = errors.status(new ResponseStatusException(HttpStatus.NOT_FOUND, "项目不存在"));
            assertThat(status.getStatusCode().value()).isEqualTo(404);
            assertThat(status.getBody())
                    .isEqualTo(new ApiError("NOT_FOUND", "项目不存在", TraceScope.id()));
            var outage =
                    errors.unexpected(
                            new org.springframework.dao.DataAccessResourceFailureException(
                                    "password"));
            assertThat(outage.getStatusCode().value()).isEqualTo(503);
            assertThat(outage.getBody().code()).isEqualTo("DATABASE_UNAVAILABLE");
            assertThat(
                            errors.status(
                                            new ResponseStatusException(
                                                    HttpStatus.SERVICE_UNAVAILABLE, "password"))
                                    .getBody()
                                    .message())
                    .doesNotContain("password");
            var failure = errors.unexpected(new IllegalStateException("raw credentials"));
            assertThat(failure.getStatusCode().value()).isEqualTo(500);
            assertThat(failure.getBody().message()).doesNotContain("credentials");
            assertThat(failure.getBody().code()).isEqualTo("INTERNAL_ERROR");
        }
    }
}
