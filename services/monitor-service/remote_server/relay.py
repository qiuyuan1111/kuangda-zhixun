#!/usr/bin/python3 -I
"""Restricted login shell. Only the campus worker protocol goes to a private Unix socket."""

import json
import os
import re
import socket
import sys


def allowed(obj):
    if type(obj) is not dict:
        return False
    if obj == {"op": "health"}:
        return True
    if obj.get("op") != "infer":
        return False
    if obj.get("mode") == "latest":
        return (
            set(obj) == {"op", "mode", "after"}
            and type(obj["after"]) is str
            and re.fullmatch(r"(?:[0-9a-f]{32}:[0-9]{1,18})?", obj["after"]) is not None
        )
    fields = {"op", "ref", "n"}
    if obj.get("mode") == "archive":
        fields.add("mode")
    return (
        set(obj) == fields
        and type(obj["ref"]) is str
        and re.fullmatch("L0[1-8]|S0[12]", obj["ref"]) is not None
        and type(obj["n"]) is int
        and 0 <= obj["n"] < 20
    )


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
                if not allowed(obj):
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
