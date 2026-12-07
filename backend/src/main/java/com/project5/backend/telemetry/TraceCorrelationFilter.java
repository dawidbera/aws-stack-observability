package com.project5.backend.telemetry;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

/**
 * Servlet filter that correlates incoming requests with {@code X-Amzn-Trace-Id} headers,
 * binds the trace identifier to SLF4J MDC, and emits structured HTTP access logs.
 */
@Component
public class TraceCorrelationFilter extends OncePerRequestFilter {

    private static final Logger log = LoggerFactory.getLogger(TraceCorrelationFilter.class);

    @Override
    protected void doFilterInternal(
            HttpServletRequest request, HttpServletResponse response, FilterChain filterChain)
            throws ServletException, IOException {
        String traceHeader = TraceContext.resolveOrGenerate(request.getHeader(TraceContext.TRACE_HEADER));
        long startNanos = System.nanoTime();

        MDC.put(TraceContext.MDC_TRACE_ID, traceHeader);
        response.setHeader(TraceContext.TRACE_HEADER, traceHeader);
        try {
            filterChain.doFilter(request, response);
        } finally {
            long durationMs = (System.nanoTime() - startNanos) / 1_000_000L;
            log.info(
                    "http_request method={} path={} status={} durationMs={} traceId={}",
                    request.getMethod(),
                    request.getRequestURI(),
                    response.getStatus(),
                    durationMs,
                    traceHeader);
            MDC.remove(TraceContext.MDC_TRACE_ID);
        }
    }
}
