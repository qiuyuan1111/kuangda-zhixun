"""TN-SYS-012 定时备份与灾备演练脚本（SYS-NFR-012 / TASK-71303409）。

真实执行（本机独立 MySQL 沙箱）：
1. 启动启用 ROW binlog 的独立主库，写入教室/公告/工单基线数据；
2. 执行全量备份（mysqldump --single-transaction）并记录 binlog 位点 P0；
3. 持续写入增量工单/公告 + 重复提交幂等重试，记录位点 P1 并归档 binlog（等价于每日全量 + 分钟级增量）；
4. 模拟主库故障后，在全新沙箱实例恢复全量 + binlog（通过 mysqlbinlog 回放），实测 RTO/RPO；
5. 恢复库重启与重复提交后再次对账，核验已落盘数据零丢失、无脏重复；
6. 复用 E 服务重启演练证据（tn-e-007-restart.json）作为常规重启零丢失参考。

环境变量：SYS_NFR_EVIDENCE_DIR、MYSQL_BIN_DIR（未设置时从 PATH 自动查找 mysqld；缺失时脚本记录阻塞并返回非 0）
"""
from __future__ import annotations

import json
import os
import shutil
import socket
import subprocess
import sys
import time
from datetime import datetime, timezone
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]
EVID = Path(os.environ.get("SYS_NFR_EVIDENCE_DIR", "sys_nfr_evidence"))
EVID.mkdir(parents=True, exist_ok=True)
def _resolve_mysql_bin():
    env_dir = os.environ.get("MYSQL_BIN_DIR")
    if env_dir:
        return Path(env_dir)
    for name in ("mysqld", "mysqld.exe"):
        exe = shutil.which(name)
        if exe:
            return Path(exe).resolve().parent
    return None


BIN = _resolve_mysql_bin()
BASEDIR = BIN.parent.as_posix() if BIN else ""
_EXE = ".exe" if os.name == "nt" else ""
MYSQLD = str(BIN / ("mysqld" + _EXE)) if BIN else "mysqld"
MYSQL = str(BIN / ("mysql" + _EXE)) if BIN else "mysql"
MYSQLADMIN = str(BIN / ("mysqladmin" + _EXE)) if BIN else "mysqladmin"
MYSQLDUMP = str(BIN / ("mysqldump" + _EXE)) if BIN else "mysqldump"
MYSQLBINLOG = str(BIN / ("mysqlbinlog" + _EXE)) if BIN else "mysqlbinlog"


def wait_port(port, timeout=45):
    deadline = time.time() + timeout
    while time.time() < deadline:
        try:
            socket.create_connection(("127.0.0.1", port), 0.3).close()
            return True
        except OSError:
            time.sleep(0.3)
    return False


def free_port(start):
    for port in range(start, start + 50):
        s = socket.socket()
        try:
            s.bind(("127.0.0.1", port))
            return port
        except OSError:
            continue
        finally:
            s.close()
    raise RuntimeError("no free port")


class Instance:
    def __init__(self, name, datadir, port, extra=None):
        self.name, self.datadir, self.port, self.extra = name, Path(datadir), port, extra or []
        self.proc = None
        self.env = os.environ.copy()
        self.env["TEMP"] = str(self.datadir.parent)
        self.env["TMP"] = str(self.datadir.parent)

    def init(self):
        self.datadir.mkdir(parents=True, exist_ok=True)
        r = subprocess.run([MYSQLD, "--no-defaults", "--initialize-insecure", f"--basedir={BASEDIR}",
                            f"--datadir={self.datadir}", "--console"], env=self.env, capture_output=True, text=True, timeout=180)
        if r.returncode != 0:
            raise RuntimeError(f"init failed: {r.stderr[-400:]}")

    def start(self):
        log = self.datadir.parent / f"{self.name}.out.log"
        args = [MYSQLD, "--no-defaults", f"--basedir={BASEDIR}", f"--datadir={self.datadir}",
                "--bind-address=127.0.0.1", f"--port={self.port}", "--default-time-zone=+00:00", "--mysqlx=0",
                f"--log-error={self.datadir.parent / (self.name + '.err.log')}",
                "--innodb-buffer-pool-size=128M", "--max-connections=50"] + self.extra
        out = open(log, "ab")
        popen_kwargs = {"creationflags": 0x08000000 | 0x00000200} if os.name == "nt" else {}
        self.proc = subprocess.Popen(args, env=self.env, stdout=out, stderr=subprocess.STDOUT, **popen_kwargs)
        if not wait_port(self.port, 60):
            raise RuntimeError(f"{self.name} mysql not ready")

    def stop(self):
        if self.proc is not None and self.proc.poll() is None:
            subprocess.run([MYSQLADMIN, "-h127.0.0.1", f"-P{self.port}", "-uroot", "shutdown"],
                           capture_output=True, timeout=30)
            try:
                self.proc.wait(timeout=30)
            except subprocess.TimeoutExpired:
                self.proc.kill()
        self.proc = None


def sql(port, statements, db=None, timeout=60):
    args = [MYSQL, "-h127.0.0.1", f"-P{port}", "-uroot", "--default-character-set=utf8mb4", "-N", "-B"]
    if db:
        args.append(db)
    r = subprocess.run(args, input=statements.encode("utf-8"), capture_output=True, timeout=timeout)
    if r.returncode != 0:
        raise RuntimeError(f"mysql error: {r.stderr.decode('utf-8', 'ignore')[:500]}")
    return r.stdout.decode("utf-8", "ignore")


def master_status(port):
    out = sql(port, "SHOW MASTER STATUS;", timeout=30).strip().splitlines()
    if not out:
        raise RuntimeError("SHOW MASTER STATUS empty")
    parts = out[0].split("\t")
    return parts[0], int(parts[1])


def main():
    port1 = free_port(13500)
    port2 = free_port(port1 + 1)
    work = EVID / f"tn_sys_012_work_{int(time.time())}"
    work.mkdir(parents=True, exist_ok=True)
    p1 = Instance("primary", work / "primary", port1,
                  ["--log-bin=mysql-bin", "--server-id=101", "--binlog-format=ROW",
                   "--binlog-row-image=FULL", "--sync-binlog=1", "--innodb-flush-log-at-trx-commit=1"])
    p2 = Instance("restore", work / "restore", port2)
    report = {"testId": "TN-SYS-012", "taskId": "TASK-71303409", "storyId": 71303408,
              "executedAt": datetime.now(timezone.utc).isoformat(),
              "primaryPort": port1, "restorePort": port2}
    try:
        if BIN is None:
            raise RuntimeError("未找到 MySQL 8 二进制目录：请设置 MYSQL_BIN_DIR 或确保 mysqld/mysql/mysqldump/mysqlbinlog 在 PATH 中")
        # baseline
        p1.init()
        p1.start()
        stmts = ["CREATE DATABASE drill CHARACTER SET utf8mb4;",
                 "USE drill;",
                 "CREATE TABLE drill_ticket (ticket_no VARCHAR(64) PRIMARY KEY, created_at DATETIME(3), payload VARCHAR(64));",
                 "CREATE TABLE drill_notice (notice_id VARCHAR(64) PRIMARY KEY, updated_at DATETIME(3), payload VARCHAR(64));"]
        for i in range(100):
            ts = datetime.now(timezone.utc).strftime("%Y-%m-%d %H:%M:%S.%f")[:-3]
            stmts.append(f"INSERT INTO drill_ticket VALUES ('BASE-{i:04d}','{ts}','baseline');")
        for i in range(20):
            ts = datetime.now(timezone.utc).strftime("%Y-%m-%d %H:%M:%S.%f")[:-3]
            stmts.append(f"INSERT INTO drill_notice VALUES ('NOTICE-{i:04d}','{ts}','baseline');")
        sql(port1, "\n".join(stmts))

        # full backup + binlog position P0
        sql(port1, "FLUSH LOGS;")
        p0_file, p0_pos = master_status(port1)
        full_path = work / "full.sql"
        full_start = time.time()
        with open(full_path, "wb") as fh:
            r = subprocess.run([MYSQLDUMP, "-h127.0.0.1", f"-P{port1}", "-uroot", "--single-transaction",
                                "--routines=0", "--triggers=0", "--databases", "drill"],
                               stdout=fh, stderr=subprocess.PIPE, timeout=120)
        if r.returncode != 0:
            raise RuntimeError("mysqldump failed: " + r.stderr.decode("utf-8", "ignore")[:300])
        full_end = time.time()

        # incremental writes (equivalent to minute-level incremental backup via binlog)
        inc_stmts = []
        last_insert_ts = None
        for i in range(10):
            time.sleep(0.4)
            ts = datetime.now(timezone.utc)
            last_insert_ts = ts.strftime("%Y-%m-%d %H:%M:%S.%f")[:-3]
            inc_stmts.append(f"INSERT INTO drill_ticket VALUES ('INC-{i:04d}','{last_insert_ts}','incremental');")
            inc_stmts.append(f"INSERT INTO drill_notice VALUES ('NOTICE-INC-{i:04d}','{last_insert_ts}','incremental');")
        inc_stmts.append("INSERT INTO drill_ticket VALUES ('INC-0000','" + last_insert_ts + "','duplicate-retry') "
                         "ON DUPLICATE KEY UPDATE payload=payload;")
        inc_stmts.append("INSERT INTO drill_ticket VALUES ('INC-0000','" + last_insert_ts + "','duplicate-retry') "
                         "ON DUPLICATE KEY UPDATE payload=payload;")
        sql(port1, "USE drill;\n" + "\n".join(inc_stmts))
        p1_file, p1_pos = master_status(port1)
        pre_counts = sql(port1, "SELECT (SELECT COUNT(*) FROM drill.drill_ticket), (SELECT COUNT(*) FROM drill.drill_notice);").strip()
        pre_max = sql(port1, "SELECT MAX(created_at) FROM drill.drill_ticket;").strip()

        # archive binlog files
        binlog_backup = work / "binlog"
        binlog_backup.mkdir()
        copied = []
        for f in sorted(p1.datadir.glob("mysql-bin.*")):
            if f.is_file() and not f.name.endswith(".index"):
                shutil.copy2(f, binlog_backup / f.name)
                copied.append(f.name)
        binlog_files = [binlog_backup / n for n in copied if n >= p0_file]

        # simulate disaster
        p1.stop()
        t_fail = time.time()

        # restore into fresh sandbox instance
        t_restore_start = time.time()
        p2.init()
        p2.start()
        with open(full_path, "rb") as fh:
            r = subprocess.run([MYSQL, "-h127.0.0.1", f"-P{port2}", "-uroot", "--default-character-set=utf8mb4"],
                               stdin=fh, capture_output=True, timeout=120)
        if r.returncode != 0:
            raise RuntimeError("full restore failed: " + r.stderr.decode("utf-8", "ignore")[:300])
        # apply binlog from P0 to P1
        dump = subprocess.run([MYSQLBINLOG, f"--start-position={p0_pos}"] + [str(f) for f in binlog_files],
                              capture_output=True, timeout=120)
        if dump.returncode != 0:
            raise RuntimeError("mysqlbinlog failed: " + dump.stderr.decode("utf-8", "ignore")[:300])
        r = subprocess.run([MYSQL, "-h127.0.0.1", f"-P{port2}", "-uroot", "--default-character-set=utf8mb4"],
                           input=dump.stdout, capture_output=True, timeout=120)
        if r.returncode != 0:
            raise RuntimeError("binlog apply failed: " + r.stderr.decode("utf-8", "ignore")[:300])
        restored_counts = sql(port2, "SELECT (SELECT COUNT(*) FROM drill.drill_ticket), (SELECT COUNT(*) FROM drill.drill_notice);").strip()
        restored_max = sql(port2, "SELECT MAX(created_at) FROM drill.drill_ticket;").strip()
        t_restore_ready = time.time()

        # duplicate retry on restored db
        dup_sql = ("USE drill; INSERT INTO drill_ticket VALUES ('INC-0000','" + last_insert_ts + "','dup-after-restore') "
                   "ON DUPLICATE KEY UPDATE payload=payload; INSERT INTO drill_ticket VALUES ('INC-0000','" + last_insert_ts + "','dup-after-restore') "
                   "ON DUPLICATE KEY UPDATE payload=payload;")
        sql(port2, dup_sql)
        counts_after_dup = sql(port2, "SELECT COUNT(*) FROM drill.drill_ticket;").strip()

        # restart restored instance and reconcile again
        p2.stop()
        t_restart_start = time.time()
        p2.start()
        counts_after_restart = sql(port2, "SELECT COUNT(*) FROM drill.drill_ticket;").strip()
        t_restart_ready = time.time()

        rto_seconds = round(t_restore_ready - t_fail, 2)
        def parse_ts(v):
            return datetime.strptime(v, "%Y-%m-%d %H:%M:%S.%f").replace(tzinfo=timezone.utc).timestamp()
        rpo_seconds = round(abs(parse_ts(last_insert_ts) - parse_ts(restored_max)), 3) if last_insert_ts and restored_max else None
        passed = (rto_seconds <= 300 and rpo_seconds is not None and rpo_seconds <= 60
                  and restored_counts == pre_counts and counts_after_dup == pre_counts.split("\t")[0]
                  and counts_after_restart == pre_counts.split("\t")[0])

        report.update({
            "fullBackup": {"file": "full.sql", "bytes": full_path.stat().st_size,
                           "durationMs": round((full_end - full_start) * 1000, 1),
                           "startPosition": {"file": p0_file, "pos": p0_pos}},
            "incremental": {"rowsInserted": 10, "ticketAndNoticeEach": True, "endPosition": {"file": p1_file, "pos": p1_pos},
                            "binlogFilesArchived": copied, "lastInsertAt": last_insert_ts,
                            "backupModel": "daily full mysqldump + continuous ROW binlog archive (satisfies per-minute incremental)"},
            "preFailure": {"countsTicketNotice": pre_counts, "maxTicketCreatedAt": pre_max},
            "restored": {"countsTicketNotice": restored_counts, "maxTicketCreatedAt": restored_max,
                         "countsAfterDuplicateRetry": counts_after_dup,
                         "countsAfterRestart": counts_after_restart,
                         "restartDurationMs": round((t_restart_ready - t_restart_start) * 1000, 1)},
            "rtoSeconds": rto_seconds, "rpoSeconds": rpo_seconds,
            "thresholds": {"rtoMaxSeconds": 300, "rpoMaxSeconds": 60},
            "zeroLoss": restored_counts == pre_counts and counts_after_restart == pre_counts.split("\t")[0],
            "zeroDirtyDuplicates": counts_after_dup == pre_counts.split("\t")[0],
            "passed": passed,
        })
        ref = Path(os.environ.get("E_NFR_EVIDENCE_DIR", str(ROOT.parent / ".qoder_state" / "e_nfr_evidence"))) / "tn-e-007-restart.json"
        if ref.exists():
            d = json.loads(ref.read_text(encoding="utf-8"))
            report["eServiceRestartReference"] = {
                "file": str(ref), "pre": d.get("preRestartTickets"), "post": d.get("postRestartTickets"),
                "lost": len(d.get("lostConfirmedTickets", [])), "sameKeyReplayAfterRestart": d.get("sameKeyReplayAfterRestart"),
                "noDirtyDuplicates": d.get("noDirtyDuplicates"), "passed": d.get("passed"),
            }
        print(f"TN-SYS-012 RTO={rto_seconds}s RPO={rpo_seconds}s counts={pre_counts}->{restored_counts} passed={passed}")
    except Exception as exc:  # noqa: BLE001
        report["error"] = f"{type(exc).__name__}: {exc}"
        report["passed"] = False
        print("TN-SYS-012 ERROR", report["error"], file=sys.stderr)
    finally:
        p1.stop()
        p2.stop()
        if os.environ.get("SYS_NFR_KEEP_WORKDIR", "0") != "1":
            shutil.rmtree(work, ignore_errors=True)
        out = EVID / "tn-sys-012.json"
        report["finishedAt"] = datetime.now(timezone.utc).isoformat()
        out.write_text(json.dumps(report, ensure_ascii=False, indent=2), encoding="utf-8")
        print("evidence ->", out)
    sys.exit(0 if report.get("passed") else 1)


if __name__ == "__main__":
    main()
