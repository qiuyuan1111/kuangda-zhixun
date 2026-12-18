# monitor-service（模块 B：座位状态智能识别）

- 技术栈：Python / FastAPI（推理 worker 与 HTTP 请求隔离）
- 端口：8082
- 接口契约：`contracts/openapi/module-b.yaml`
- 数据库：`database/monitor/migration/`（`campus_monitor`）
- 公共契约：`contracts/common/`、`contracts/asyncapi/`

## 视觉识别与四态测试

在本目录使用 Python 3.12 的独立环境。仅部署外观判定时，运行 `python -m pip install -r monitor/appearance-requirements.txt`。单独验证视觉分支时执行以下命令，测试清单会安装同一组 NumPy 运行依赖。

```text
python -m pip install -r requirements-vision-test.txt
python -m pip check
python -m pytest -q tests/test_appearance.py tests/test_b_accuracy.py
```

**与 B 服务一起安装时**，用下表的完整命令替换仅安装基础服务的步骤。单独的基础服务清单不含视觉依赖。

| 环境 | 安装命令 |
| --- | --- |
| 运行 | `python -m pip install -r requirements.txt -r monitor/appearance-requirements.txt` |
| 测试 | `python -m pip install -r requirements-test.txt -r requirements-vision-test.txt` |

`SeatAppearance.detect` 通过 B-05 的 `Detection` 交给 B-01 的 `SeatSequence`。只有视觉分支时会跳过该集成测试。合入基础服务和观测模块后运行 `python -m pytest -q`。标定只使用训练帧，排除复核帧及其前一帧。模型、视频与私有参照库保留在本机。

职责边界：媒体任务、帧/推理 worker、座位映射、四态时序策略、观测记录与事件发布；模型与阈值需经真实验证，不得用未验证模型宣称达标。详细设计文档由组长在组内另行分发，不在本仓库。

编码前先读根目录 `AGENTS.md`。AI 只可修改本目录和经确认的 `database/monitor/` 新迁移。
