package com.project5.backend.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * Strongly typed AWS and observability settings targeting LocalStack/Moto endpoints.
 *
 * @param endpoint Unified LocalStack/Moto HTTP endpoint URL.
 * @param region Target AWS region.
 * @param accessKey Static AWS access key ID.
 * @param secretKey Static AWS secret access key.
 * @param s3Bucket S3 bucket name for uploaded documents.
 * @param cloudwatchNamespace Custom CloudWatch namespace for application metrics.
 * @param serviceName Service dimension value matching CloudWatch dashboard/alarms.
 * @param environment Environment dimension value matching CloudWatch dashboard/alarms.
 * @param xrayEnabled Whether to emit best-effort X-Ray trace segments.
 */
@ConfigurationProperties(prefix = "app.aws")
public record AwsProperties(
        String endpoint,
        String region,
        String accessKey,
        String secretKey,
        String s3Bucket,
        String cloudwatchNamespace,
        String serviceName,
        String environment,
        boolean xrayEnabled) {}
