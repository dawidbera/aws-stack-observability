#!/usr/bin/env bash
# Simulates high ECS CPU utilization (> 80%) and backend 5xx error spikes (> 5),
# waits for CloudWatch alarms to reach ALARM state, and verifies SNS->SQS alert delivery.

set -euo pipefail

PROJECT_NAME="${PROJECT_NAME:-project5}"
ENVIRONMENT="${ENVIRONMENT:-production}"
CLOUDWATCH_NAMESPACE="${CLOUDWATCH_NAMESPACE:-Project5/Application}"
CPU_ALARM_NAME="${CPU_ALARM_NAME:-${PROJECT_NAME}-high-cpu}"
ERROR_ALARM_NAME="${ERROR_ALARM_NAME:-${PROJECT_NAME}-high-5xx-errors}"
ALERTS_QUEUE_NAME="${ALERTS_QUEUE_NAME:-${PROJECT_NAME}-alerts-queue}"
ECS_CLUSTER_NAME="${ECS_CLUSTER_NAME:-${PROJECT_NAME}-cluster}"
ECS_SERVICE_NAME="${ECS_SERVICE_NAME:-${PROJECT_NAME}-backend-service}"
BACKEND_SERVICE_DIM="${BACKEND_SERVICE_DIM:-${PROJECT_NAME}-backend}"
BACKEND_URL="${BACKEND_URL:-http://localhost:8085}"
ALARM_TIMEOUT_SECONDS="${ALARM_TIMEOUT_SECONDS:-90}"
POLL_INTERVAL_SECONDS="${POLL_INTERVAL_SECONDS:-5}"
SQS_TIMEOUT_SECONDS="${SQS_TIMEOUT_SECONDS:-25}"

require_cmd() {
    if ! command -v "$1" >/dev/null 2>&1; then
        echo "ERROR: Required command '$1' not found in PATH." >&2
        exit 1
    fi
}

push_stress_metrics() {
    local ts
    ts="$(date -u +"%Y-%m-%dT%H:%M:%SZ")"

    awslocal cloudwatch put-metric-data \
        --namespace "AWS/ECS" \
        --metric-data "[{\"MetricName\":\"CPUUtilization\",\"Dimensions\":[{\"Name\":\"ClusterName\",\"Value\":\"${ECS_CLUSTER_NAME}\"},{\"Name\":\"ServiceName\",\"Value\":\"${ECS_SERVICE_NAME}\"}],\"Timestamp\":\"${ts}\",\"Value\":95.0,\"Unit\":\"Percent\"}]"

    awslocal cloudwatch put-metric-data \
        --namespace "${CLOUDWATCH_NAMESPACE}" \
        --metric-data "[{\"MetricName\":\"5XXError\",\"Dimensions\":[{\"Name\":\"Service\",\"Value\":\"${BACKEND_SERVICE_DIM}\"},{\"Name\":\"Environment\",\"Value\":\"${ENVIRONMENT}\"}],\"Timestamp\":\"${ts}\",\"Value\":8.0,\"Unit\":\"Count\"}]"
}

drive_optional_backend_traffic() {
    if ! curl -fsS "${BACKEND_URL}/api/health" >/dev/null 2>&1; then
        return 0
    fi
    echo "Backend detected at ${BACKEND_URL}; sending 4 concurrent document upload requests..."
    local i
    for i in 1 2 3 4; do
        curl -fsS -X POST "${BACKEND_URL}/api/documents" \
            -H "Content-Type: application/json" \
            -d "{\"filename\":\"load-test-${i}.txt\",\"content\":\"stress-load-sample-${i}\"}" >/dev/null &
    done
    wait
}

get_alarm_state() {
    local alarm_name="$1"
    awslocal cloudwatch describe-alarms \
        --alarm-names "${alarm_name}" \
        --query "MetricAlarms[0].StateValue" \
        --output text
}

drain_existing_queue_messages() {
    local queue_url="$1"
    local drained=0
    while true; do
        local resp
        resp="$(awslocal sqs receive-message \
            --queue-url "${queue_url}" \
            --max-number-of-messages 10 \
            --wait-time-seconds 0)"
        local count
        count="$(echo "${resp}" | jq -r '.Messages | length // 0')"
        if [[ "${count}" -eq 0 ]]; then
            break
        fi
        local receipt
        while IFS= read -r receipt; do
            [[ -n "${receipt}" ]] || continue
            awslocal sqs delete-message --queue-url "${queue_url}" --receipt-handle "${receipt}"
            drained=$((drained + 1))
        done < <(echo "${resp}" | jq -r '.Messages[].ReceiptHandle')
    done
    if [[ "${drained}" -gt 0 ]]; then
        echo "Cleared ${drained} stale message(s) from ${ALERTS_QUEUE_NAME}."
    fi
}

main() {
    require_cmd awslocal
    require_cmd jq
    require_cmd curl

    local queue_url
    queue_url="$(awslocal sqs get-queue-url --queue-name "${ALERTS_QUEUE_NAME}" --query "QueueUrl" --output text)"
    echo "Using SQS alert queue: ${queue_url}"

    drain_existing_queue_messages "${queue_url}"
    drive_optional_backend_traffic

    echo "Pushing synthetic stress metrics (CPU=95.0%, 5XXError=8.0)..."
    push_stress_metrics

    local elapsed=0
    local cpu_state="UNKNOWN"
    local err_state="UNKNOWN"
    while [[ "${elapsed}" -le "${ALARM_TIMEOUT_SECONDS}" ]]; do
        cpu_state="$(get_alarm_state "${CPU_ALARM_NAME}")"
        err_state="$(get_alarm_state "${ERROR_ALARM_NAME}")"
        echo "[${elapsed}s/${ALARM_TIMEOUT_SECONDS}s] ${CPU_ALARM_NAME}=${cpu_state}, ${ERROR_ALARM_NAME}=${err_state}"

        if [[ "${cpu_state}" == "ALARM" && "${err_state}" == "ALARM" ]]; then
            break
        fi

        if [[ "${elapsed}" -gt 0 && $((elapsed % 25)) -eq 0 ]]; then
            push_stress_metrics
        fi

        sleep "${POLL_INTERVAL_SECONDS}"
        elapsed=$((elapsed + POLL_INTERVAL_SECONDS))
    done

    if [[ "${cpu_state}" != "ALARM" || "${err_state}" != "ALARM" ]]; then
        echo "ERROR: Timed out waiting for alarms to reach ALARM state (${CPU_ALARM_NAME}=${cpu_state}, ${ERROR_ALARM_NAME}=${err_state})." >&2
        exit 1
    fi

    echo "Both CloudWatch alarms transitioned to ALARM. Polling SQS for SNS alert payloads..."
    local sqs_elapsed=0
    local cpu_alert_seen=0
    local err_alert_seen=0
    while [[ "${sqs_elapsed}" -le "${SQS_TIMEOUT_SECONDS}" ]]; do
        local resp
        resp="$(awslocal sqs receive-message \
            --queue-url "${queue_url}" \
            --max-number-of-messages 10 \
            --wait-time-seconds 2)"
        local count
        count="$(echo "${resp}" | jq -r '.Messages | length // 0')"

        if [[ "${count}" -gt 0 ]]; then
            local idx
            for idx in $(seq 0 $((count - 1))); do
                local body receipt envelope_type alarm_payload alarm_name new_state
                body="$(echo "${resp}" | jq -c ".Messages[${idx}].Body | fromjson")"
                receipt="$(echo "${resp}" | jq -r ".Messages[${idx}].ReceiptHandle")"
                envelope_type="$(echo "${body}" | jq -r '.Type // empty')"

                if [[ "${envelope_type}" == "Notification" ]]; then
                    alarm_payload="$(echo "${body}" | jq -c '.Message | fromjson')"
                    alarm_name="$(echo "${alarm_payload}" | jq -r '.AlarmName // empty')"
                    new_state="$(echo "${alarm_payload}" | jq -r '.NewStateValue // empty')"

                    if [[ "${new_state}" == "ALARM" ]]; then
                        echo "--- Received SNS Alert Notification ---"
                        echo "${alarm_payload}" | jq .
                        if [[ "${alarm_name}" == "${CPU_ALARM_NAME}" ]]; then
                            cpu_alert_seen=1
                        elif [[ "${alarm_name}" == "${ERROR_ALARM_NAME}" ]]; then
                            err_alert_seen=1
                        fi
                    fi
                fi
                awslocal sqs delete-message --queue-url "${queue_url}" --receipt-handle "${receipt}"
            done
        fi

        if [[ "${cpu_alert_seen}" -eq 1 && "${err_alert_seen}" -eq 1 ]]; then
            break
        fi

        sleep 2
        sqs_elapsed=$((sqs_elapsed + 2))
    done

    if [[ "${cpu_alert_seen}" -ne 1 || "${err_alert_seen}" -ne 1 ]]; then
        echo "ERROR: Missing expected ALARM notifications in SQS (cpu_alert=${cpu_alert_seen}, error_alert=${err_alert_seen})." >&2
        exit 1
    fi

    echo "SUCCESS: Both CloudWatch alarms reached ALARM and SNS->SQS alert payloads were verified."
}

main "$@"
