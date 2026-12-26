"""Install only the team socket and its key-only account on a prepared B server.
Usage on the server as root: python3 setup.py  (no SSH permissions are granted yet).
"""

import grp
import hashlib
import os
import pwd
import subprocess as sp
from pathlib import Path

base = Path("/srv/seat-b")
version = "vision-565bcfc61806abea"
here = Path(__file__).resolve().parent
service = Path("/usr/local/libexec/campus-ten")
home = Path("/var/lib/seatview")
shell = service / "relay.py"
system = Path("/etc/systemd/system")


def check(ok, reason):
    if not ok:
        raise RuntimeError(reason)


def apply():
    check(os.geteuid() == 0, "administrator required")
    check((base / "venv/bin/python").is_file() and pwd.getpwnam("seatb").pw_uid != 0, "worker missing")
    path = base / version
    fingerprint = hashlib.sha256(
        (path / "ecs_vision.py").read_bytes() + (path / "bindings.json").read_bytes()
    ).hexdigest()[:16]
    check("vision-" + fingerprint == version, "wrong release")
    check((base / "ab-4c6fb1431bd3ec/monitor/vision.py").is_file(), "B code missing")
    targets = {
        service / "relay.py": 0o755,
        service / "serve.py": 0o644,
        service / "cycle.py": 0o644,
        system / "campus-ten.socket": 0o644,
        system / "campus-ten.service": 0o644,
    }
    for dst, _mode in targets.items():
        check(not dst.is_symlink() and not dst.parent.is_symlink(), "unsafe target")
        if dst.exists():
            check(
                dst.read_bytes() == (here / dst.name).read_bytes() and dst.stat().st_uid == 0,
                "different file already installed",
            )
    try:
        account = pwd.getpwnam("seatview")
    except KeyError:
        account = None
    if account:
        check(
            account.pw_dir == str(home)
            and account.pw_shell == str(shell)
            and account.pw_uid > 0
            and grp.getgrgid(account.pw_gid).gr_name == "seatview",
            "account name conflict",
        )
    else:
        check(not home.exists() and not home.is_symlink(), "existing home")
        try:
            grp.getgrnam("seatview")
        except KeyError:
            pass
        else:
            raise RuntimeError("group exists")
    if not service.parent.exists():
        service.parent.mkdir(mode=0o755)
        service.parent.chmod(0o711)
    service.mkdir(mode=0o755, exist_ok=True)
    check(service.stat().st_uid == 0 and not service.stat().st_mode & 0o022, "unsafe owner")
    service.chmod(0o755)
    for dst, _mode in targets.items():
        if not dst.exists():
            with dst.open("xb") as f:
                f.write((here / dst.name).read_bytes())
        dst.chmod(_mode)
    if not account:
        sp.run(
            [
                "useradd",
                "--system",
                "--user-group",
                "--no-create-home",
                "--home-dir",
                str(home),
                "--shell",
                str(shell),
                "seatview",
            ],
            check=True,
        )
        account = pwd.getpwnam("seatview")
    check(
        sp.check_output(["passwd", "-S", "seatview"]).split()[1] == b"L",
        "account must have a locked password",
    )
    for d in [home, home / ".ssh"]:
        check(not d.is_symlink(), "unsafe account directory")
        d.mkdir(mode=0o750, exist_ok=True)
        check(d.stat().st_uid == 0, "owner")
        os.chown(d, 0, account.pw_gid)
        d.chmod(0o750)
    sp.run(["systemctl", "daemon-reload"], check=True)
    sp.run(["systemctl", "enable", "--now", "campus-ten.socket", "campus-ten.service"], check=True)
    sp.run(["systemctl", "is-active", "campus-ten.socket"], check=True)
    print("Recognition socket ready. SSH configuration for existing users is unchanged.")


if __name__ == "__main__":
    apply()
