package com.project5.backend.controller;

import jakarta.validation.constraints.NotBlank;

/**
 * JSON payload for uploading a document via {@code POST /api/documents}.
 *
 * @param filename Name of the document to store in S3.
 * @param content Document text content.
 * @param contentType Optional MIME type (defaults to {@code text/plain} for JSON uploads).
 */
public record DocumentUploadRequest(
        @NotBlank(message = "filename must not be blank") String filename,
        @NotBlank(message = "content must not be blank") String content,
        String contentType) {}
