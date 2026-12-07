package com.project5.backend.service;

import com.project5.backend.config.AwsProperties;
import com.project5.backend.telemetry.TraceContext;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import java.time.Clock;
import java.time.Instant;
import java.util.Deque;
import java.util.List;
import java.util.concurrent.ConcurrentLinkedDeque;
import java.util.concurrent.atomic.AtomicInteger;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import software.amazon.awssdk.services.cloudwatch.CloudWatchClient;
import software.amazon.awssdk.services.cloudwatch.model.Dimension;
import software.amazon.awssdk.services.cloudwatch.model.MetricDatum;
import software.amazon.awssdk.services.cloudwatch.model.PutMetricDataRequest;
import software.amazon.awssdk.services.cloudwatch.model.StandardUnit;

/**
 * Emits custom business and error metrics to both Micrometer and AWS CloudWatch.
 */
@Service
public class CloudWatchMetricsService {

    public static final String METRIC_UPLOAD_COUNT = "document.upload.count";
    public static final String METRIC_FILES_PER_MINUTE = "files.processed.per_minute";
    public static final String METRIC_5XX_ERROR = "5XXError";

    private static final Logger log = LoggerFactory.getLogger(CloudWatchMetricsService.class);
    private static final long WINDOW_SECONDS = 60L;

    private final CloudWatchClient cloudWatchClient;
    private final AwsProperties properties;
    private final Clock clock;
    private final Deque<Instant> recentUploads = new ConcurrentLinkedDeque<>();
    private final AtomicInteger currentFilesPerMinute = new AtomicInteger(0);
    private final Counter uploadCounter;
    private final Counter errorCounter;

    public CloudWatchMetricsService(
            CloudWatchClient cloudWatchClient,
            AwsProperties properties,
            MeterRegistry meterRegistry,
            Clock clock) {
        this.cloudWatchClient = cloudWatchClient;
        this.properties = properties;
        this.clock = clock;
        this.uploadCounter =
                Counter.builder(METRIC_UPLOAD_COUNT)
                        .description("Total documents uploaded to S3")
                        .tag("service", properties.serviceName())
                        .tag("environment", properties.environment())
                        .register(meterRegistry);
        this.errorCounter =
                Counter.builder(METRIC_5XX_ERROR)
                        .description("Total 5xx backend errors")
                        .tag("service", properties.serviceName())
                        .tag("environment", properties.environment())
                        .register(meterRegistry);
        Gauge.builder(METRIC_FILES_PER_MINUTE, currentFilesPerMinute, AtomicInteger::doubleValue)
                .description("Documents processed within the trailing 60-second window")
                .tag("service", properties.serviceName())
                .tag("environment", properties.environment())
                .register(meterRegistry);
    }

    /**
     * Records a successful document upload in Micrometer and pushes {@code document.upload.count}
     * and {@code files.processed.per_minute} data points to CloudWatch.
     *
     * @return Current trailing 1-minute throughput count.
     */
    public int recordDocumentUpload() {
        Instant now = clock.instant();
        int filesPerMinute = recordUploadInWindow(now);
        uploadCounter.increment();

        List<Dimension> dimensions = standardDimensions();
        MetricDatum uploadDatum =
                MetricDatum.builder()
                        .metricName(METRIC_UPLOAD_COUNT)
                        .dimensions(dimensions)
                        .timestamp(now)
                        .value(1.0)
                        .unit(StandardUnit.COUNT)
                        .build();
        MetricDatum throughputDatum =
                MetricDatum.builder()
                        .metricName(METRIC_FILES_PER_MINUTE)
                        .dimensions(dimensions)
                        .timestamp(now)
                        .value((double) filesPerMinute)
                        .unit(StandardUnit.COUNT)
                        .build();

        PutMetricDataRequest request =
                PutMetricDataRequest.builder()
                        .namespace(properties.cloudwatchNamespace())
                        .metricData(uploadDatum, throughputDatum)
                        .build();

        cloudWatchClient.putMetricData(request);
        log.info(
                "cloudwatch_metrics_emitted namespace={} uploadCount=1 filesPerMinute={} traceId={}",
                properties.cloudwatchNamespace(),
                filesPerMinute,
                TraceContext.currentTraceId());
        return filesPerMinute;
    }

    /**
     * Emits a {@code 5XXError} metric data point to CloudWatch and increments the Micrometer error
     * counter without throwing if CloudWatch itself is unavailable.
     */
    public void recordServerError() {
        errorCounter.increment();
        Instant now = clock.instant();
        MetricDatum errorDatum =
                MetricDatum.builder()
                        .metricName(METRIC_5XX_ERROR)
                        .dimensions(standardDimensions())
                        .timestamp(now)
                        .value(1.0)
                        .unit(StandardUnit.COUNT)
                        .build();
        try {
            cloudWatchClient.putMetricData(
                    PutMetricDataRequest.builder()
                            .namespace(properties.cloudwatchNamespace())
                            .metricData(errorDatum)
                            .build());
            log.warn(
                    "cloudwatch_5xx_metric_emitted namespace={} traceId={}",
                    properties.cloudwatchNamespace(),
                    TraceContext.currentTraceId());
        } catch (RuntimeException ex) {
            log.error(
                    "cloudwatch_5xx_metric_failed namespace={} traceId={} reason={}",
                    properties.cloudwatchNamespace(),
                    TraceContext.currentTraceId(),
                    ex.getMessage());
        }
    }

    private synchronized int recordUploadInWindow(Instant now) {
        Instant cutoff = now.minusSeconds(WINDOW_SECONDS);
        while (true) {
            Instant oldest = recentUploads.peekFirst();
            if (oldest == null || !oldest.isBefore(cutoff)) {
                break;
            }
            recentUploads.pollFirst();
        }
        recentUploads.addLast(now);
        int count = recentUploads.size();
        currentFilesPerMinute.set(count);
        return count;
    }

    private List<Dimension> standardDimensions() {
        return List.of(
                Dimension.builder().name("Service").value(properties.serviceName()).build(),
                Dimension.builder().name("Environment").value(properties.environment()).build());
    }
}
