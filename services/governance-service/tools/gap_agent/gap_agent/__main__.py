"""支持 ``python -m gap_agent`` 方式运行 CLI。"""

from __future__ import annotations

from gap_agent.cli import main

if __name__ == "__main__":
    raise SystemExit(main())
