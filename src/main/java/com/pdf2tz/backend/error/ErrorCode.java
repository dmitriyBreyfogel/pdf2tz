package com.pdf2tz.backend.error;

import org.springframework.http.HttpStatus;

/**
 * Коды системных ошибок программы.
 *
 * <p>Используются при выбросах {@link AppException}
 */
public enum ErrorCode {
    /* Codes */
    FILE_READ_ERROR(HttpStatus.BAD_REQUEST),
    PDF_PARSE_ERROR(HttpStatus.BAD_REQUEST),
    FILE_EMPTY(HttpStatus.BAD_REQUEST),
    INVALID_UPLOAD_REQUEST(HttpStatus.BAD_REQUEST),
    FILE_TOO_LARGE(HttpStatus.CONTENT_TOO_LARGE),
    UNSUPPORTED_FILE_TYPE(HttpStatus.BAD_REQUEST),
    MAINTENANCE_EVIDENCE_NOT_FOUND(HttpStatus.UNPROCESSABLE_CONTENT),
    UNSUPPORTED_LLM_MODEL(HttpStatus.BAD_REQUEST),
    LLM_NOT_CONFIGURED(HttpStatus.SERVICE_UNAVAILABLE),
    LLM_REQUEST_FAILED(HttpStatus.BAD_GATEWAY),
    LLM_INVALID_RESPONSE(HttpStatus.BAD_GATEWAY);

    private final HttpStatus httpStatus;

    ErrorCode(HttpStatus httpStatus) {
        this.httpStatus = httpStatus;
    }

    public HttpStatus httpStatus() {
        return httpStatus;
    }
}
