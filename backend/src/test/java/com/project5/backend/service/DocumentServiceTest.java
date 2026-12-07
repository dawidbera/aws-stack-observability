package com.project5.backend.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;

import com.project5.backend.config.AwsProperties;
import com.project5.backend.controller.DocumentUploadResponse;
import com.project5.backend.telemetry.TraceContext;
import com.project5.backend.telemetry.XRaySegmentPublisher;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.slf4j.MDC;
import software.amazon.awssdk.core.exception.SdkClientException;
import software.amazon.awssdk.core.sync.RequestBody;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.model.PutObjectRequest;
import software.amazon.awssdk.services.s3.model.PutObjectResponse;

@ExtendWith(MockitoExtension.class)
class DocumentServiceTest {

    @Mock private S3Client s3Client;
    @Mock private CloudWatchMetricsService metricsService;
    @Mock private XRaySegmentPublisher xRaySegmentPublisher;

    private DocumentService documentService;
    private String traceId;

    @BeforeEach
    void setUp() {
        AwsProperties properties =
                new AwsProperties(
                        "http://localhost:4566",
                        "us-east-1",
                        "test",
                        "test",
                        "project5-documents-ingest",
                        "Project5/Application",
                        "project5-backend",
                        "production",
                        true);
        Clock fixedClock = Clock.fixed(Instant.parse("2026-12-07T22:05:00Z"), ZoneOffset.UTC);
        documentService =
                new DocumentService(
                        s3Client, metricsService, xRaySegmentPublisher, properties, fixedClock);
        traceId = "Root=1-6935f100-abcdef0123456789abcdef01;Parent=0123456789abcdef;Sampled=1";
        MDC.put(TraceContext.MDC_TRACE_ID, traceId);
    }

    @AfterEach
    void tearDown() {
        MDC.clear();
    }

    @Test
    void uploadDocumentStoresPayloadInS3EmitsMetricsAndPublishesTraceSegment() {
        when(s3Client.putObject(any(PutObjectRequest.class), any(RequestBody.class)))
                .thenReturn(PutObjectResponse.builder().eTag("etag-1").build());
        when(metricsService.recordDocumentUpload()).thenReturn(4);

        byte[] payload = "sample document content".getBytes(StandardCharsets.UTF_8);
        DocumentUploadResponse response =
                documentService.uploadDocument("invoice 2026.txt", payload, "text/plain");

        ArgumentCaptor<PutObjectRequest> requestCaptor =
                ArgumentCaptor.forClass(PutObjectRequest.class);
        ArgumentCaptor<RequestBody> bodyCaptor = ArgumentCaptor.forClass(RequestBody.class);
        verify(s3Client).putObject(requestCaptor.capture(), bodyCaptor.capture());

        PutObjectRequest s3Request = requestCaptor.getValue();
        assertThat(s3Request.bucket()).isEqualTo("project5-documents-ingest");
        assertThat(s3Request.key()).startsWith("documents/").endsWith("-invoice_2026.txt");
        assertThat(s3Request.contentType()).isEqualTo("text/plain");
        assertThat(s3Request.metadata()).containsEntry("trace-id", traceId);
        assertThat(bodyCaptor.getValue().optionalContentLength()).hasValue((long) payload.length);

        verify(metricsService).recordDocumentUpload();
        verify(xRaySegmentPublisher)
                .publishSegment(
                        eq(traceId),
                        eq("uploadDocument"),
                        any(Instant.class),
                        any(Instant.class),
                        eq(s3Request.key()),
                        eq(false));

        assertThat(response.bucket()).isEqualTo("project5-documents-ingest");
        assertThat(response.key()).isEqualTo(s3Request.key());
        assertThat(response.sizeBytes()).isEqualTo(payload.length);
        assertThat(response.traceId()).isEqualTo(traceId);
        assertThat(response.filesPerMinute()).isEqualTo(4);
    }

    @Test
    void uploadDocumentRecords5xxMetricAndErrorSegmentWhenS3Fails() {
        when(s3Client.putObject(any(PutObjectRequest.class), any(RequestBody.class)))
                .thenThrow(SdkClientException.create("S3 unavailable"));

        byte[] payload = "boom".getBytes(StandardCharsets.UTF_8);
        assertThatThrownBy(() -> documentService.uploadDocument("fail.txt", payload, "text/plain"))
                .isInstanceOf(SdkClientException.class);

        verify(metricsService).recordServerError();
        verifyNoMoreInteractions(metricsService);
        verify(xRaySegmentPublisher)
                .publishSegment(
                        eq(traceId),
                        eq("uploadDocument"),
                        any(Instant.class),
                        any(Instant.class),
                        anyString(),
                        eq(true));
        verify(xRaySegmentPublisher)
                .publishSegment(
                        anyString(),
                        anyString(),
                        any(Instant.class),
                        any(Instant.class),
                        anyString(),
                        anyBoolean());
    }
}
