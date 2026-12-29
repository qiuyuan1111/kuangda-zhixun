"""Opt-in TEST launcher. No new routes on the shared B service."""

import argparse
from pathlib import Path

import uvicorn

from .evidence import Evidence, args
from .local import Assistant, local_app
from .planner import Planner
from .settings import LIMIT


def main():
    parser = argparse.ArgumentParser(description="B 监测助手 · 本机实拍回放")
    args(parser)
    parser.add_argument("--dist", type=Path, default=Path("../../frontend/dist"))
    parser.add_argument("--port", type=int, default=5408)
    parser.add_argument("--refresh", action="store_true")
    parser.add_argument("--one-call", action="store_true", help="整个进程最多一次模型推理")
    options = parser.parse_args()
    evidence = Evidence(options.assets, options.mapping, options.layouts, options.cache)
    print("正在校验录像和标定。首次启动需对实拍录像采样，请稍候。", flush=True)
    survey = evidence.collect(options.refresh)
    assistant = Assistant(survey, evidence, Planner("rules"), limit=1 if options.one_call else LIMIT)
    print("回放采样数", sum(len(c.frames) for c in survey.channels), flush=True)
    print(f"监测助手 http://127.0.0.1:{options.port}/admin/monitor/agent", flush=True)
    uvicorn.run(
        local_app(assistant, options.dist, options.port),
        host="127.0.0.1",
        port=options.port,
        proxy_headers=False,
        access_log=False,
    )


if __name__ == "__main__":
    main()
