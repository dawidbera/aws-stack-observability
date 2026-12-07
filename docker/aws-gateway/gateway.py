"""Lightweight HTTP gateway routing AWS API requests between LocalStack Community and Moto.

LocalStack Community edition serves S3, Lambda, CloudWatch, Logs, SNS, SQS, IAM, STS, and EC2,
while open-source Moto serves RDS, ECS, and X-Ray on the same unified endpoint (:4566).
"""

from datetime import datetime, timezone
import http.client
import json
import os
import re
import signal
import sys
import urllib.parse
import xml.etree.ElementTree as ET
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer

LOCALSTACK_HOST = os.environ.get("LOCALSTACK_HOST", "localstack")
LOCALSTACK_PORT = int(os.environ.get("LOCALSTACK_PORT", "4566"))
MOTO_HOST = os.environ.get("MOTO_HOST", "moto")
MOTO_PORT = int(os.environ.get("MOTO_PORT", "5000"))
LISTEN_PORT = int(os.environ.get("GATEWAY_PORT", "4566"))

MOTO_SERVICES = {"rds", "ecs", "xray"}
CLOUDWATCH_JSON_PREFIX = "GraniteServiceVersion20100801."
CLOUDWATCH_API_VERSION = "2010-08-01"
SIGV4_SERVICE_RE = re.compile(r"Credential=[^/]+/\d{8}/[^/]+/([^/]+)/aws4_request")
XRAY_PATHS = ("/TraceSegments", "/TelemetryRecords", "/ServiceGraph", "/TraceSummaries", "/Traces")
HOP_BY_HOP_HEADERS = {
    "connection",
    "keep-alive",
    "proxy-authenticate",
    "proxy-authorization",
    "te",
    "trailers",
    "transfer-encoding",
    "upgrade",
}

CW_LIST_FIELDS = {
    "AdditionalStatistics",
    "AlarmActions",
    "AlarmContributors",
    "AlarmHistoryItems",
    "AlarmNames",
    "AlarmTypes",
    "AnomalyDetectorTypes",
    "AnomalyDetectors",
    "CompositeAlarms",
    "Contributors",
    "Counts",
    "DashboardEntries",
    "DashboardNames",
    "DashboardValidationMessages",
    "Datapoints",
    "Dimensions",
    "EntityMetricData",
    "Entries",
    "ExcludeFilters",
    "ExcludedTimeRanges",
    "ExtendedStatistics",
    "Failures",
    "IncludeFilters",
    "IncludeMetrics",
    "InsightRules",
    "InsufficientDataActions",
    "KeyLabels",
    "Keys",
    "ManagedRules",
    "Messages",
    "MetricAlarms",
    "MetricData",
    "MetricDataQueries",
    "MetricDataResults",
    "MetricDatapoints",
    "MetricNames",
    "Metrics",
    "Names",
    "OKActions",
    "OwningAccounts",
    "RuleNames",
    "Statistics",
    "StatisticsConfigurations",
    "TagKeys",
    "Tags",
    "Timestamps",
    "Values",
    "dashboardValidationMessages",
}
CW_MAP_FIELDS = {
    "AlarmContributorAttributes",
    "Attributes",
    "ContributorAttributes",
    "ExtendedStatistics",
    "KeyAttributes",
}
CW_INT_FIELDS = {
    "ActionsSuppressorExtensionPeriod",
    "ActionsSuppressorWaitPeriod",
    "ApproximateUniqueCount",
    "DatapointsToAlarm",
    "EvaluationPeriods",
    "MaxContributorCount",
    "MaxDatapoints",
    "MaxRecords",
    "MaxResults",
    "Period",
    "Size",
    "StorageResolution",
}
CW_FLOAT_FIELDS = {
    "AggregateValue",
    "ApproximateAggregateValue",
    "ApproximateValue",
    "Average",
    "Counts",
    "MaxContributorValue",
    "Maximum",
    "Minimum",
    "SampleCount",
    "Sum",
    "Threshold",
    "UniqueContributors",
    "Values",
}
CW_BOOL_FIELDS = {
    "ActionsEnabled",
    "ApplyOnTransformedLogs",
    "IncludeLinkedAccounts",
    "IncludeLinkedAccountsMetrics",
    "ManagedRule",
    "PeriodicSpikes",
    "ReturnData",
    "StrictEntityValidation",
}
CW_TIMESTAMP_FIELDS = {
    "AlarmConfigurationUpdatedTimestamp",
    "CreationDate",
    "EndDate",
    "EndTime",
    "LastModified",
    "LastUpdateDate",
    "StartDate",
    "StartTime",
    "StateTransitionedTimestamp",
    "StateUpdatedTimestamp",
    "Timestamp",
    "Timestamps",
}


def get_header(headers: dict[str, str], target_name: str) -> str:
    """Case-insensitive lookup for an HTTP header value."""
    lower_target = target_name.lower()
    for key, value in headers.items():
        if key.lower() == lower_target:
            return value
    return ""


def _strip_ns(tag: str) -> str:
    """Strip an XML namespace prefix from an ElementTree tag."""
    return tag.split("}", 1)[1] if "}" in tag else tag


def _encode_cw_query_params(value: object, prefix: str, params: list[tuple[str, str]]) -> None:
    """Recursively flatten CloudWatch JSON payload into AWS Query form parameters."""
    if value is None:
        return
    if isinstance(value, dict):
        for key, item in value.items():
            next_prefix = f"{prefix}.{key}" if prefix else key
            _encode_cw_query_params(item, next_prefix, params)
        return
    if isinstance(value, list):
        for idx, item in enumerate(value, start=1):
            _encode_cw_query_params(item, f"{prefix}.member.{idx}", params)
        return
    if isinstance(value, bool):
        params.append((prefix, "true" if value else "false"))
        return
    leaf_key = prefix.rsplit(".", 1)[-1]
    if isinstance(value, (int, float)) and leaf_key in CW_TIMESTAMP_FIELDS:
        iso_ts = datetime.fromtimestamp(value, tz=timezone.utc).strftime("%Y-%m-%dT%H:%M:%SZ")
        params.append((prefix, iso_ts))
        return
    params.append((prefix, str(value)))


def _convert_cw_scalar(field_name: str, text: str, parent_field: str = "") -> object:
    """Convert an XML scalar string into the typed JSON value expected by awsJson1_0."""
    if field_name in CW_BOOL_FIELDS:
        return text.strip().lower() == "true"
    if field_name in CW_INT_FIELDS:
        return int(text)
    if field_name in CW_FLOAT_FIELDS or (field_name == "Value" and parent_field == "MetricData"):
        return float(text)
    if field_name in CW_TIMESTAMP_FIELDS:
        normalized = text.strip().replace("Z", "+00:00")
        return datetime.fromisoformat(normalized).timestamp()
    return text


def _xml_element_to_json(
    elem: ET.Element, field_name: str, parent_field: str = "", is_list_item: bool = False
) -> object:
    """Convert a CloudWatch Query XML element into its awsJson1_0 representation."""
    children = list(elem)
    if not children:
        if not is_list_item and field_name in CW_LIST_FIELDS:
            return []
        if not is_list_item and field_name in CW_MAP_FIELDS:
            return {}
        return _convert_cw_scalar(field_name, elem.text or "", parent_field)

    child_names = [_strip_ns(child.tag) for child in children]
    if not is_list_item and field_name in CW_MAP_FIELDS and all(name == "entry" for name in child_names):
        mapped: dict[str, object] = {}
        for entry in children:
            key_text = ""
            val_elem = None
            for sub in entry:
                sub_name = _strip_ns(sub.tag)
                if sub_name == "key":
                    key_text = sub.text or ""
                elif sub_name == "value":
                    val_elem = sub
            if val_elem is not None:
                mapped[key_text] = _xml_element_to_json(val_elem, field_name, parent_field, True)
        return mapped

    if not is_list_item and field_name in CW_LIST_FIELDS and all(name == "member" for name in child_names):
        return [_xml_element_to_json(child, field_name, field_name, True) for child in children]

    result: dict[str, object] = {}
    for child in children:
        name = _strip_ns(child.tag)
        result[name] = _xml_element_to_json(child, name, field_name, False)
    return result


def translate_cw_json_to_query(operation: str, body: bytes, req_headers: dict[str, str]) -> tuple[bytes, dict[str, str]]:
    """Translate a CloudWatch awsJson1_0 request into an AWS Query request for LocalStack."""
    payload = json.loads(body.decode("utf-8")) if body.strip() else {}
    params: list[tuple[str, str]] = [
        ("Action", operation),
        ("Version", CLOUDWATCH_API_VERSION),
    ]
    _encode_cw_query_params(payload, "", params)
    query_body = urllib.parse.urlencode(params).encode("utf-8")

    out_headers = {
        k: v
        for k, v in req_headers.items()
        if k.lower() not in ("x-amz-target", "x-amzn-query-mode", "content-type", "content-length")
    }
    out_headers["Content-Type"] = "application/x-www-form-urlencoded; charset=utf-8"
    out_headers["Content-Length"] = str(len(query_body))
    return query_body, out_headers


def translate_cw_xml_to_json(status: int, xml_body: bytes, resp_headers: list[tuple[str, str]]) -> tuple[bytes, list[tuple[str, str]]]:
    """Translate a LocalStack CloudWatch Query XML response into awsJson1_0 JSON."""
    request_id = ""
    json_payload: object = {}

    if xml_body.strip():
        try:
            root = ET.fromstring(xml_body)
        except ET.ParseError:
            json_payload = {"__type": "InternalFailure", "message": xml_body.decode("utf-8", errors="replace")}
            root = None
        if root is not None and status >= 400:
            code = "InternalFailure"
            message = "CloudWatch error"
            for elem in root.iter():
                tag = _strip_ns(elem.tag)
                if tag == "Code" and elem.text:
                    code = elem.text
                elif tag == "Message" and elem.text:
                    message = elem.text
                elif tag == "RequestId" and elem.text:
                    request_id = elem.text
            json_payload = {"__type": code, "message": message}
        elif root is not None:
            result_elem = None
            for child in root:
                tag = _strip_ns(child.tag)
                if tag.endswith("Result"):
                    result_elem = child
                elif tag == "ResponseMetadata":
                    for meta in child:
                        if _strip_ns(meta.tag) == "RequestId" and meta.text:
                            request_id = meta.text
            if result_elem is not None:
                json_payload = _xml_element_to_json(result_elem, _strip_ns(result_elem.tag))

    json_body = json.dumps(json_payload).encode("utf-8")
    filtered_headers = [
        (k, v) for k, v in resp_headers if k.lower() not in ("content-type", "content-length")
    ]
    filtered_headers.append(("Content-Type", "application/x-amz-json-1.0"))
    if request_id:
        filtered_headers.append(("x-amzn-requestid", request_id))
    return json_body, filtered_headers


def detect_target_service(path: str, headers: dict[str, str]) -> str:
    """Determine whether a request belongs to Moto (rds/ecs/xray) or LocalStack."""
    auth_header = headers.get("Authorization", "")
    match = SIGV4_SERVICE_RE.search(auth_header)
    if match:
        return match.group(1)

    amz_target = headers.get("X-Amz-Target", "")
    if amz_target.startswith("AmazonEC2ContainerService"):
        return "ecs"

    if path.startswith(XRAY_PATHS):
        return "xray"

    return "localstack"


def read_chunked_body(rfile) -> bytes:
    """Decode an HTTP/1.1 chunked request body."""
    chunks: list[bytes] = []
    while True:
        size_line = rfile.readline()
        if not size_line:
            break
        chunk_size_str = size_line.split(b";", 1)[0].strip()
        chunk_size = int(chunk_size_str, 16)
        if chunk_size == 0:
            # Consume trailing headers/CRLF after final zero-size chunk
            while True:
                trailer = rfile.readline()
                if trailer in (b"", b"\r\n", b"\n"):
                    break
            break
        chunks.append(rfile.read(chunk_size))
        rfile.read(2)  # Consume CRLF after chunk payload
    return b"".join(chunks)


def is_moto_healthy() -> bool:
    """Check whether the Moto backend responds on /moto-api/."""
    conn = None
    try:
        conn = http.client.HTTPConnection(MOTO_HOST, MOTO_PORT, timeout=2)
        conn.request("GET", "/moto-api/")
        resp = conn.getresponse()
        resp.read()
        return resp.status < 500
    except OSError:
        return False
    finally:
        if conn is not None:
            conn.close()


class GatewayHandler(BaseHTTPRequestHandler):
    """Thread-safe HTTP proxy forwarding requests to LocalStack or Moto."""

    protocol_version = "HTTP/1.1"

    def log_message(self, format: str, *args) -> None:
        """Suppress noisy per-request access logs unless debugging is enabled."""
        if os.environ.get("DEBUG", "0") == "1":
            super().log_message(format, *args)

    def _read_request_body(self) -> bytes:
        transfer_encoding = self.headers.get("Transfer-Encoding", "").lower()
        if "chunked" in transfer_encoding:
            return read_chunked_body(self.rfile)
        content_length = self.headers.get("Content-Length")
        if content_length:
            return self.rfile.read(int(content_length))
        return b""

    def _forward(self, method: str) -> None:
        body = self._read_request_body()
        req_headers = {
            k: v
            for k, v in self.headers.items()
            if k.lower() not in HOP_BY_HOP_HEADERS and k.lower() != "content-length"
        }
        if body or method in ("POST", "PUT", "PATCH"):
            req_headers["Content-Length"] = str(len(body))

        parsed_path = urllib.parse.urlsplit(self.path).path
        amz_target = get_header(req_headers, "X-Amz-Target")
        cw_json_mode = method == "POST" and amz_target.startswith(CLOUDWATCH_JSON_PREFIX)
        if cw_json_mode:
            operation = amz_target[len(CLOUDWATCH_JSON_PREFIX) :]
            body, req_headers = translate_cw_json_to_query(operation, body, req_headers)
            target_host, target_port = LOCALSTACK_HOST, LOCALSTACK_PORT
            target_path = "/"
        else:
            target_path = self.path
            service = detect_target_service(parsed_path, req_headers)
            if service in MOTO_SERVICES:
                target_host, target_port = MOTO_HOST, MOTO_PORT
            else:
                target_host, target_port = LOCALSTACK_HOST, LOCALSTACK_PORT

        conn = None
        try:
            conn = http.client.HTTPConnection(target_host, target_port, timeout=60)
            conn.request(method, target_path, body=body if body else None, headers=req_headers)
            upstream = conn.getresponse()
            resp_body = b"" if method == "HEAD" else upstream.read()
            resp_headers = list(upstream.getheaders())
            status = upstream.status
        except OSError as exc:
            err = json.dumps({"error": f"Upstream {target_host}:{target_port} unavailable: {exc}"}).encode()
            self.send_response(502)
            self.send_header("Content-Type", "application/json")
            self.send_header("Content-Length", str(len(err)))
            self.end_headers()
            if method != "HEAD":
                self.wfile.write(err)
            return
        finally:
            if conn is not None:
                conn.close()

        if cw_json_mode:
            resp_body, resp_headers = translate_cw_xml_to_json(status, resp_body, resp_headers)

        # Enrich LocalStack health output with Moto-backed services when healthy
        if parsed_path == "/_localstack/health" and status == 200 and method == "GET":
            try:
                payload = json.loads(resp_body.decode("utf-8"))
                services = payload.get("services")
                if isinstance(services, dict) and is_moto_healthy():
                    for svc in ("rds", "ecs", "xray"):
                        services[svc] = "available"
                    resp_body = json.dumps(payload).encode("utf-8")
            except (UnicodeDecodeError, json.JSONDecodeError):
                pass

        self.send_response(status)
        for key, value in resp_headers:
            lower = key.lower()
            if lower in HOP_BY_HOP_HEADERS or lower in ("content-length", "server", "date"):
                continue
            self.send_header(key, value)
        if method != "HEAD":
            self.send_header("Content-Length", str(len(resp_body)))
        else:
            for key, value in resp_headers:
                if key.lower() == "content-length":
                    self.send_header("Content-Length", value)
                    break
        self.end_headers()
        if method != "HEAD" and resp_body:
            self.wfile.write(resp_body)

    def do_GET(self) -> None:
        self._forward("GET")

    def do_POST(self) -> None:
        self._forward("POST")

    def do_PUT(self) -> None:
        self._forward("PUT")

    def do_DELETE(self) -> None:
        self._forward("DELETE")

    def do_HEAD(self) -> None:
        self._forward("HEAD")

    def do_PATCH(self) -> None:
        self._forward("PATCH")

    def do_OPTIONS(self) -> None:
        self._forward("OPTIONS")


def main() -> None:
    server = ThreadingHTTPServer(("0.0.0.0", LISTEN_PORT), GatewayHandler)

    def handle_shutdown(_signum, _frame) -> None:
        server.server_close()
        sys.exit(0)

    signal.signal(signal.SIGTERM, handle_shutdown)
    signal.signal(signal.SIGINT, handle_shutdown)
    server.serve_forever()


if __name__ == "__main__":
    main()
