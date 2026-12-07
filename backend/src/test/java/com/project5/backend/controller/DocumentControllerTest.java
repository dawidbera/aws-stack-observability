package com.project5.backend.controller;

import static org.hamcrest.Matchers.matchesPattern;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.project5.backend.config.AwsProperties;
import com.project5.backend.service.DocumentService;
import com.project5.backend.telemetry.TraceContext;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.http.MediaType;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

@WebMvcTest(controllers = DocumentController.class)
@EnableConfigurationProperties(AwsProperties.class)
class DocumentControllerTest {

    @Autowired private MockMvc mockMvc;

    @MockitoBean private DocumentService documentService;

    @Test
    void healthEndpointReturnsConfiguredMetadataAndTraceHeader() throws Exception {
        mockMvc.perform(get("/api/health"))
                .andExpect(status().isOk())
                .andExpect(header().string(TraceContext.TRACE_HEADER, matchesPattern("Root=1-.*")))
                .andExpect(jsonPath("$.status").value("UP"))
                .andExpect(jsonPath("$.service").value("project5-backend"))
                .andExpect(jsonPath("$.bucket").value("project5-documents-ingest"))
                .andExpect(jsonPath("$.namespace").value("Project5/Application"));
    }

    @Test
    void uploadJsonReturnsCreatedWithTelemetrySummary() throws Exception {
        String traceId =
                "Root=1-6935f100-1234567890abcdef12345678;Parent=abcdef0123456789;Sampled=1";
        when(documentService.uploadDocument(eq("note.txt"), any(byte[].class), eq("text/plain")))
                .thenReturn(
                        new DocumentUploadResponse(
                                "project5-documents-ingest",
                                "documents/123-note.txt",
                                11,
                                "text/plain",
                                traceId,
                                1,
                                "2026-12-07T22:10:00Z"));

        mockMvc.perform(
                        post("/api/documents")
                                .header(TraceContext.TRACE_HEADER, traceId)
                                .contentType(MediaType.APPLICATION_JSON)
                                .content("{\"filename\":\"note.txt\",\"content\":\"hello world\"}"))
                .andExpect(status().isCreated())
                .andExpect(header().string(TraceContext.TRACE_HEADER, traceId))
                .andExpect(jsonPath("$.bucket").value("project5-documents-ingest"))
                .andExpect(jsonPath("$.key").value("documents/123-note.txt"))
                .andExpect(jsonPath("$.filesPerMinute").value(1));
    }

    @Test
    void uploadJsonRejectsBlankPayloadWithBadRequest() throws Exception {
        mockMvc.perform(
                        post("/api/documents")
                                .contentType(MediaType.APPLICATION_JSON)
                                .content("{\"filename\":\"\",\"content\":\"\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value("BAD_REQUEST"));
    }

    @Test
    void uploadJsonMapsUnexpectedErrorTo500WithTraceId() throws Exception {
        when(documentService.uploadDocument(any(), any(), any()))
                .thenThrow(new IllegalStateException("S3 down"));

        mockMvc.perform(
                        post("/api/documents")
                                .contentType(MediaType.APPLICATION_JSON)
                                .content("{\"filename\":\"a.txt\",\"content\":\"abc\"}"))
                .andExpect(status().isInternalServerError())
                .andExpect(jsonPath("$.error").value("INTERNAL_ERROR"))
                .andExpect(jsonPath("$.traceId", matchesPattern("Root=1-.*")));
    }
}
