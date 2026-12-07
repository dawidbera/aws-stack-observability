package com.project5.backend.controller;

/**
 * Response returned after uploading a document and emitting CloudWatch telemetry.
 *
 * @param bucket Target S3 bucket name.
 * @param key Object key in S3.
 * @param sizeBytes Uploaded payload size in bytes.
 * @param contentType Stored MIME type.
 * @param traceId Correlated {@code X-Amzn-Trace-Id} value.
 * @param filesPerMinute Trailing 1-minute throughput reported to CloudWatch.
 * @param uploadedAt UTC timestamp when processing completed.
 */
public record DocumentUploadResponse(
        String bucket,
        String key,
        long sizeBytes,
        String contentType,
        String traceId,
        int filesPerMinute,
        String uploadedAt) {}
