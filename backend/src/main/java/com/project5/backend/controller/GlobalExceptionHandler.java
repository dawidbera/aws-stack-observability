package com.project5.backend.controller;

import com.project5.backend.telemetry.TraceContext;
import java.util.LinkedHashMap;
import java.util.Map;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.multipart.support.MissingServletRequestPartException;

/** Maps validation and runtime failures to structured JSON error responses with trace IDs. */
@RestControllerAdvice
public class GlobalExceptionHandler {

    /** Returns HTTP 400 when request validation fails. */
    @ExceptionHandler({
        MethodArgumentNotValidException.class,
        IllegalArgumentException.class,
        MissingServletRequestPartException.class
    })
    public ResponseEntity<Map<String, Object>> handleBadRequest(Exception ex) {
        String message =
                ex instanceof MethodArgumentNotValidException manv
                                && manv.getBindingResult().getFieldError() != null
                        ? manv.getBindingResult().getFieldError().getDefaultMessage()
                        : ex.getMessage();
        return errorResponse(HttpStatus.BAD_REQUEST, "BAD_REQUEST", message);
    }

    /** Returns HTTP 500 on unexpected backend or AWS integration failures. */
    @ExceptionHandler(Exception.class)
    public ResponseEntity<Map<String, Object>> handleServerError(Exception ex) {
        return errorResponse(
                HttpStatus.INTERNAL_SERVER_ERROR, "INTERNAL_ERROR", ex.getMessage());
    }

    private ResponseEntity<Map<String, Object>> errorResponse(
            HttpStatus status, String code, String message) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("error", code);
        body.put("message", message != null ? message : status.getReasonPhrase());
        body.put("traceId", TraceContext.currentTraceId());
        return ResponseEntity.status(status).body(body);
    }
}
