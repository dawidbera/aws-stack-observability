package com.project5.backend.telemetry;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.project5.backend.config.AwsProperties;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/**
 * Publishes best-effort AWS X-Ray trace segments to the LocalStack/Moto gateway
 * ({@code POST /TraceSegments}) so document ingestion flows remain traceable end-to-end.
 */
@Component
public class XRaySegmentPublisher {

    private static final Logger log = LoggerFactory.getLogger(XRaySegmentPublisher.class);

    private final AwsProperties properties;
    private final HttpClient httpClient;
    private final ObjectMapper objectMapper;

    public XRaySegmentPublisher(
            AwsProperties properties, HttpClient httpClient, ObjectMapper objectMapper) {
        this.properties = properties;
        this.httpClient = httpClient;
        this.objectMapper = objectMapper;
    }

    /**
     * Emits an X-Ray segment covering S3 upload and CloudWatch metric emission.
     * Failures are logged and never break the primary request path.
     *
     * @param traceHeader Correlated {@code X-Amzn-Trace-Id} header value.
     * @param operation Logical operation name recorded in the segment.
     * @param startTime Segment start timestamp.
     * @param endTime Segment end timestamp.
     * @param s3Key Uploaded S3 object key.
     * @param error Whether the operation failed with an error.
     */
    public void publishSegment(
            String traceHeader,
            String operation,
            Instant startTime,
            Instant endTime,
            String s3Key,
            boolean error) {
        if (!properties.xrayEnabled()) {
            return;
        }
        String traceId =
                TraceContext.extractRootId(traceHeader)
                        .orElseGet(() -> "1-" + String.format("%08x", startTime.getEpochSecond()) + "-" + TraceContext.randomHex(24));

        Map<String, Object> segment = new LinkedHashMap<>();
        segment.put("name", properties.serviceName());
        segment.put("id", TraceContext.randomHex(16));
        segment.put("trace_id", traceId);
        segment.put("start_time", toEpochSeconds(startTime));
        segment.put("end_time", toEpochSeconds(endTime));
        if (error) {
            segment.put("error", true);
        }
        TraceContext.extractParentId(traceHeader).ifPresent(parent -> segment.put("parent_id", parent));
        segment.put(
                "annotations",
                Map.of(
                        "operation", operation,
                        "bucket", properties.s3Bucket(),
                        "environment", properties.environment()));
        segment.put("metadata", Map.of("s3_key", s3Key));

        try {
            String segmentJson = objectMapper.writeValueAsString(segment);
            String payload =
                    objectMapper.writeValueAsString(
                            Map.of("TraceSegmentDocuments", List.of(segmentJson)));
            URI uri = URI.create(stripTrailingSlash(properties.endpoint()) + "/TraceSegments");
            String authHeader =
                    "AWS4-HMAC-SHA256 Credential="
                            + properties.accessKey()
                            + "/20261207/"
                            + properties.region()
                            + "/xray/aws4_request";
            HttpRequest request =
                    HttpRequest.newBuilder(uri)
                            .timeout(Duration.ofSeconds(2))
                            .header("Content-Type", "application/json")
                            .header("Authorization", authHeader)
                            .POST(HttpRequest.BodyPublishers.ofString(payload))
                            .build();
            HttpResponse<String> response =
                    httpClient.send(request, HttpResponse.BodyHandlers.ofString());
            if (response.statusCode() >= 400) {
                log.warn(
                        "xray_segment_rejected status={} traceId={} body={}",
                        response.statusCode(),
                        traceId,
                        response.body());
            } else {
                log.debug("xray_segment_published traceId={} key={}", traceId, s3Key);
            }
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            log.warn("xray_segment_interrupted traceId={}", traceId, ex);
        } catch (RuntimeException | IOException ex) {
            log.warn("xray_segment_failed traceId={} reason={}", traceId, ex.getMessage());
        }
    }

    private double toEpochSeconds(Instant instant) {
        return instant.toEpochMilli() / 1000.0;
    }

    private String stripTrailingSlash(String endpoint) {
        return endpoint.endsWith("/") ? endpoint.substring(0, endpoint.length() - 1) : endpoint;
    }
}
