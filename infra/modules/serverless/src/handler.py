"""Minimal S3-triggered document processor Lambda handler for LocalStack."""

import json
import logging
import os

logger = logging.getLogger()
logger.setLevel(logging.INFO)


def lambda_handler(event: dict, context) -> dict:
    """Process S3 object-created notifications and emit structured trace logs."""
    records = event.get("Records", [])
    trace_id = os.environ.get("_X_AMZN_TRACE_ID", "unknown")
    processed = []

    for record in records:
        s3_info = record.get("s3", {})
        bucket = s3_info.get("bucket", {}).get("name", "unknown")
        key = s3_info.get("object", {}).get("key", "unknown")
        size = s3_info.get("object", {}).get("size", 0)
        processed.append({"bucket": bucket, "key": key, "size": size})

    logger.info(
        json.dumps(
            {
                "event": "document_processed",
                "trace_id": trace_id,
                "count": len(processed),
                "documents": processed,
            }
        )
    )

    return {
        "statusCode": 200,
        "body": json.dumps({"processed": len(processed), "documents": processed}),
    }
