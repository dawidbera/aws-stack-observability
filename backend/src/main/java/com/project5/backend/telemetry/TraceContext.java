package com.project5.backend.telemetry;

import java.security.SecureRandom;
import java.time.Instant;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.slf4j.MDC;

/**
 * Helper for generating, parsing, and binding AWS X-Ray trace headers ({@code X-Amzn-Trace-Id}).
 */
public final class TraceContext {

    public static final String TRACE_HEADER = "X-Amzn-Trace-Id";
    public static final String MDC_TRACE_ID = "traceId";

    private static final Pattern ROOT_PATTERN = Pattern.compile("Root=(1-[0-9a-fA-F]{8}-[0-9a-fA-F]{24})");
    private static final Pattern PARENT_PATTERN = Pattern.compile("Parent=([0-9a-fA-F]{16})");
    private static final SecureRandom RANDOM = new SecureRandom();

    private TraceContext() {}

    /**
     * Returns a sanitized incoming trace header or generates a new X-Ray trace header.
     *
     * @param incomingHeader Raw {@code X-Amzn-Trace-Id} request header, possibly null/blank.
     * @return Valid {@code X-Amzn-Trace-Id} header value.
     */
    public static String resolveOrGenerate(String incomingHeader) {
        if (incomingHeader != null && !incomingHeader.isBlank()) {
            String trimmed = incomingHeader.trim();
            if (ROOT_PATTERN.matcher(trimmed).find()) {
                return trimmed;
            }
        }
        return generateTraceHeader(Instant.now());
    }

    /**
     * Generates an AWS X-Ray compatible trace header for the given instant.
     *
     * @param now Timestamp encoded into the trace root prefix.
     * @return Formatted header {@code Root=1-<epochHex>-<24hex>;Parent=<16hex>;Sampled=1}.
     */
    public static String generateTraceHeader(Instant now) {
        String epochHex = String.format("%08x", now.getEpochSecond());
        String traceSuffix = randomHex(24);
        String parentId = randomHex(16);
        return "Root=1-" + epochHex + "-" + traceSuffix + ";Parent=" + parentId + ";Sampled=1";
    }

    /** Extracts the {@code Root=...} trace ID from an {@code X-Amzn-Trace-Id} header. */
    public static Optional<String> extractRootId(String traceHeader) {
        if (traceHeader == null) {
            return Optional.empty();
        }
        Matcher matcher = ROOT_PATTERN.matcher(traceHeader);
        return matcher.find() ? Optional.of(matcher.group(1)) : Optional.empty();
    }

    /** Extracts the {@code Parent=...} segment ID from an {@code X-Amzn-Trace-Id} header. */
    public static Optional<String> extractParentId(String traceHeader) {
        if (traceHeader == null) {
            return Optional.empty();
        }
        Matcher matcher = PARENT_PATTERN.matcher(traceHeader);
        return matcher.find() ? Optional.of(matcher.group(1)) : Optional.empty();
    }

    /** Returns the active trace header from SLF4J MDC, or {@code unknown} outside a request. */
    public static String currentTraceId() {
        String value = MDC.get(MDC_TRACE_ID);
        return value != null && !value.isBlank() ? value : "unknown";
    }

    /** Generates a lowercase hexadecimal string of the requested character length. */
    public static String randomHex(int length) {
        byte[] bytes = new byte[(length + 1) / 2];
        RANDOM.nextBytes(bytes);
        StringBuilder sb = new StringBuilder(bytes.length * 2);
        for (byte b : bytes) {
            sb.append(String.format("%02x", b));
        }
        return sb.substring(0, length);
    }
}
