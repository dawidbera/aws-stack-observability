"""Lightweight HTTP gateway routing AWS API requests between LocalStack Community and Moto.

LocalStack Community edition serves S3, Lambda, CloudWatch, Logs, SNS, SQS, IAM, STS, and EC2,
while open-source Moto serves RDS, ECS, and X-Ray on the same unified endpoint (:4566).
"""

import http.client
import json
import os
import re
import signal
import sys
import urllib.parse
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer

LOCALSTACK_HOST = os.environ.get("LOCALSTACK_HOST", "localstack")
LOCALSTACK_PORT = int(os.environ.get("LOCALSTACK_PORT", "4566"))
MOTO_HOST = os.environ.get("MOTO_HOST", "moto")
MOTO_PORT = int(os.environ.get("MOTO_PORT", "5000"))
LISTEN_PORT = int(os.environ.get("GATEWAY_PORT", "4566"))

MOTO_SERVICES = {"rds", "ecs", "xray"}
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
        service = detect_target_service(parsed_path, req_headers)
        if service in MOTO_SERVICES:
            target_host, target_port = MOTO_HOST, MOTO_PORT
        else:
            target_host, target_port = LOCALSTACK_HOST, LOCALSTACK_PORT

        conn = None
        try:
            conn = http.client.HTTPConnection(target_host, target_port, timeout=60)
            conn.request(method, self.path, body=body if body else None, headers=req_headers)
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
