"""Local cloud demo settings. No secrets or private assets belong in the repository."""

import os
import shutil
from pathlib import Path

HERE = Path(__file__).resolve().parent
ROOT = HERE.parents[1]
REMOTE = ROOT / "services/monitor-service/remote"
MODE = "ecs"
LIVE = MODE == "ecs"
COMPUTE = "ECS" if LIVE else "RECORDED"

MYSQL_HOST = os.environ.get("LOCAL_MYSQL_HOST", "127.0.0.1")
MYSQL_PORT = int(os.environ.get("LOCAL_MYSQL_PORT", "13306"))
MYSQL_ADMIN_USER = os.environ.get("LOCAL_MYSQL_ADMIN_USER", "root")
MYSQL_ADMIN_PASSWORD = os.environ.get("LOCAL_MYSQL_ROOT_PASSWORD", "campus_local_root")
REDIS_PORT = int(os.environ.get("LOCAL_REDIS_PORT", "16379"))
REDIS_PASSWORD = os.environ.get("LOCAL_REDIS_PASSWORD", "campus_local_redis")
KAFKA_PORT = int(os.environ.get("LOCAL_KAFKA_PORT", "19092"))
KAFKA_BOOTSTRAP = os.environ.get("LOCAL_KAFKA_BOOTSTRAP", f"127.0.0.1:{KAFKA_PORT}")


def _java():
    if os.environ.get("JAVA_HOME"):
        candidate = Path(os.environ["JAVA_HOME"]) / "bin" / ("java.exe" if os.name == "nt" else "java")
        if candidate.is_file():
            return candidate
    found = shutil.which("java")
    if not found:
        raise RuntimeError("未找到 Java 21，请设置 JAVA_HOME 或把 java 加入 PATH。")
    return Path(found)


JAVA = _java()


def identity() -> Path:
    value = os.environ.get("KZ_SSH_IDENTITY")
    if not value and (HERE / "identity-path.txt").is_file():
        value = (HERE / "identity-path.txt").read_text(encoding="utf-8-sig").strip().strip('"')
    return Path(os.path.expandvars(value)).expanduser().resolve() if value else (Path.home() / ".ssh" / "id_ed25519")


def ensure_may_reset(existing: list[str], allow_reset: bool) -> None:
    if existing and not allow_reset:
        raise RuntimeError(
            "检测到已有联调数据库 " + ",".join(existing) + "；请先执行 python deploy/local/run.py reset 清空后再启动。"
        )


def check() -> None:
    if not (ROOT / "frontend" / "dist" / "index.html").is_file():
        raise RuntimeError("缺少 frontend/dist/index.html，请先执行 npm ci && npm run build。")
    for name in ("bindings.json", "endpoint.json", "host.pub"):
        if not (REMOTE / name).is_file():
            raise RuntimeError("缺少云端连接文件 services/monitor-service/remote/" + name)
    if not identity().is_file():
        raise RuntimeError("未找到本机 SSH 私钥，请生成/配置 KZ_SSH_IDENTITY。")
