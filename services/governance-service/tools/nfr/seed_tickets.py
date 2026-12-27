"""Seed NFR MySQL database with a 10000-ticket base via mysql CLI.

Usage:
  python seed_tickets.py --db campus_governance_nfr --count 10000 [--events 1000]
Environment:
  MYSQL_HOST, MYSQL_PORT (defaults 127.0.0.1, 13306)
  MYSQL_ADMIN_USER (default local_setup), MYSQL_ADMIN_PWD (required)
"""
from __future__ import annotations

import argparse
import os
import subprocess
import sys
import tempfile
from datetime import datetime, timedelta, timezone

MYSQL = os.environ.get("MYSQL_BIN", r"C:\Program Files\MySQL\MySQL Server 8.0\bin\mysql.exe")
DEFAULT_DB = "campus_governance_nfr"
DEFAULT_COUNT = 10000
DEFAULT_EVENTS = 1000
DEFAULT_HOST = "127.0.0.1"
DEFAULT_PORT = "13306"
DEFAULT_USER = "local_setup"
BATCH_SIZE = 500
ERROR_PREVIEW_LENGTH = 1000


def main() -> None:
    """Generate batched SQL and import it into the target NFR MySQL schema."""
    parser = argparse.ArgumentParser()
    parser.add_argument("--db", default=DEFAULT_DB)
    parser.add_argument("--count", type=int, default=DEFAULT_COUNT)
    parser.add_argument("--events", type=int, default=DEFAULT_EVENTS)
    parser.add_argument("--clear", action="store_true")
    args = parser.parse_args()

    host = os.environ.get("MYSQL_HOST", DEFAULT_HOST)
    port = os.environ.get("MYSQL_PORT", DEFAULT_PORT)
    user = os.environ.get("MYSQL_ADMIN_USER", DEFAULT_USER)
    password = os.environ.get("MYSQL_ADMIN_PWD")
    if not password:
        print("MYSQL_ADMIN_PWD is required", file=sys.stderr)
        sys.exit(2)

    env = os.environ.copy()
    env["MYSQL_PWD"] = password
    base = datetime(2026, 12, 16, 0, 0, 0, tzinfo=timezone.utc)
    rooms = ["B2-A302", "B2-A303", "B1-A101", "B3-B102", "B4-C104"]
    types = ["DAMAGED", "FACILITY", "STATE_MISMATCH"]
    statuses = ["PENDING", "PROCESSING", "REPAIRED", "MANUAL_REVIEW"]
    sources = ["A", "B"]
    health_types = ["EXPIRED", "FETCH_FAILED", "PAUSED", "STREAM_LOST", "INFERENCE_FAILED"]
    clear_tables = [
        "report_snapshot", "report_task", "health_event_log", "health_event",
        "outbox_event", "restriction_snapshot_state", "seat_restriction_case",
        "seat_restriction", "ticket_evidence", "ticket_layout_mapping",
        "ticket_transfer", "ticket_relation", "ticket_audit_log",
        "feedback_ticket", "idempotency_record",
    ]

    with tempfile.NamedTemporaryFile("w", suffix=".sql", delete=False, encoding="utf-8") as handle:
        sql_path = handle.name
        handle.write(f"USE {args.db};\n")
        if args.clear:
            for table in clear_tables:
                handle.write(f"DELETE FROM {table};\n")
        handle.write("START TRANSACTION;\n")
        for start in range(0, args.count, BATCH_SIZE):
            values = []
            for i in range(start, min(args.count, start + BATCH_SIZE)):
                ts = (base + timedelta(seconds=i)).strftime("%Y-%m-%d %H:%M:%S.000")
                ticket_no = f"FB-20261216-{700000 + i:016d}"
                room = rooms[i % len(rooms)]
                ptype = types[i % len(types)]
                status = statuses[i % len(statuses)]
                desc = f"NFR 压测基数工单-{i}".replace("'", "")
                values.append(
                    f"('{ticket_no}','stu-nfr','{room}',1,'P-{i % 100}','{ptype}','{desc}',"
                    f"'{status}','{ts}','SIMULATED','{ts}','{ts}',1,UUID())"
                )
            handle.write(
                "INSERT INTO feedback_ticket (ticket_no,student_id,room_id,layout_version,pos_id,"
                "problem_type,description,ticket_status,observed_at,source,created_at,updated_at,"
                "version,trace_id) VALUES " + ",".join(values) + ";\n"
            )
        for start in range(0, args.events, BATCH_SIZE):
            values = []
            for i in range(start, min(args.events, start + BATCH_SIZE)):
                ts = (base + timedelta(seconds=i)).strftime("%Y-%m-%d %H:%M:%S.000")
                status = "OPEN" if i % 2 == 0 else "RECOVERED"
                recovered = "NULL" if i % 2 == 0 else f"'{ts}'"
                values.append(
                    f"('HE-NFR-{i:06d}','{sources[i % 2]}','{health_types[i % 5]}','scope:nfr:{i}',"
                    f"'{{\"index\":{i}}}','{rooms[i % len(rooms)]}','ERROR',"
                    f"'{status}','{ts}','{ts}',"
                    f"'{ts}',{recovered},UUID(),1)"
                )
            handle.write(
                "INSERT INTO health_event (event_id,source_module,health_type,scope_key,scope,"
                "room_id,severity,status,occurred_at,detected_at,last_valid_at,recovered_at,"
                "trace_id,version) VALUES " + ",".join(values) + ";\n"
            )
        handle.write("COMMIT;\n")

    cmd = [MYSQL, f"-h{host}", f"-P{port}", f"-u{user}", "--default-character-set=utf8mb4", args.db]
    with open(sql_path, "rb") as handle:
        result = subprocess.run(cmd, stdin=handle, env=env, capture_output=True)
    os.unlink(sql_path)
    if result.returncode != 0:
        print(
            "seed failed:",
            result.stderr.decode("utf-8", "ignore")[:ERROR_PREVIEW_LENGTH],
            file=sys.stderr,
        )
        sys.exit(1)
    print(f"seeded {args.count} tickets and {args.events} health events into {args.db}")


if __name__ == "__main__":
    main()
