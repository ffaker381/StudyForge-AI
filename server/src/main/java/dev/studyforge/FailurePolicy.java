package dev.studyforge;

import org.springframework.dao.*;
import org.springframework.transaction.CannotCreateTransactionException;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.server.ResponseStatusException;

/** Safe public diagnostics. Unexpected failures require investigation before replay. */
public record FailurePolicy(int status, String code, String message, boolean retryable) {
    public static FailurePolicy classify(RuntimeException error) {
        if (error instanceof ResponseStatusException http) {
            int status = http.getStatusCode().value();
            if (status == 408 || status == 429 || status == 502 || status == 503 || status == 504)
                return new FailurePolicy(
                        status,
                        ApiError.codeFor(status),
                        status == 429 ? "请求过于频繁，请稍后重试" : "依赖服务暂不可用，请检查服务状态",
                        true);
            if (status >= 500) return internal();
            return new FailurePolicy(
                    status,
                    ApiError.codeFor(status),
                    http.getReason() == null ? "请求无效，请检查输入" : http.getReason(),
                    false);
        }
        if (error instanceof DataIntegrityViolationException)
            return new FailurePolicy(409, "CONFLICT", "数据约束冲突，请检查项目状态", false);
        if (error instanceof TransientDataAccessException
                || error instanceof RecoverableDataAccessException
                || error instanceof DataAccessResourceFailureException
                || error instanceof CannotCreateTransactionException)
            return new FailurePolicy(503, "DATABASE_UNAVAILABLE", "数据服务暂时不可用，请稍后重试", true);
        if (error instanceof DataAccessException)
            return new FailurePolicy(500, "DATABASE_ERROR", "数据库操作失败，请联系维护人员核查", false);
        if (error instanceof ResourceAccessException)
            return new FailurePolicy(503, "UNAVAILABLE", "依赖服务暂不可用，请检查服务状态", true);
        if (error instanceof org.springframework.web.ErrorResponse response
                && response.getStatusCode().is4xxClientError()) {
            int status = response.getStatusCode().value();
            return new FailurePolicy(status, ApiError.codeFor(status), "请求无效，请检查后重试", false);
        }
        return internal();
    }

    private static FailurePolicy internal() {
        return new FailurePolicy(500, "INTERNAL_ERROR", "执行异常，请提供追踪编号联系维护人员", false);
    }

    public static String location(RuntimeException error) {
        for (var frame : error.getStackTrace())
            if (frame.getClassName().startsWith("dev.studyforge.")) return frame.toString();
        return "unknown";
    }
}
