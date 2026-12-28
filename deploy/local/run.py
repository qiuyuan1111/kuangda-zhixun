"""Local integration runner backed by Docker Compose and the remote B gateway."""

from __future__ import annotations

import hashlib
import json
import os
import shutil
import socket
import subprocess as sp
import sys
import time
import urllib.request
from pathlib import Path

HERE = Path(__file__).resolve().parent
ROOT = HERE.parents[1]
COMPOSE = ROOT / "deploy" / "compose" / "docker-compose.yml"


def load_dotenv(path: Path) -> None:
    """Load simple KEY=VALUE pairs from the repo .env without overriding shell values."""
    if not path.is_file():
        return
    for raw in path.read_text(encoding="utf-8-sig").splitlines():
        line = raw.strip()
        if not line or line.startswith("#") or "=" not in line:
            continue
        key, value = line.split("=", 1)
        key = key.strip()
        if key.startswith("export "):
            key = key[7:].strip()
        value = value.strip()
        if len(value) >= 2 and value[0] == value[-1] and value[0] in "\"'":
            value = value[1:-1]
        elif " #" in value:
            value = value.split(" #", 1)[0].rstrip()
        if key and value and key not in os.environ:
            os.environ[key] = value


def env_port(name: str, default: int) -> int:
    """Read a positive port from the environment, falling back on empty/invalid values."""
    raw = os.environ.get(name, "").strip()
    if not raw:
        return default
    try:
        value = int(raw)
    except ValueError:
        return default
    return value if value > 0 else default


URL = "http://127.0.0.1:5396/"
REMOTE = ROOT / "services" / "monitor-service" / "remote"
PROJECT = "campus-local-" + hashlib.sha1(str(ROOT.resolve()).encode("utf-8")).hexdigest()[:8]


def say(message: str) -> None:
    print(message, flush=True)


def status():
    try:
        with urllib.request.urlopen(URL + "local/status", timeout=2) as response:
            body = json.loads(response.read())
        if body.get("classroom") == "KZ-TEN":
            active = json.loads((HERE / "active.json").read_text(encoding="utf-8"))
            if active.get("run") == body.get("run"):
                return body
    except (OSError, ValueError, KeyError):
        pass
    return None


def running(pid: int) -> bool:
    if os.name == "nt":
        import ctypes

        kernel = ctypes.WinDLL("kernel32", use_last_error=True)
        kernel.OpenProcess.restype = ctypes.c_void_p
        handle = kernel.OpenProcess(0x00100000, False, pid)
        if not handle:
            return False
        try:
            return kernel.WaitForSingleObject(ctypes.c_void_p(handle), 0) == 258
        finally:
            kernel.CloseHandle(ctypes.c_void_p(handle))
    try:
        os.kill(pid, 0)
    except ProcessLookupError:
        return False
    except PermissionError:
        return True
    return True


def parse_java_major(output: str) -> int | None:
    import re

    match = re.search(r'version "([0-9]+)', output)
    return int(match.group(1)) if match else None


def java_version_ok(java_home: str) -> bool:
    executable = Path(java_home) / "bin" / ("java.exe" if os.name == "nt" else "java")
    if not executable.is_file():
        return False
    try:
        result = sp.run([str(executable), "-version"], capture_output=True, text=True, timeout=10)
    except (OSError, sp.TimeoutExpired):
        return False
    major = parse_java_major((result.stderr or "") + (result.stdout or ""))
    return major is not None and major == 21


def docker(*args: str) -> int:
    docker_exe = shutil.which("docker")
    if not docker_exe:
        raise RuntimeError("未找到 Docker，请先安装并启动 Docker Desktop。")
    command = [docker_exe, "compose", "-p", PROJECT, "-f", str(COMPOSE), *args]
    return sp.run(command, check=False).returncode


def compose_up() -> None:
    if docker("up", "-d", "--wait") != 0:
        if docker("up", "-d") != 0:
            raise RuntimeError("docker compose 启动失败。")
    for name, port in (
        ("MySQL", env_port("LOCAL_MYSQL_PORT", 13306)),
        ("Redis", env_port("LOCAL_REDIS_PORT", 16379)),
        ("Kafka", env_port("LOCAL_KAFKA_PORT", 19092)),
    ):
        for _ in range(120):
            try:
                with socket.create_connection(("127.0.0.1", port), 0.5):
                    break
            except OSError:
                time.sleep(0.5)
        else:
            raise RuntimeError(name + " 端口未就绪：" + str(port))


def compose_down(*, volumes: bool = False) -> None:
    try:
        if volumes:
            docker("down", "-v")
        else:
            docker("down")
    except RuntimeError:
        pass


def cloud_health() -> None:
    sys.path.insert(0, str(ROOT / "services" / "monitor-service"))
    try:
        from vision_link import Vision
    finally:
        sys.path.pop(0)
    provider = Vision()
    try:
        health = provider.ask("health")
    except Exception as exc:
        raise RuntimeError("云端识别健康检查失败，请核对服务地址、主机公钥和个人 SSH 授权。") from exc
    finally:
        provider.close()
    if health.get("timeline") != 1:
        raise RuntimeError("当前识别网关不支持十路共享采样，请联系 B 负责人核对版本。")


def build() -> None:
    java_home = os.environ.get("JAVA_HOME", "")
    if not java_home or not java_version_ok(java_home):
        raise RuntimeError("请安装 JDK 21 并设置 JAVA_HOME（当前版本不符合要求）。")
    mvn = shutil.which("mvn")
    npm = shutil.which("npm")
    services = ["governance-service", "search-service", "seatmap-service", "resource-service"]
    missing_jars = [
        name
        for name in services
        if not any((ROOT / "services" / name / "target").glob(name + "-*-SNAPSHOT.jar"))
    ]
    if missing_jars:
        if not mvn:
            raise RuntimeError("缺少 Maven，请安装 Maven 3.9+。")
        for name in missing_jars:
            say("构建 " + name + " ...")
            code = sp.run([mvn, "-f", str(ROOT / "services" / name / "pom.xml"), "-B", "-ntp", "-Dmaven.test.skip=true", "package"]).returncode
            if code:
                raise RuntimeError("构建失败：" + name)
    if not (ROOT / "frontend" / "dist" / "index.html").is_file():
        if not npm:
            raise RuntimeError("缺少 npm，请安装 Node.js 20+。")
        say("安装前端依赖并构建 ...")
        if sp.run([npm, "ci", "--no-audit", "--no-fund"], cwd=ROOT / "frontend").returncode:
            raise RuntimeError("npm ci 失败")
        if sp.run([npm, "run", "build"], cwd=ROOT / "frontend").returncode:
            raise RuntimeError("npm run build 失败")


def start() -> None:
    load_dotenv(ROOT / ".env")
    build()
    compose_up()
    cloud_health()
    for port in (5396, 38381, 38382, 38383, 38384, 38385):
        with socket.socket() as sock:
            if sock.connect_ex(("127.0.0.1", port)) == 0:
                raise RuntimeError("端口 " + str(port) + " 已使用，请先停止已有联调。")
    (HERE / ".state").mkdir(exist_ok=True)
    log = (HERE / ".state" / "run.log").open("ab")
    env = os.environ.copy()
    env["VERIFY_MODE"] = "teamcfg"
    env["NO_PROXY"] = "127.0.0.1,localhost"
    process = sp.Popen(
        [sys.executable, "-B", "-X", "utf8", "-u", str(HERE / "stack.py"), "--full"],
        cwd=HERE,
        env=env,
        stdin=sp.DEVNULL,
        stdout=log,
        stderr=sp.STDOUT,
        creationflags=getattr(sp, "CREATE_NO_WINDOW", 0),
    )
    say("正在启动本地联调与云端识别，请稍候 ...")
    for n in range(230):
        if process.poll() is not None:
            raise RuntimeError(
                "本地联调进程提前退出，请查看 deploy/local/.state/run.log；"
                "若提示已有联调数据库，请先执行 python deploy/local/run.py reset。"
            )
        current = status()
        if current and current.get("ready") and current.get("active", 0) >= 10:
            say("联调已就绪：" + URL)
            opener = getattr(os, "startfile", None)
            if opener:
                try:
                    opener(URL)
                except OSError:
                    pass
            return
        if n % 10 == 9:
            say("等待服务响应，已识别教室 " + str((current or {}).get("active", 0)) + "/10 ...")
        time.sleep(2)
    raise RuntimeError("等待超时，请查看 deploy/local/.state/run.log。")


def _wait_stopped(pid: int) -> None:
    (HERE / "STOP.txt").touch()
    for _ in range(100):
        if not running(pid):
            break
        time.sleep(1)
    else:
        raise RuntimeError("本地联调仍在收尾，请稍后检查。")
    (HERE / "STOP.txt").unlink(missing_ok=True)


def stop() -> None:
    current = status()
    if not current:
        say("未找到本目录的本地联调服务。")
        return
    active = json.loads((HERE / "active.json").read_text(encoding="utf-8"))
    pid = int(active["pid"])
    if not running(pid):
        raise RuntimeError("无法核对本地联调进程。")
    _wait_stopped(pid)
    say("本地联调已停止。")
    compose_down(volumes=False)


def reset() -> None:
    current = status()
    if current:
        active = json.loads((HERE / "active.json").read_text(encoding="utf-8"))
        pid = int(active["pid"])
        if not running(pid):
            raise RuntimeError("无法核对本目录的本地联调进程。")
        _wait_stopped(pid)
        say("本地联调已停止。")
    (HERE / "active.json").unlink(missing_ok=True)
    compose_down(volumes=True)
    say("已清空本目录的本地联调数据库和 Compose 数据卷，可重新执行 run.py open。")


if __name__ == "__main__":
    action = sys.argv[1] if len(sys.argv) > 1 else "open"
    try:
        if action == "open":
            start()
        elif action == "stop":
            stop()
        elif action == "reset":
            reset()
        elif action == "check":
            current = status()
            if not current:
                raise RuntimeError("本机联调尚未启动。")
            say(json.dumps({k: current.get(k) for k in ("run", "ready", "active", "frames", "vision", "compute", "clips", "release", "localFallback")}, ensure_ascii=False))
        else:
            raise RuntimeError("用法：python deploy/local/run.py [open|check|stop|reset]")
    except Exception as exc:
        say(str(exc) if isinstance(exc, RuntimeError) else "操作失败：" + type(exc).__name__)
        raise SystemExit(1)
