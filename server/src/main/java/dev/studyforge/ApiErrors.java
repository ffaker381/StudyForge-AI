package dev.studyforge;

import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.http.*;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;
import org.springframework.web.server.ResponseStatusException;

@Slf4j
@RestControllerAdvice
class ApiErrors {
    @ExceptionHandler(org.springframework.web.multipart.MaxUploadSizeExceededException.class)
    @ResponseStatus(HttpStatus.PAYLOAD_TOO_LARGE)
    ApiError tooLarge() {
        return ApiError.of(413, "文件大小超出限制，请上传 30 MB 以内的文件");
    }

    @ExceptionHandler(ResponseStatusException.class)
    ResponseEntity<ApiError> status(ResponseStatusException e) {
        return unexpected(e);
    }

    @ExceptionHandler(DuplicateKeyException.class)
    @ResponseStatus(HttpStatus.CONFLICT)
    ApiError duplicate() {
        return ApiError.of(409, "数据已存在，请刷新后重试");
    }

    @ExceptionHandler({
        MethodArgumentNotValidException.class,
        HttpMessageNotReadableException.class,
        MethodArgumentTypeMismatchException.class
    })
    @ResponseStatus(HttpStatus.BAD_REQUEST)
    ApiError invalid() {
        return ApiError.of(400, "输入格式或长度不符合要求，请检查后重试");
    }

    @ExceptionHandler({
        org.springframework.web.bind.MissingServletRequestParameterException.class,
        org.springframework.web.multipart.support.MissingServletRequestPartException.class,
        org.springframework.web.HttpRequestMethodNotSupportedException.class,
        org.springframework.web.HttpMediaTypeNotSupportedException.class
    })
    ResponseEntity<ApiError> protocol(org.springframework.web.ErrorResponse error) {
        int status = error.getStatusCode().value();
        String message =
                switch (status) {
                    case 405 -> "请求方法不支持";
                    case 415 -> "请求内容类型不支持";
                    default -> "缺少必要的请求参数或文件";
                };
        return ResponseEntity.status(status)
                .headers(error.getHeaders())
                .body(ApiError.of(status, message));
    }

    @ExceptionHandler(RuntimeException.class)
    ResponseEntity<ApiError> unexpected(RuntimeException e) {
        var policy = FailurePolicy.classify(e);
        if (policy.status() >= 500)
            log.error(
                    "request failed type={} location={}",
                    e.getClass().getSimpleName(),
                    FailurePolicy.location(e));
        return ResponseEntity.status(policy.status())
                .contentType(MediaType.APPLICATION_JSON)
                .body(
                        new ApiError(
                                policy.code(),
                                policy.message(),
                                dev.studyforge.ops.TraceScope.id()));
    }
}
