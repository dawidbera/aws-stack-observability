package com.project5.backend.controller;

import com.project5.backend.config.AwsProperties;
import com.project5.backend.service.DocumentService;
import com.project5.backend.telemetry.TraceContext;
import jakarta.validation.Valid;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

/** REST endpoints for backend health checks and S3 document ingestion. */
@RestController
@RequestMapping("/api")
public class DocumentController {

    private final DocumentService documentService;
    private final AwsProperties properties;

    public DocumentController(DocumentService documentService, AwsProperties properties) {
        this.documentService = documentService;
        this.properties = properties;
    }

    /** Reports basic service status and active AWS observability configuration. */
    @GetMapping("/health")
    public ResponseEntity<HealthResponse> health() {
        return ResponseEntity.ok(
                new HealthResponse(
                        "UP",
                        properties.serviceName(),
                        properties.environment(),
                        properties.s3Bucket(),
                        properties.cloudwatchNamespace(),
                        TraceContext.currentTraceId()));
    }

    /** Uploads a JSON-encoded document payload to S3 and emits CloudWatch custom metrics. */
    @PostMapping(path = "/documents", consumes = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<DocumentUploadResponse> uploadJson(
            @Valid @RequestBody DocumentUploadRequest request) {
        String contentType =
                request.contentType() != null && !request.contentType().isBlank()
                        ? request.contentType()
                        : MediaType.TEXT_PLAIN_VALUE;
        byte[] bytes = request.content().getBytes(StandardCharsets.UTF_8);
        DocumentUploadResponse response =
                documentService.uploadDocument(request.filename(), bytes, contentType);
        return ResponseEntity.status(HttpStatus.CREATED).body(response);
    }

    /** Uploads a multipart file to S3 and emits CloudWatch custom metrics. */
    @PostMapping(path = "/documents", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public ResponseEntity<DocumentUploadResponse> uploadMultipart(
            @RequestParam("file") MultipartFile file) throws IOException {
        if (file.isEmpty()) {
            throw new IllegalArgumentException("file must not be empty");
        }
        String filename =
                file.getOriginalFilename() != null ? file.getOriginalFilename() : "upload.bin";
        DocumentUploadResponse response =
                documentService.uploadDocument(filename, file.getBytes(), file.getContentType());
        return ResponseEntity.status(HttpStatus.CREATED).body(response);
    }
}
