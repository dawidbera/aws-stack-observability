package com.project5.backend.config;

import java.net.URI;
import java.net.http.HttpClient;
import java.time.Clock;
import java.time.Duration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import software.amazon.awssdk.auth.credentials.AwsBasicCredentials;
import software.amazon.awssdk.auth.credentials.StaticCredentialsProvider;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.services.cloudwatch.CloudWatchClient;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.S3Configuration;

/** Configures AWS SDK v2 clients and shared time/HTTP primitives for LocalStack. */
@Configuration
public class AwsClientConfig {

    /**
     * Builds an S3 client configured with path-style addressing for LocalStack compatibility.
     *
     * @param props AWS endpoint and credential properties.
     * @return Configured {@link S3Client}.
     */
    @Bean
    public S3Client s3Client(AwsProperties props) {
        return S3Client.builder()
                .endpointOverride(URI.create(props.endpoint()))
                .region(Region.of(props.region()))
                .credentialsProvider(credentialsProvider(props))
                .serviceConfiguration(S3Configuration.builder().pathStyleAccessEnabled(true).build())
                .build();
    }

    /**
     * Builds a CloudWatch client targeting the unified LocalStack/Moto gateway.
     *
     * @param props AWS endpoint and credential properties.
     * @return Configured {@link CloudWatchClient}.
     */
    @Bean
    public CloudWatchClient cloudWatchClient(AwsProperties props) {
        return CloudWatchClient.builder()
                .endpointOverride(URI.create(props.endpoint()))
                .region(Region.of(props.region()))
                .credentialsProvider(credentialsProvider(props))
                .build();
    }

    /** Shared UTC clock for metric timestamps and rolling throughput windows. */
    @Bean
    public Clock utcClock() {
        return Clock.systemUTC();
    }

    /** Lightweight HTTP client used for best-effort X-Ray trace segment delivery. */
    @Bean
    public HttpClient telemetryHttpClient() {
        return HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(2)).build();
    }

    private StaticCredentialsProvider credentialsProvider(AwsProperties props) {
        return StaticCredentialsProvider.create(
                AwsBasicCredentials.create(props.accessKey(), props.secretKey()));
    }
}
