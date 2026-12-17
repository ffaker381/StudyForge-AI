package dev.studyforge;

import dev.studyforge.ops.TraceScope;

public record ApiError(String code, String message, String traceId) {
    public static ApiError of(int status, String message) {
        return new ApiError(codeFor(status), message, TraceScope.id());
    }

    static String codeFor(int status) {
        return switch (status) {
            case 400 -> "INVALID_REQUEST";
            case 401 -> "UNAUTHORIZED";
            case 403 -> "FORBIDDEN";
            case 404 -> "NOT_FOUND";
            case 405 -> "METHOD_NOT_ALLOWED";
            case 415 -> "UNSUPPORTED_MEDIA_TYPE";
            case 409 -> "CONFLICT";
            case 413 -> "UPLOAD_TOO_LARGE";
            case 422 -> "INVALID_INPUT";
            case 429 -> "RATE_LIMITED";
            case 503 -> "UNAVAILABLE";
            default -> status >= 500 ? "INTERNAL_ERROR" : "HTTP_" + status;
        };
    }
}
