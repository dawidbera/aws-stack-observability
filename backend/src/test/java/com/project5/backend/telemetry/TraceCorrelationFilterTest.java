package com.project5.backend.telemetry;

import static org.assertj.core.api.Assertions.assertThat;

import jakarta.servlet.FilterChain;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.slf4j.MDC;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

class TraceCorrelationFilterTest {

    private final TraceCorrelationFilter filter = new TraceCorrelationFilter();

    @AfterEach
    void tearDown() {
        MDC.clear();
    }

    @Test
    void propagatesIncomingTraceHeaderAndClearsMdcAfterRequest() throws Exception {
        String incoming =
                "Root=1-6935f100-1234567890abcdef12345678;Parent=abcdef0123456789;Sampled=1";
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/api/health");
        request.addHeader(TraceContext.TRACE_HEADER, incoming);
        MockHttpServletResponse response = new MockHttpServletResponse();

        StringBuilder observedMdc = new StringBuilder();
        FilterChain chain =
                (req, res) -> observedMdc.append(MDC.get(TraceContext.MDC_TRACE_ID));

        filter.doFilter(request, response, chain);

        assertThat(observedMdc.toString()).isEqualTo(incoming);
        assertThat(response.getHeader(TraceContext.TRACE_HEADER)).isEqualTo(incoming);
        assertThat(MDC.get(TraceContext.MDC_TRACE_ID)).isNull();
    }

    @Test
    void generatesValidXRayTraceHeaderWhenAbsent() throws Exception {
        MockHttpServletRequest request = new MockHttpServletRequest("POST", "/api/documents");
        MockHttpServletResponse response = new MockHttpServletResponse();

        filter.doFilter(request, response, (req, res) -> {});

        String generated = response.getHeader(TraceContext.TRACE_HEADER);
        assertThat(generated).matches("Root=1-[0-9a-f]{8}-[0-9a-f]{24};Parent=[0-9a-f]{16};Sampled=1");
        assertThat(MDC.get(TraceContext.MDC_TRACE_ID)).isNull();
    }
}
