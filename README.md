# Project 5: AWS Stack Observability, Alerting, and Disaster Recovery

Unified Terraform infrastructure orchestration, Java 21 document ingestion with custom CloudWatch metrics and X-Ray trace correlation, automated CloudWatch Alarm alerting through SNS/SQS, and reproducible "Burn and Rebuild" disaster recovery running against a local LocalStack + Moto AWS emulator stack.

![Project 5 Observability and Alerting Demo](docs/assets/demo.gif)

---

## Architecture Overview

A unified HTTP gateway (`project5-aws-gateway` on `:4566`) routes S3, Lambda, CloudWatch, CloudWatch Logs, SNS, SQS, IAM, STS, and EC2 traffic to LocalStack Community while routing RDS, ECS, and X-Ray traffic to Moto, and bridges `awsJson1_0` CloudWatch CLI requests to LocalStack's Query protocol.

```mermaid
flowchart TB
    Client["Client / Automation Scripts"] -->|HTTP :8085| Backend["Java 21 Spring Boot Backend"]
    Client -->|AWS CLI / Terraform :4566| Gateway["AWS HTTP Gateway (gateway.py)"]
    Backend -->|S3 PutObject + CloudWatch PutMetricData| Gateway
    Backend -->|X-Ray PutTraceSegments| Gateway

    Gateway -->|S3, Lambda, CloudWatch, SNS, SQS, IAM, EC2| LocalStack["LocalStack Community 3.8"]
    Gateway -->|RDS, ECS, X-Ray| Moto["Moto 5.0.16"]

    LocalStack -->|s3:ObjectCreated| Lambda["Lambda (document_processor)"]
    LocalStack -->|Metric Evaluation| Alarms["CloudWatch Alarms (high-cpu, high-5xx-errors)"]
    Alarms -->|ALARM / OK Actions| SNS["SNS Topic (project5-platform-alerts)"]
    SNS -->|email protocol| Email["Simulated Ops Email"]
    SNS -->|sqs protocol| SQS["SQS Queue (project5-alerts-queue)"]
```

## End-to-End Ingestion and Alerting Flow

```mermaid
sequenceDiagram
    participant C as Client / Load Script
    participant F as TraceCorrelationFilter
    participant B as DocumentService
    participant S3 as LocalStack S3
    participant L as Lambda Processor
    participant CW as LocalStack CloudWatch
    participant XR as Moto X-Ray
    participant SNS as SNS & SQS Queue

    C->>F: POST /api/documents (optional X-Amzn-Trace-Id)
    F->>B: Bind traceId in SLF4J MDC
    B->>S3: PutObject (metadata trace-id)
    S3-->>L: Trigger s3:ObjectCreated event
    B->>CW: PutMetricData (document.upload.count, files.processed.per_minute)
    B->>XR: POST /TraceSegments (root trace_id)
    F-->>C: 201 Created + X-Amzn-Trace-Id header

    C->>CW: PutMetricData (CPUUtilization=95.0, 5XXError=8.0)
    CW->>CW: Evaluate alarm thresholds
    CW->>SNS: Publish ALARM state notification
    C->>SNS: Receive and validate SQS alert JSON
```

## Java Backend Component Model

```mermaid
classDiagram
    class DocumentController {
        +health() ResponseEntity~HealthResponse~
        +uploadJson(DocumentUploadRequest) ResponseEntity~DocumentUploadResponse~
        +uploadMultipart(MultipartFile) ResponseEntity~DocumentUploadResponse~
    }

    class DocumentService {
        +uploadDocument(String, byte[], String) DocumentUploadResponse
    }

    class CloudWatchMetricsService {
        +recordDocumentUpload() int
        +recordServerError() void
    }

    class TraceCorrelationFilter {
        #doFilterInternal(HttpServletRequest, HttpServletResponse, FilterChain) void
    }

    class TraceContext {
        +resolveOrGenerate(String) String
        +generateTraceHeader(Instant) String
        +extractRootId(String) Optional~String~
        +currentTraceId() String
    }

    class XRaySegmentPublisher {
        +publishSegment(String, String, Instant, Instant, String, boolean) void
    }

    class AwsProperties {
        +endpoint() String
        +region() String
        +s3Bucket() String
        +cloudwatchNamespace() String
        +serviceName() String
        +environment() String
    }

    DocumentController --> DocumentService
    DocumentController --> AwsProperties
    DocumentService --> CloudWatchMetricsService
    DocumentService --> XRaySegmentPublisher
    DocumentService --> TraceContext
    TraceCorrelationFilter --> TraceContext
    CloudWatchMetricsService --> AwsProperties
    XRaySegmentPublisher --> AwsProperties
```

---

## Prerequisites

- Terraform `>= 1.9`
- Java `21` and Maven `3.8+`
- Docker and Docker Compose
- `awslocal`, `jq`, and `curl`
- `vhs` (optional, to re-render the terminal demo GIF)

---

## Quickstart

1. **Configure environment variables (optional overrides):**

```bash
cp .env.example .env
cp infra/terraform.tfvars.example infra/terraform.tfvars
```

> [!NOTE]
> All AWS client defaults target LocalStack/Moto on `http://localhost:4566` with dummy credentials (`test`/`test`) in `us-east-1`.

2. **Start the LocalStack + Moto emulator stack and verify health:**

```bash
make up && make health
```

3. **Initialize and apply the consolidated Terraform infrastructure:**

```bash
make tf-init && make tf-apply
```

4. **Run verification checks (Terraform format/validate, Bash syntax, Java unit tests):**

```bash
make test
```

5. **Run the Java 21 backend locally against LocalStack:**

```bash
mvn -f backend/pom.xml spring-boot:run
```

---

## Repository Layout

| Path | Purpose |
| :--- | :--- |
| `docker-compose.yml` | Runs LocalStack Community, Moto, and the unified AWS gateway (`:4566`) |
| `docker/aws-gateway/gateway.py` | Routes AWS services and translates CloudWatch `awsJson1_0` requests to Query XML |
| `infra/` | Consolidated Terraform root stack and `storage`, `database`, `compute`, `serverless`, `observability` modules |
| `backend/` | Java 21 Spring Boot service with S3 ingestion, CloudWatch metrics, Micrometer, and X-Ray telemetry |
| `scripts/` | Automation scripts for load simulation, alarm recovery, and burn-and-rebuild DR |
| `docs/vhs/demo.tape` | Reproducible VHS script generating `docs/assets/demo.gif` |
| `.github/workflows/ci.yml` | GitHub Actions CI running Terraform, Bash, Python syntax, and Maven unit checks |

---

## API and Telemetry Contracts

### `GET /api/health`

Returns service health and active observability configuration alongside the correlated `X-Amzn-Trace-Id` response header.

**Response (`200 OK`):**

```json
{
  "status": "UP",
  "service": "project5-backend",
  "environment": "production",
  "bucket": "project5-documents-ingest",
  "namespace": "Project5/Application",
  "traceId": "Root=1-6b1731bc-d327f9f7410f4b52d0951685;Parent=45aef1704d6abd99;Sampled=1"
}
```

### `POST /api/documents`

Uploads a document to S3 (`documents/<uuid>-<filename>` with `trace-id` object metadata), emits `document.upload.count` and `files.processed.per_minute` to CloudWatch and Micrometer, and publishes an X-Ray segment.

- **JSON request (`Content-Type: application/json`):**

```json
{
  "filename": "report.txt",
  "content": "Document payload body",
  "contentType": "text/plain"
}
```

- **Multipart request (`Content-Type: multipart/form-data`):** form part `file` (`MultipartFile`).

**Response (`201 Created`):**

```json
{
  "bucket": "project5-documents-ingest",
  "key": "documents/8c2fc6f0-7d13-444c-8cdf-f369f496acf3-report.txt",
  "sizeBytes": 21,
  "contentType": "text/plain",
  "traceId": "Root=1-6b1731bc-d327f9f7410f4b52d0951685;Parent=45aef1704d6abd99;Sampled=1",
  "filesPerMinute": 1,
  "uploadedAt": "2026-12-07T22:22:52.733643492Z"
}
```

**Error format (`400 Bad Request` / `500 Internal Server Error`):**

```json
{
  "error": "BAD_REQUEST",
  "message": "filename must not be blank",
  "traceId": "Root=1-6b1731ae-1e77d70c65f4e237b458bd81;Parent=24e612cd5a208d5f;Sampled=1"
}
```

> [!IMPORTANT]
> On `5xx` downstream failures during document upload, `CloudWatchMetricsService.recordServerError()` emits a `5XXError` data point to `Project5/Application` before returning HTTP `500`.

### Custom CloudWatch Metric Schema

| Metric Name | Namespace | Dimensions | Unit | Description |
| :--- | :--- | :--- | :--- | :--- |
| `document.upload.count` | `Project5/Application` | `Service=project5-backend`, `Environment=production` | `Count` | Incremented by `1.0` per uploaded document |
| `files.processed.per_minute` | `Project5/Application` | `Service=project5-backend`, `Environment=production` | `Count` | Trailing 60-second upload throughput |
| `5XXError` | `Project5/Application` | `Service=project5-backend`, `Environment=production` | `Count` | Backend error count monitored by `project5-high-5xx-errors` (`> 5`) |

---

## Automation Scripts and Makefile Targets

| Command | Behavior |
| :--- | :--- |
| `make up` / `make down` | Start (`--wait`) or stop/remove (`-v`) LocalStack, Moto, and gateway containers |
| `make tf-init` / `make tf-apply` / `make tf-destroy` | Manage the consolidated Terraform stack under `infra/` |
| `make test` | Run Terraform `fmt`/`validate`, `bash -n scripts/*.sh`, and `mvn -f backend/pom.xml test` |
| `./scripts/simulate-load.sh` | Push `CPUUtilization=95.0%` and `5XXError=8.0`, wait for `ALARM`, and validate SQS alert payloads |
| `./scripts/reset-alarms.sh` | Push `CPUUtilization=12.0%` and `5XXError=0.0` and wait for alarms to return to `OK` |
| `./scripts/burn-and-rebuild.sh [--hard]` | Destroy stack (`--hard` also resets Docker containers/volumes), rebuild, and run smoke checks |
| `make burn-rebuild` | Execute `./scripts/burn-and-rebuild.sh` |
