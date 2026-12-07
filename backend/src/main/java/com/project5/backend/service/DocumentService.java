package com.project5.backend.service;

import com.project5.backend.config.AwsProperties;
import com.project5.backend.controller.DocumentUploadResponse;
import com.project5.backend.telemetry.TraceContext;
import com.project5.backend.telemetry.XRaySegmentPublisher;
import java.time.Clock;
import java.time.Instant;
import java.util.Map;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import software.amazon.awssdk.core.sync.RequestBody;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.model.PutObjectRequest;

/**
 * Orchestrates document uploads to S3, emits custom CloudWatch metrics, and records trace telemetry.
 */
@Service
public class DocumentService {

    private static final Logger log = LoggerFactory.getLogger(DocumentService.class);

    private final S3Client s3Client;
    private final CloudWatchMetricsService metricsService;
    private final XRaySegmentPublisher xRaySegmentPublisher;
    private final AwsProperties properties;
    private final Clock clock;

    public DocumentService(
            S3Client s3Client,
            CloudWatchMetricsService metricsService,
            XRaySegmentPublisher xRaySegmentPublisher,
            AwsProperties properties,
            Clock clock) {
        this.s3Client = s3Client;
        this.metricsService = metricsService;
        this.xRaySegmentPublisher = xRaySegmentPublisher;
        this.properties = properties;
        this.clock = clock;
    }

    /**
     * Uploads document bytes to the configured S3 ingest bucket, emits custom CloudWatch metrics,
     * and publishes a correlated X-Ray trace segment.
     *
     * @param filename Original document name.
     * @param content Document payload bytes.
     * @param contentType MIME type of the document.
     * @return Summary of the stored document and emitted telemetry.
     */
    public DocumentUploadResponse uploadDocument(
            String filename, byte[] content, String contentType) {
        Instant start = clock.instant();
        String traceId = TraceContext.currentTraceId();
        String safeName = sanitizeFilename(filename);
        String key = "documents/" + UUID.randomUUID() + "-" + safeName;
        String resolvedContentType =
                contentType != null && !contentType.isBlank()
                        ? contentType
                        : "application/octet-stream";

        boolean failed = false;
        try {
            log.info(
                    "s3_upload_start bucket={} key={} sizeBytes={} traceId={}",
                    properties.s3Bucket(),
                    key,
                    content.length,
                    traceId);
            PutObjectRequest putRequest =
                    PutObjectRequest.builder()
                            .bucket(properties.s3Bucket())
                            .key(key)
                            .contentType(resolvedContentType)
                            .metadata(
                                    Map.of(
                                            "trace-id", traceId,
                                            "original-filename", safeName))
                            .build();
            s3Client.putObject(putRequest, RequestBody.fromBytes(content));

            int filesPerMinute = metricsService.recordDocumentUpload();
            return new DocumentUploadResponse(
                    properties.s3Bucket(),
                    key,
                    content.length,
                    resolvedContentType,
                    traceId,
                    filesPerMinute,
                    clock.instant().toString());
        } catch (RuntimeException ex) {
            failed = true;
            metricsService.recordServerError();
            log.error(
                    "document_upload_failed bucket={} key={} traceId={} reason={}",
                    properties.s3Bucket(),
                    key,
                    traceId,
                    ex.getMessage());
            throw ex;
        } finally {
            xRaySegmentPublisher.publishSegment(
                    traceId, "uploadDocument", start, clock.instant(), key, failed);
        }
    }

    private String sanitizeFilename(String filename) {
        String trimmed = filename == null ? "document.bin" : filename.trim();
        String cleaned = trimmed.replaceAll("[^a-zA-Z0-9._-]", "_");
        return cleaned.isBlank() ? "document.bin" : cleaned;
    }
}
