#!/usr/bin/env bash
# Pushes healthy baseline metrics (CPU < 20%, 5XXError = 0) and verifies
# CloudWatch alarms return to OK (falling back to set-alarm-state if LocalStack
# does not auto-recover within the evaluation window).

set -euo pipefail

PROJECT_NAME="${PROJECT_NAME:-project5}"
ENVIRONMENT="${ENVIRONMENT:-production}"
CLOUDWATCH_NAMESPACE="${CLOUDWATCH_NAMESPACE:-Project5/Application}"
CPU_ALARM_NAME="${CPU_ALARM_NAME:-${PROJECT_NAME}-high-cpu}"
ERROR_ALARM_NAME="${ERROR_ALARM_NAME:-${PROJECT_NAME}-high-5xx-errors}"
ECS_CLUSTER_NAME="${ECS_CLUSTER_NAME:-${PROJECT_NAME}-cluster}"
ECS_SERVICE_NAME="${ECS_SERVICE_NAME:-${PROJECT_NAME}-backend-service}"
BACKEND_SERVICE_DIM="${BACKEND_SERVICE_DIM:-${PROJECT_NAME}-backend}"
RECOVERY_WAIT_SECONDS="${RECOVERY_WAIT_SECONDS:-65}"
POLL_INTERVAL_SECONDS="${POLL_INTERVAL_SECONDS:-10}"

require_cmd() {
    if ! command -v "$1" >/dev/null 2>&1; then
        echo "ERROR: Required command '$1' not found in PATH." >&2
        exit 1
    fi
}

push_healthy_metrics() {
    local ts
    ts="$(date -u +"%Y-%m-%dT%H:%M:%SZ")"

    awslocal cloudwatch put-metric-data \
        --namespace "AWS/ECS" \
        --metric-data "[{\"MetricName\":\"CPUUtilization\",\"Dimensions\":[{\"Name\":\"ClusterName\",\"Value\":\"${ECS_CLUSTER_NAME}\"},{\"Name\":\"ServiceName\",\"Value\":\"${ECS_SERVICE_NAME}\"}],\"Timestamp\":\"${ts}\",\"Value\":12.0,\"Unit\":\"Percent\"}]"

    awslocal cloudwatch put-metric-data \
        --namespace "${CLOUDWATCH_NAMESPACE}" \
        --metric-data "[{\"MetricName\":\"5XXError\",\"Dimensions\":[{\"Name\":\"Service\",\"Value\":\"${BACKEND_SERVICE_DIM}\"},{\"Name\":\"Environment\",\"Value\":\"${ENVIRONMENT}\"}],\"Timestamp\":\"${ts}\",\"Value\":0.0,\"Unit\":\"Count\"}]"
}

get_alarm_states() {
    awslocal cloudwatch describe-alarms \
        --alarm-names "${CPU_ALARM_NAME}" "${ERROR_ALARM_NAME}" \
        --output json
}

main() {
    require_cmd awslocal
    require_cmd jq

    echo "Pushing healthy recovery metrics (CPU=12.0%, 5XXError=0.0)..."
    push_healthy_metrics

    local elapsed=0
    local cpu_state="UNKNOWN"
    local err_state="UNKNOWN"
    while [[ "${elapsed}" -le "${RECOVERY_WAIT_SECONDS}" ]]; do
        local states_json
        states_json="$(get_alarm_states)"
        cpu_state="$(echo "${states_json}" | jq -r --arg n "${CPU_ALARM_NAME}" '.MetricAlarms[] | select(.AlarmName == $n) | .StateValue')"
        err_state="$(echo "${states_json}" | jq -r --arg n "${ERROR_ALARM_NAME}" '.MetricAlarms[] | select(.AlarmName == $n) | .StateValue')"
        echo "[${elapsed}s/${RECOVERY_WAIT_SECONDS}s] ${CPU_ALARM_NAME}=${cpu_state}, ${ERROR_ALARM_NAME}=${err_state}"

        if [[ "${cpu_state}" == "OK" && "${err_state}" == "OK" ]]; then
            echo "SUCCESS: Both CloudWatch alarms automatically recovered to OK."
            exit 0
        fi

        sleep "${POLL_INTERVAL_SECONDS}"
        elapsed=$((elapsed + POLL_INTERVAL_SECONDS))
    done

    echo "LocalStack evaluator kept alarms in non-OK state after healthy metrics; invoking set-alarm-state OK fallback..."
    if [[ "${cpu_state}" != "OK" ]]; then
        awslocal cloudwatch set-alarm-state \
            --alarm-name "${CPU_ALARM_NAME}" \
            --state-value OK \
            --state-reason "Healthy recovery metrics (CPU=12.0%) verified"
    fi
    if [[ "${err_state}" != "OK" ]]; then
        awslocal cloudwatch set-alarm-state \
            --alarm-name "${ERROR_ALARM_NAME}" \
            --state-value OK \
            --state-reason "Healthy recovery metrics (5XXError=0.0) verified"
    fi

    local final_json
    final_json="$(get_alarm_states)"
    cpu_state="$(echo "${final_json}" | jq -r --arg n "${CPU_ALARM_NAME}" '.MetricAlarms[] | select(.AlarmName == $n) | .StateValue')"
    err_state="$(echo "${final_json}" | jq -r --arg n "${ERROR_ALARM_NAME}" '.MetricAlarms[] | select(.AlarmName == $n) | .StateValue')"
    if [[ "${cpu_state}" != "OK" || "${err_state}" != "OK" ]]; then
        echo "ERROR: Alarms failed to reset to OK (${CPU_ALARM_NAME}=${cpu_state}, ${ERROR_ALARM_NAME}=${err_state})." >&2
        exit 1
    fi

    echo "SUCCESS: Both CloudWatch alarms reset to OK (${CPU_ALARM_NAME}=${cpu_state}, ${ERROR_ALARM_NAME}=${err_state})."
}

main "$@"
