"""Issue or revoke an authorized public key on the restricted seatview account only."""

import fcntl
import grp
import ipaddress
import os
import pwd
import re
import subprocess as sp
import sys
import tempfile
from pathlib import Path


def grant(ip, pub, action):
    if os.geteuid() != 0 or action not in ("allow", "revoke"):
        raise ValueError("root and explicit action required")
    source = ""
    if ip:
        addr = ipaddress.IPv4Address(ip)
        if not addr.is_global or addr.is_multicast:
            raise ValueError("single public IPv4 required")
        source = f'from="{addr}/32",'
    parts = pub.strip().split()
    if (
        len(parts) < 2
        or parts[0] != "ssh-ed25519"
        or not re.fullmatch("[A-Za-z0-9+/=]{64,100}", parts[1])
    ):
        raise ValueError("ed25519 public key only")
    key = " ".join(parts[:2])
    sp.run(
        ["ssh-keygen", "-l", "-f", "-"],
        input=(key + "\n").encode("ascii"),
        stdout=sp.DEVNULL,
        check=True,
    )
    account = pwd.getpwnam("seatview")
    if (
        account.pw_shell != "/usr/local/libexec/campus-ten/relay.py"
        or account.pw_dir != "/var/lib/seatview"
        or account.pw_uid == 0
        or grp.getgrgid(account.pw_gid).gr_name != "seatview"
    ):
        raise ValueError("wrong account")
    home = Path(account.pw_dir)
    d = home / ".ssh"
    file = d / "authorized_keys"
    if any(
        p.is_symlink() or p.stat().st_uid != 0 or p.stat().st_mode & 0o022
        for p in [home, d, Path(account.pw_shell)]
    ):
        raise ValueError("unsafe path")
    row = f'{source}restrict,command="{account.pw_shell}" {key} campus-ten'
    with (d / ".lock").open("a") as lk:
        fcntl.flock(lk, fcntl.LOCK_EX)
        if file.is_symlink():
            raise ValueError("unsafe keys")
        old = file.read_text(encoding="ascii").splitlines() if file.exists() else []
        if action == "allow":
            if row in old:
                print("Already authorized")
                return
            if any(key in x for x in old):
                raise ValueError("key in use, revoke old source first")
            new = old + [row]
        else:
            new = [x for x in old if x != row]
        if new == old:
            print("No permission change")
            return
        with tempfile.NamedTemporaryFile("w", dir=d, delete=False, encoding="ascii") as temp:
            for line in new:
                temp.write(line + "\n")
            temp.flush()
            os.fsync(temp.fileno())
            os.fchown(temp.fileno(), 0, account.pw_gid)
            os.fchmod(temp.fileno(), 0o640)
        os.replace(temp.name, file)
    print("Updated seatview only", action, "authorized entries", len(new))


if __name__ == "__main__":
    if len(sys.argv) not in (3, 4):
        raise SystemExit("grant.py allow|revoke public-key.pub [IPv4]")
    ip = sys.argv[3] if len(sys.argv) == 4 else ""
    grant(ip, Path(sys.argv[2]).read_text(encoding="utf-8-sig"), sys.argv[1])
