package cn.edu.idle.common;

import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataAccessException;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.core.AuthenticationException;
import org.springframework.transaction.TransactionException;
import org.springframework.web.ErrorResponse;
import org.springframework.web.bind.MissingRequestHeaderException;
import org.springframework.web.bind.MissingServletRequestParameterException;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;

@RestControllerAdvice
public class ApiExceptionHandler {
    private static final Logger LOG = LoggerFactory.getLogger(ApiExceptionHandler.class);

    @ExceptionHandler(ApiException.class)
    ResponseEntity<?> business(ApiException error) {
        return ResponseEntity.status(error.status()).body(Map.of("code", error.code(), "message", error.getMessage()));
    }

    @ExceptionHandler({MissingRequestHeaderException.class, MissingServletRequestParameterException.class, MethodArgumentTypeMismatchException.class})
    ResponseEntity<?> badRequest(Exception error) {
        return ResponseEntity.badRequest().body(Map.of("code", "INVALID_REQUEST", "message", "请检查请求头和参数"));
    }

    @ExceptionHandler(HttpMessageNotReadableException.class)
    ResponseEntity<?> invalidJson() {
        return ResponseEntity.badRequest().body(Map.of("code", "INVALID_JSON", "message", "请求 JSON 的格式或字段类型有误"));
    }

    @ExceptionHandler({DataAccessException.class, TransactionException.class})
    ResponseEntity<?> dbUnavailable(Exception error) {
        LOG.warn("requestId={} event=db_unavailable type={}", RequestTraceFilter.requestId(), error.getClass().getSimpleName());
        return ResponseEntity.status(503).body(Map.of("code", "DB_UNAVAILABLE", "message", "数据库服务暂时不可用，请稍后重试"));
    }

    @ExceptionHandler(Exception.class)
    ResponseEntity<?> unexpected(Exception error) {
        if (error instanceof AccessDeniedException || error instanceof AuthenticationException) {
            throw (RuntimeException) error;
        }
        if (error instanceof ErrorResponse response) {
            var status = response.getStatusCode();
            var code = status instanceof HttpStatus httpStatus ? httpStatus.name() : "HTTP_" + status.value();
            return ResponseEntity.status(status).headers(response.getHeaders())
                .body(Map.of("code", code, "message", "请求无法处理，请检查方法、路径或格式"));
        }
        LOG.error("requestId={} event=unhandled_exception type={}", RequestTraceFilter.requestId(), error.getClass().getSimpleName());
        return ResponseEntity.status(500).body(Map.of("code", "INTERNAL_ERROR", "message", "服务内部异常，请稍后重试"));
    }
}
