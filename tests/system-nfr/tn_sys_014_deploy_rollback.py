"""TN-SYS-014 分离部署与脚本回滚验收核查脚本（SYS-NFR-014 / TASK-71303413）。

真实执行：
- 核查 deploy/ 编排与启动脚本、配置/密钥外置化与 .env.example；
- 解析 docker-compose.yml 并校验本地端口仅绑定 127.0.0.1；
- 真实运行 deploy/local 单元测试（标准库 unittest）；
- 若 docker CLI 可用则执行 `docker compose config` 语法验证；
- 复用 E 独立部署复现证据 tn-e-012.json；如 Docker daemon 不可用，如实记录容器化洁净部署/回滚演练阻塞项。
"""
from __future__ import annotations

import json
import os
import re
import subprocess
import sys
from datetime import datetime, timezone
from pathlib import Path

import yaml

ROOT = Path(__file__).resolve().parents[2]
EVID = Path(os.environ.get("SYS_NFR_EVIDENCE_DIR", "sys_nfr_evidence"))
EVID.mkdir(parents=True, exist_ok=True)
E_EVID = Path(os.environ.get("E_NFR_EVIDENCE_DIR", r"D:/Soft_Engineering/.qoder_state/e_nfr_evidence"))


def read(p: Path) -> str:
    return p.read_text(encoding="utf-8", errors="ignore")


def main():
    checks = []

    def add(item, status, detail, evidence=None):
        checks.append({"item": item, "status": status, "detail": detail, "evidence": evidence or []})

    compose = ROOT / "deploy/compose/docker-compose.yml"
    launcher = ROOT / "deploy/local/run.py"
    add("标准化部署资产（Compose + 一键本地启动器 + 部署/运维文档）",
        "passed" if compose.is_file() and launcher.is_file() and (ROOT / "deploy/local/README.md").is_file() else "failed",
        f"compose={compose.is_file()} run.py={launcher.is_file()} README={(ROOT / 'deploy/local/README.md').is_file()}",
        ["deploy/compose/docker-compose.yml", "deploy/local/run.py", "deploy/local/README.md"])

    ports_ok = False
    compose_detail = ""
    if compose.is_file():
        doc = yaml.safe_load(read(compose)) or {}
        services = doc.get("services") or {}
        host_ports = []
        for name, svc in services.items():
            for p in svc.get("ports", []) or []:
                host_ports.append(f"{name}:{p}")
        ports_ok = bool(host_ports) and all("127.0.0.1:" in str(p) for p in host_ports)
        compose_detail = f"services={list(services)} ports={host_ports}"
    add("Compose 基础服务编排且端口仅绑定本机回环", "passed" if ports_ok else "failed", compose_detail,
        ["deploy/compose/docker-compose.yml"])

    # 配置/密钥外置化
    env_files = [p for p in ROOT.rglob("*") if p.is_file() and p.name in {".env.example"}]
    secret_hits = []
    for p in (ROOT / "deploy").rglob("*"):
        if p.is_file() and p.suffix in {".py", ".yml", ".yaml", ".md", ".cmd", ".sh"}:
            t = read(p)
            if re.search(r"(?i)(password|secret)\s*=\s*['\"][A-Za-z0-9+/]{16,}['\"]", t):
                secret_hits.append(str(p.relative_to(ROOT)))
    add("环境差异与密钥通过环境变量/外部配置注入（无硬编码长密钥）",
        "passed" if env_files and not secret_hits else "failed",
        f"env_example={[str(p.relative_to(ROOT)) for p in env_files]} hardcoded_secret_files={secret_hits}",
        [str(p.relative_to(ROOT)) for p in env_files])

    # deploy/local 单元测试真实执行
    try:
        r = subprocess.run([sys.executable, "-m", "unittest", "discover", "-s", "deploy/local/tests", "-p", "test_*.py", "-v"],
                           cwd=ROOT, capture_output=True, text=True, timeout=120)
        tail = (r.stderr or r.stdout or "").strip().splitlines()[-3:]
        add("deploy/local 标准库单元测试", "passed" if r.returncode == 0 else "failed",
            f"exit={r.returncode} tail={' | '.join(tail)}", ["deploy/local/tests/test_launcher.py"])
    except Exception as exc:  # noqa: BLE001
        add("deploy/local 标准库单元测试", "failed", f"error={exc}", ["deploy/local/tests"])

    # docker compose 语法校验
    try:
        r = subprocess.run(["docker", "compose", "-f", "deploy/compose/docker-compose.yml", "config", "-q"],
                           cwd=ROOT, capture_output=True, text=True, timeout=60)
        add("docker compose 配置语法校验", "passed" if r.returncode == 0 else "failed",
            f"exit={r.returncode} stderr={(r.stderr or '').strip()[:200]}", ["deploy/compose/docker-compose.yml"])
    except Exception as exc:  # noqa: BLE001
        add("docker compose 配置语法校验", "not_executed", f"docker CLI 不可用: {exc}")

    # Docker daemon 状态
    try:
        r = subprocess.run(["docker", "info", "--format", "{{.ServerVersion}}"], capture_output=True, text=True, timeout=20)
        daemon_ok = r.returncode == 0
        daemon_detail = (r.stdout or r.stderr or "").strip()[:160]
    except Exception as exc:  # noqa: BLE001
        daemon_ok, daemon_detail = False, str(exc)
    add("Docker daemon 可用性（容器化洁净环境部署前置）", "passed" if daemon_ok else "not_executed",
        f"daemon_available={daemon_ok} detail={daemon_detail}")

    # 复用独立部署复现证据
    te = E_EVID / "tn-e-012.json"
    if te.exists():
        d = json.loads(read(te))
        add("治理服务独立 MySQL 库 + 迁移 + JAR 部署复现（/health 与关键接口校验）",
            "passed" if d.get("passed") else "failed",
            f"checks={len(d.get('checks', []))} passed={d.get('passed')} jarSha256={d.get('artifact', {}).get('jarSha256')}",
            [str(te)])
    else:
        add("治理服务独立 MySQL 库 + 迁移 + JAR 部署复现", "not_executed", f"未找到 {te}")

    # 版本回滚演练
    add("洁净环境容器化全栈部署 + 版本回滚演练", "not_executed",
        f"docker daemon 可用={daemon_ok}；但本次未执行 deploy/local 全栈 6 单元启动（需云端识别 SSH 授权与端口/时间窗协调），"
        "deploy/scripts/README.md 明确正式构建/备份恢复/发布回滚脚本尚未实施；已完成 compose 语法、配置外置化、启动器 8 项单测与 E 独立部署复现核查，"
        "版本回滚演练需在完整容器化环境补做",
        ["deploy/local/README.md", "deploy/scripts/README.md", "deploy/compose/README.md"])

    counts = {k: sum(1 for c in checks if c["status"] == k) for k in ("passed", "failed", "not_executed")}
    report = {
        "testId": "TN-SYS-014",
        "taskId": "TASK-71303413",
        "storyId": 71303412,
        "executedAt": datetime.now(timezone.utc).isoformat(),
        "checks": checks,
        "summary": counts,
        "acceptancePassed": counts["failed"] == 0 and counts["not_executed"] == 0,
        "blockers": [f"{c['item']}: {c['detail']}" for c in checks if c["status"] != "passed"],
    }
    out = EVID / "tn-sys-014.json"
    out.write_text(json.dumps(report, ensure_ascii=False, indent=2), encoding="utf-8")
    print(f"TN-SYS-014 checks={len(checks)} summary={counts} acceptancePassed={report['acceptancePassed']} -> {out}")
    sys.exit(0)


if __name__ == "__main__":
    main()
