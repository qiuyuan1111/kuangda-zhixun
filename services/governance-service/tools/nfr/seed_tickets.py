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


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--db", default="campus_governance_nfr")
    parser.add_argument("--count", type=int, default=10000)
    parser.add_argument("--events", type=int, default=1000)
    parser.add_argument("--clear", action="store_true")
    args = parser.parse_args()

    host = os.environ.get("MYSQL_HOST", "127.0.0.1")
    port = os.environ.get("MYSQL_PORT", "13306")
    user = os.environ.get("MYSQL_ADMIN_USER", "local_setup")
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

    with tempfile.NamedTemporaryFile("w", suffix=".sql", delete=False, encoding="utf-8") as fh:
        sql_path = fh.name
        fh.write(f"USE {args.db};\n")
        if args.clear:
            for table in ["report_snapshot", "report_task", "health_event_log", "health_event",
                          "outbox_event", "restriction_snapshot_state", "seat_restriction_case",
                          "seat_restriction", "ticket_evidence", "ticket_layout_mapping",
                          "ticket_transfer", "ticket_relation", "ticket_audit_log",
                          "feedback_ticket", "idempotency_record"]:
                fh.write(f"DELETE FROM {table};\n")
        fh.write("START TRANSACTION;\n")
        batch = 500
        for start in range(0, args.count, batch):
            values = []
            for i in range(start, min(args.count, start + batch)):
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
            fh.write(
                "INSERT INTO feedback_ticket (ticket_no,student_id,room_id,layout_version,pos_id,problem_type,"
                "description,ticket_status,observed_at,source,created_at,updated_at,version,trace_id) VALUES "
                + ",".join(values) + ";\n"
            )
        for start in range(0, args.events, batch):
            values = []
            for i in range(start, min(args.events, start + batch)):
                ts = (base + timedelta(seconds=i)).strftime("%Y-%m-%d %H:%M:%S.000")
                status = "OPEN" if i % 2 == 0 else "RECOVERED"
                recovered = "NULL" if i % 2 == 0 else f"'{ts}'"
                values.append(
                    f"('HE-NFR-{i:06d}','{sources[i % 2]}','{health_types[i % 5]}','scope:nfr:{i}',"
                    f"'{{\"index\":{i}}}','{rooms[i % len(rooms)]}','ERROR','{status}','{ts}','{ts}','{ts}',"
                    f"{recovered},UUID(),1)"
                )
            fh.write(
                "INSERT INTO health_event (event_id,source_module,health_type,scope_key,scope,room_id,severity,status,"
                "occurred_at,detected_at,last_valid_at,recovered_at,trace_id,version) VALUES "
                + ",".join(values) + ";\n"
            )
        fh.write("COMMIT;\n")

    cmd = [MYSQL, f"-h{host}", f"-P{port}", f"-u{user}", "--default-character-set=utf8mb4", args.db]
    with open(sql_path, "rb") as fh:
        r = subprocess.run(cmd, stdin=fh, env=env, capture_output=True)
    os.unlink(sql_path)
    if r.returncode != 0:
        print("seed failed:", r.stderr.decode("utf-8", "ignore")[:1000], file=sys.stderr)
        sys.exit(1)
    print(f"seeded {args.count} tickets and {args.events} health events into {args.db}")


if __name__ == "__main__":
    main()
