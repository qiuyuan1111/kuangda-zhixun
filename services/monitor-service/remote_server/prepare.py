"""Set up the private Linux CPU worker on a new ECS only. No credentials copied."""

import grp
import hashlib
import json
import os
import platform
import pwd
import shutil
import subprocess as sp
import sys
from pathlib import Path

here = Path(__file__).resolve().parent
base = Path("/srv/seat-b")
release = base / "ab-4c6fb1431bd3ec"
bindings_path = here.parent / "remote" / "bindings.json"
monitor_path = here.parent / "monitor"
# Keep the Linux release identical when the source comes from a Windows checkout.
worker_bytes = (here / "worker" / "ecs_vision.py").read_bytes().replace(b"\r\n", b"\n")
bindings_bytes = bindings_path.read_bytes().replace(b"\r\n", b"\n")
version = "vision-" + hashlib.sha256(worker_bytes + bindings_bytes).hexdigest()[:16]
out = base / version


def check(condition, why):
    if not condition:
        raise RuntimeError(why)


def digest(p):
    with p.open("rb") as f:
        return hashlib.file_digest(f, "sha256").hexdigest()


def main():
    check(
        sys.version_info[:2] == (3, 12)
        and platform.system() == "Linux"
        and platform.machine() == "x86_64"
        and os.geteuid() == 0,
        "Requires Linux x86_64, Python 3.12, admin",
    )
    check(
        not base.exists() and not base.is_symlink(),
        "This server already has an installation. No changes made.",
    )
    assets = Path(sys.argv[1]).resolve(strict=True)
    app = here / "worker"
    manifest = json.loads((here / "source-bindings.json").read_bytes())
    names = [
        "videos/" + clip + ".mp4"
        for clip in ["L01", "L02", "L03", "L04", "L05", "L06", "L07", "L08", "S01", "S02"]
    ]
    names += [
        "models/" + asset
        for asset in ("general.onnx", "person.onnx", "A103.npz", "B102.npz", "B204.npz", "C104.npz")
    ]
    for name in names:
        src = (assets / name).resolve(strict=True)
        check(
            src.is_relative_to(assets) and digest(src) == manifest["hashes"][name],
            "Verify asset " + name,
        )
    check(bindings_path.is_file(), "Missing remote/bindings.json")
    for name in ("replay.py", "vision.py", "streaming.py", "appearance.py"):
        check((monitor_path / name).is_file(), "Missing monitor/" + name)
    check(
        f"WorkingDirectory={out}" in (here / "campus-ten.service").read_text().splitlines(),
        "Verify worker release",
    )
    try:
        pwd.getpwnam("seatb")
    except KeyError:
        pass
    else:
        raise RuntimeError("Existing account, please have the administrator check this host.")
    sp.run(
        [
            "useradd",
            "--system",
            "--user-group",
            "--create-home",
            "--home-dir",
            "/var/lib/seatb",
            "--shell",
            "/usr/sbin/nologin",
            "seatb",
        ],
        check=True,
    )
    gid = grp.getgrnam("seatb").gr_gid
    os.umask(0o027)
    for directory in (base, release, out, base / "videos", base / "models"):
        directory.mkdir()
    for name in names:
        shutil.copyfile(assets / name, base / name)
    shutil.copyfile(here / "source-bindings.json", base / "bindings.json")
    (out / "ecs_vision.py").write_bytes(worker_bytes)
    (out / "bindings.json").write_bytes(bindings_bytes)
    for name in ["requirements.txt", "requirements-replay.txt"]:
        shutil.copyfile(app / name, release / name)
    shutil.copytree(
        monitor_path, release / "monitor", ignore=shutil.ignore_patterns("__pycache__", "*.pyc")
    )
    sp.run([sys.executable, "-m", "venv", str(base / "venv")], check=True)
    sp.run(
        [
            str(base / "venv/bin/python"),
            "-m",
            "pip",
            "install",
            "--no-cache-dir",
            "-r",
            "requirements-replay.txt",
        ],
        cwd=release,
        check=True,
    )
    for item in [base, *base.rglob("*")]:
        if item.is_symlink():
            continue
        os.chown(item, 0, gid)
        item.chmod(0o750 if item.is_dir() or item.stat().st_mode & 0o111 else 0o640)
    print("Worker prepared. Review setup.py before enabling the restricted account.")


if __name__ == "__main__":
    main()
