package com.project5.backend.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;

import com.project5.backend.config.AwsProperties;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import software.amazon.awssdk.services.cloudwatch.CloudWatchClient;
import software.amazon.awssdk.services.cloudwatch.model.Dimension;
import software.amazon.awssdk.services.cloudwatch.model.MetricDatum;
import software.amazon.awssdk.services.cloudwatch.model.PutMetricDataRequest;
import software.amazon.awssdk.services.cloudwatch.model.StandardUnit;

@ExtendWith(MockitoExtension.class)
class CloudWatchMetricsServiceTest {

    @Mock private CloudWatchClient cloudWatchClient;

    private AwsProperties properties;
    private SimpleMeterRegistry meterRegistry;
    private AtomicReference<Instant> currentInstant;
    private CloudWatchMetricsService metricsService;

    @BeforeEach
    void setUp() {
        properties =
                new AwsProperties(
                        "http://localhost:4566",
                        "us-east-1",
                        "test",
                        "test",
                        "project5-documents-ingest",
                        "Project5/Application",
                        "project5-backend",
                        "production",
                        false);
        meterRegistry = new SimpleMeterRegistry();
        currentInstant = new AtomicReference<>(Instant.parse("2026-12-07T22:00:00Z"));
        Clock mutableClock =
                new Clock() {
                    @Override
                    public ZoneOffset getZone() {
                        return ZoneOffset.UTC;
                    }

                    @Override
                    public Clock withZone(java.time.ZoneId zone) {
                        return this;
                    }

                    @Override
                    public Instant instant() {
                        return currentInstant.get();
                    }
                };
        metricsService =
                new CloudWatchMetricsService(cloudWatchClient, properties, meterRegistry, mutableClock);
    }

    @Test
    void recordDocumentUploadEmitsNamespaceDimensionsUnitsAndRollingThroughput() {
        int firstThroughput = metricsService.recordDocumentUpload();
        currentInstant.set(Instant.parse("2026-12-07T22:00:20Z"));
        int secondThroughput = metricsService.recordDocumentUpload();
        // Advance past 60s so first upload ages out of trailing 1-minute window
        currentInstant.set(Instant.parse("2026-12-07T22:01:05Z"));
        int thirdThroughput = metricsService.recordDocumentUpload();

        assertThat(firstThroughput).isEqualTo(1);
        assertThat(secondThroughput).isEqualTo(2);
        assertThat(thirdThroughput).isEqualTo(2);

        ArgumentCaptor<PutMetricDataRequest> captor =
                ArgumentCaptor.forClass(PutMetricDataRequest.class);
        verify(cloudWatchClient, times(3)).putMetricData(captor.capture());

        PutMetricDataRequest secondRequest = captor.getAllValues().get(1);
        assertThat(secondRequest.namespace()).isEqualTo("Project5/Application");
        assertThat(secondRequest.metricData()).hasSize(2);

        MetricDatum uploadDatum = secondRequest.metricData().get(0);
        assertThat(uploadDatum.metricName()).isEqualTo("document.upload.count");
        assertThat(uploadDatum.value()).isEqualTo(1.0);
        assertThat(uploadDatum.unit()).isEqualTo(StandardUnit.COUNT);
        assertThat(uploadDatum.dimensions())
                .containsExactlyInAnyOrder(
                        Dimension.builder().name("Service").value("project5-backend").build(),
                        Dimension.builder().name("Environment").value("production").build());

        MetricDatum throughputDatum = secondRequest.metricData().get(1);
        assertThat(throughputDatum.metricName()).isEqualTo("files.processed.per_minute");
        assertThat(throughputDatum.value()).isEqualTo(2.0);
        assertThat(throughputDatum.unit()).isEqualTo(StandardUnit.COUNT);

        assertThat(meterRegistry.get("document.upload.count").counter().count()).isEqualTo(3.0);
        assertThat(meterRegistry.get("files.processed.per_minute").gauge().value()).isEqualTo(2.0);
    }

    @Test
    void recordServerErrorEmits5xxMetricWithExpectedDimensions() {
        metricsService.recordServerError();

        ArgumentCaptor<PutMetricDataRequest> captor =
                ArgumentCaptor.forClass(PutMetricDataRequest.class);
        verify(cloudWatchClient).putMetricData(captor.capture());

        PutMetricDataRequest request = captor.getValue();
        assertThat(request.namespace()).isEqualTo("Project5/Application");
        assertThat(request.metricData()).hasSize(1);

        MetricDatum datum = request.metricData().get(0);
        assertThat(datum.metricName()).isEqualTo("5XXError");
        assertThat(datum.value()).isEqualTo(1.0);
        assertThat(datum.unit()).isEqualTo(StandardUnit.COUNT);
        assertThat(datum.dimensions())
                .containsExactlyInAnyOrder(
                        Dimension.builder().name("Service").value("project5-backend").build(),
                        Dimension.builder().name("Environment").value("production").build());
        assertThat(meterRegistry.get("5XXError").counter().count()).isEqualTo(1.0);
    }
}
