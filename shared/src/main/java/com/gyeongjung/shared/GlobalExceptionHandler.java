package com.gyeongjung.shared;

import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.context.request.WebRequest;
import org.springframework.web.servlet.mvc.method.annotation.ResponseEntityExceptionHandler;

@Slf4j
@RestControllerAdvice
@ConditionalOnWebApplication(type = ConditionalOnWebApplication.Type.SERVLET)
class GlobalExceptionHandler extends ResponseEntityExceptionHandler {

    @ExceptionHandler(BusinessException.class)
    ResponseEntity<ProblemDetail> handleBusiness(BusinessException e) {
        ErrorCode errorCode = e.getErrorCode();
        ProblemDetail problem =
                ProblemDetail.forStatusAndDetail(errorCode.status(), e.getMessage());
        problem.setProperty("code", errorCode.code());
        return notCached(problem);
    }

    @ExceptionHandler(Exception.class)
    ResponseEntity<ProblemDetail> handleUnexpected(Exception e) {
        log.error("Unhandled exception", e);
        ProblemDetail problem =
                ProblemDetail.forStatusAndDetail(
                        HttpStatus.INTERNAL_SERVER_ERROR, "Internal server error");
        problem.setProperty("code", CommonErrorCode.INTERNAL_ERROR.code());
        return notCached(problem);
    }

    // 캐시 지시가 없으면 CDN이 404 같은 오류를 제 기본값만큼 담아 둘 수 있다.
    private static ResponseEntity<ProblemDetail> notCached(ProblemDetail problem) {
        return ResponseEntity.status(problem.getStatus())
                .cacheControl(CacheControl.noStore())
                .body(problem);
    }

    // 프레임워크가 만드는 오류(405, 잘못된 본문, 없는 경로 등)도 같은 code 필드를 갖게 해서
    // 클라이언트가 모든 오류 응답을 한 가지 방식으로 처리하게 한다.
    @Override
    protected ResponseEntity<Object> handleExceptionInternal(
            Exception ex,
            Object body,
            HttpHeaders headers,
            HttpStatusCode statusCode,
            WebRequest request) {
        // 넘어온 헤더는 읽기 전용일 수 있어서 옮겨 담는다.
        HttpHeaders notCached = new HttpHeaders();
        notCached.addAll(headers);
        notCached.setCacheControl(CacheControl.noStore());
        ResponseEntity<Object> response =
                super.handleExceptionInternal(ex, body, notCached, statusCode, request);
        if (response != null && response.getBody() instanceof ProblemDetail problem) {
            problem.setProperty("code", codeOf(statusCode));
        }
        return response;
    }

    private static String codeOf(HttpStatusCode status) {
        if (status.is5xxServerError()) {
            return CommonErrorCode.INTERNAL_ERROR.code();
        }
        if (status.isSameCodeAs(HttpStatus.BAD_REQUEST)) {
            return CommonErrorCode.INVALID_REQUEST.code();
        }
        if (status.isSameCodeAs(HttpStatus.NOT_FOUND)) {
            return CommonErrorCode.NOT_FOUND.code();
        }
        HttpStatus resolved = HttpStatus.resolve(status.value());
        return resolved == null ? CommonErrorCode.INVALID_REQUEST.code() : resolved.name();
    }
}
