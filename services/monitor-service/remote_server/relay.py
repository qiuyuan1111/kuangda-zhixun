#!/usr/bin/python3 -I
"""Restricted login shell. Only the campus worker protocol goes to a private Unix socket."""

import json
import os
import re
import socket
import sys


def main():
    if os.environ.get("SSH_ORIGINAL_COMMAND") != "campus-vision-v1":
        return 1
    with socket.socket(socket.AF_UNIX, socket.SOCK_STREAM) as sock:
        sock.settimeout(60)
        sock.connect("/run/campus-ten.sock")
        with sock.makefile("rb") as result:
            while True:
                line = sys.stdin.buffer.readline(481)
                if not line:
                    return 0
                if len(line) > 480 or not line.endswith(b"\n"):
                    return 2
                obj = json.loads(line)
                if type(obj) is not dict or obj.get("op") not in ("health", "infer"):
                    return 2
                if set(obj) - {"op", "ref", "n"}:
                    return 2
                if obj["op"] == "infer":
                    if not re.fullmatch("L0[1-8]|S0[12]", str(obj.get("ref"))):
                        return 2
                    if type(obj.get("n")) is not int or not 0 <= obj["n"] < 20:
                        return 2
                sock.sendall(line)
                answer = result.readline(256000)
                if not answer.endswith(b"\n"):
                    return 3
                sys.stdout.buffer.write(answer)
                sys.stdout.buffer.flush()


if __name__ == "__main__":
    try:
        sys.exit(main())
    except Exception:
        sys.exit(3)
