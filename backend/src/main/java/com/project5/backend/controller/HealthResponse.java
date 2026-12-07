package com.project5.backend.controller;

/**
 * Service health payload returned by {@code GET /api/health}.
 *
 * @param status Health status indicator ({@code UP}).
 * @param service Configured service dimension name.
 * @param environment Configured environment dimension name.
 * @param bucket Target S3 ingest bucket.
 * @param namespace Configured CloudWatch custom namespace.
 * @param traceId Correlated {@code X-Amzn-Trace-Id} value.
 */
public record HealthResponse(
        String status,
        String service,
        String environment,
        String bucket,
        String namespace,
        String traceId) {}
