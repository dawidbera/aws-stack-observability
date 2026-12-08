#!/usr/bin/env bash
# Executes a full "Burn and Rebuild" disaster recovery workflow:
# tears down the Terraform stack (plus optional LocalStack/Moto container reset via --hard),
# rebuilds all infrastructure from scratch, and verifies every provisioned service.

set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
PROJECT_DIR="$(cd "${SCRIPT_DIR}/.." && pwd)"
TF_DIR="${PROJECT_DIR}/infra"
COMPOSE_FILE="${PROJECT_DIR}/docker-compose.yml"
HEALTH_URL="${LOCALSTACK_HEALTH_URL:-http://localhost:4566/_localstack/health}"

PROJECT_NAME="${PROJECT_NAME:-project5}"
ENVIRONMENT="${ENVIRONMENT:-production}"
S3_BUCKET_NAME="${S3_BUCKET_NAME:-${PROJECT_NAME}-documents-ingest}"
RDS_INSTANCE_ID="${RDS_INSTANCE_ID:-${PROJECT_NAME}-postgres}"
ECS_CLUSTER_NAME="${ECS_CLUSTER_NAME:-${PROJECT_NAME}-cluster}"
ECS_SERVICE_NAME="${ECS_SERVICE_NAME:-${PROJECT_NAME}-backend-service}"
LAMBDA_FUNCTION_NAME="${LAMBDA_FUNCTION_NAME:-${PROJECT_NAME}-document-processor}"
DASHBOARD_NAME="${DASHBOARD_NAME:-Production}"
CPU_ALARM_NAME="${CPU_ALARM_NAME:-${PROJECT_NAME}-high-cpu}"
ERROR_ALARM_NAME="${ERROR_ALARM_NAME:-${PROJECT_NAME}-high-5xx-errors}"
SNS_TOPIC_NAME="${SNS_TOPIC_NAME:-${PROJECT_NAME}-platform-alerts}"
CLOUDWATCH_NAMESPACE="${CLOUDWATCH_NAMESPACE:-Project5/Application}"

HARD_RESET=0

usage() {
    cat <<EOF
Usage: $(basename "$0") [--hard]

Options:
  --hard    Also destroy and recreate LocalStack/Moto Docker containers and volumes
  -h, --help  Show this help message
EOF
}

parse_args() {
    while [[ $# -gt 0 ]]; do
        case "$1" in
            --hard)
                HARD_RESET=1
                shift
                ;;
            -h|--help)
                usage
                exit 0
                ;;
            *)
                echo "ERROR: Unknown option '$1'." >&2
                usage >&2
                exit 1
                ;;
        esac
    done
}

require_cmd() {
    if ! command -v "$1" >/dev/null 2>&1; then
        echo "ERROR: Required command '$1' not found in PATH." >&2
        exit 1
    fi
}

ensure_stack_healthy() {
    if curl -fsS "${HEALTH_URL}" >/dev/null 2>&1; then
        return 0
    fi
    echo "LocalStack gateway not reachable; starting Docker Compose services..."
    docker compose -f "${COMPOSE_FILE}" up -d --wait
}

burn_infrastructure() {
    if [[ "${HARD_RESET}" -eq 1 ]]; then
        echo "=== [BURN --hard] Destroying Terraform state and resetting Docker containers/volumes ==="
        if [[ -f "${TF_DIR}/terraform.tfstate" ]]; then
            terraform -chdir="${TF_DIR}" destroy -auto-approve || true
        fi
        docker compose -f "${COMPOSE_FILE}" down -v
        rm -f "${TF_DIR}"/terraform.tfstate* "${TF_DIR}"/.terraform.tfstate.lock.info
        docker compose -f "${COMPOSE_FILE}" up -d --wait
    else
        echo "=== [BURN] Destroying existing Terraform stack ==="
        ensure_stack_healthy
        if [[ -f "${TF_DIR}/terraform.tfstate" ]]; then
            terraform -chdir="${TF_DIR}" destroy -auto-approve
        else
            echo "No existing terraform.tfstate found; skipping terraform destroy."
        fi
    fi
}

rebuild_infrastructure() {
    echo "=== [REBUILD] Initializing, validating, and applying Terraform stack ==="
    terraform -chdir="${TF_DIR}" init
    terraform -chdir="${TF_DIR}" validate
    terraform -chdir="${TF_DIR}" apply -auto-approve
}

verify_smoke_checks() {
    echo "=== [VERIFY] Running post-rebuild smoke checks ==="

    awslocal s3api head-bucket --bucket "${S3_BUCKET_NAME}" >/dev/null
    echo "PASS: S3 bucket '${S3_BUCKET_NAME}' is reachable."

    local rds_status
    rds_status="$(awslocal rds describe-db-instances \
        --db-instance-identifier "${RDS_INSTANCE_ID}" \
        --query "DBInstances[0].DBInstanceStatus" \
        --output text)"
    [[ -n "${rds_status}" && "${rds_status}" != "None" ]]
    echo "PASS: RDS instance '${RDS_INSTANCE_ID}' present (status=${rds_status})."

    local ecs_cluster_status ecs_service_status
    ecs_cluster_status="$(awslocal ecs describe-clusters \
        --clusters "${ECS_CLUSTER_NAME}" \
        --query "clusters[0].status" \
        --output text)"
    [[ "${ecs_cluster_status}" == "ACTIVE" ]]
    ecs_service_status="$(awslocal ecs describe-services \
        --cluster "${ECS_CLUSTER_NAME}" \
        --services "${ECS_SERVICE_NAME}" \
        --query "services[0].status" \
        --output text)"
    [[ "${ecs_service_status}" == "ACTIVE" ]]
    echo "PASS: ECS cluster '${ECS_CLUSTER_NAME}' and service '${ECS_SERVICE_NAME}' are ACTIVE."

    local lambda_name
    lambda_name="$(awslocal lambda get-function \
        --function-name "${LAMBDA_FUNCTION_NAME}" \
        --query "Configuration.FunctionName" \
        --output text)"
    [[ "${lambda_name}" == "${LAMBDA_FUNCTION_NAME}" ]]
    echo "PASS: Lambda function '${LAMBDA_FUNCTION_NAME}' is provisioned."

    local dashboard_name
    dashboard_name="$(awslocal cloudwatch get-dashboard \
        --dashboard-name "${DASHBOARD_NAME}" \
        --query "DashboardName" \
        --output text)"
    [[ "${dashboard_name}" == "${DASHBOARD_NAME}" ]]
    echo "PASS: CloudWatch Dashboard '${DASHBOARD_NAME}' verified."

    local alarm_count
    alarm_count="$(awslocal cloudwatch describe-alarms \
        --alarm-names "${CPU_ALARM_NAME}" "${ERROR_ALARM_NAME}" \
        | jq -r '.MetricAlarms | length')"
    [[ "${alarm_count}" -eq 2 ]]
    echo "PASS: CloudWatch alarms '${CPU_ALARM_NAME}' and '${ERROR_ALARM_NAME}' verified."

    local topic_arn sub_count
    topic_arn="$(awslocal sns list-topics \
        | jq -r --arg name "${SNS_TOPIC_NAME}" '.Topics[].TopicArn | select(endswith(":" + $name))')"
    [[ -n "${topic_arn}" ]]
    sub_count="$(awslocal sns list-subscriptions-by-topic --topic-arn "${topic_arn}" \
        | jq -r '[.Subscriptions[] | select(.Protocol == "email" or .Protocol == "sqs")] | length')"
    [[ "${sub_count}" -ge 2 ]]
    echo "PASS: SNS topic '${topic_arn}' and ${sub_count} subscription(s) verified."

    local start_ts metric_ts end_ts metric_count metric_value
    start_ts="$(date -u -d "5 minutes ago" +"%Y-%m-%dT%H:%M:%SZ")"
    metric_ts="$(date -u +"%Y-%m-%dT%H:%M:%SZ")"
    end_ts="$(date -u -d "5 minutes" +"%Y-%m-%dT%H:%M:%SZ")"

    awslocal cloudwatch put-metric-data \
        --namespace "${CLOUDWATCH_NAMESPACE}" \
        --metric-data "[{\"MetricName\":\"document.upload.count\",\"Dimensions\":[{\"Name\":\"Service\",\"Value\":\"${PROJECT_NAME}-backend\"},{\"Name\":\"Environment\",\"Value\":\"${ENVIRONMENT}\"}],\"Timestamp\":\"${metric_ts}\",\"Value\":1.0,\"Unit\":\"Count\"}]"

    metric_count="$(awslocal cloudwatch list-metrics \
        --namespace "${CLOUDWATCH_NAMESPACE}" \
        --metric-name "document.upload.count" \
        | jq -r '.Metrics | length')"
    [[ "${metric_count}" -ge 1 ]]

    metric_value="$(awslocal cloudwatch get-metric-data \
        --start-time "${start_ts}" \
        --end-time "${end_ts}" \
        --metric-data-queries "[{\"Id\":\"smoke\",\"MetricStat\":{\"Metric\":{\"Namespace\":\"${CLOUDWATCH_NAMESPACE}\",\"MetricName\":\"document.upload.count\",\"Dimensions\":[{\"Name\":\"Service\",\"Value\":\"${PROJECT_NAME}-backend\"},{\"Name\":\"Environment\",\"Value\":\"${ENVIRONMENT}\"}]},\"Period\":60,\"Stat\":\"Sum\"}}]" \
        | jq -r '.MetricDataResults[0].Values[0] // 0')"
    awk -v val="${metric_value}" 'BEGIN { exit !(val >= 1) }'
    echo "PASS: Custom CloudWatch metric ingestion verified (${CLOUDWATCH_NAMESPACE}/document.upload.count=${metric_value})."
}

main() {
    parse_args "$@"
    require_cmd terraform
    require_cmd docker
    require_cmd awslocal
    require_cmd jq
    require_cmd curl

    burn_infrastructure
    rebuild_infrastructure
    verify_smoke_checks

    echo "SUCCESS: Burn and Rebuild completed and all smoke checks passed."
}

main "$@"
