# 本地云端联调启动器

目标：成员拉取仓库后，本地启动 MySQL、Redis、Kafka、A/C/D/E 与 B HTTP 服务及前端，通过 `campus-vision-v1` SSH 网关连接 B 负责人部署的远端识别服务器；本地不保存模型权重、视频和标定文件。

## 前置条件

> 当前仅支持 Windows 10/11 + Docker Desktop；Linux/macOS 尚未验证，`stack.py`/`units.py` 使用了 Windows 专用进程参数。

- Docker Desktop / Docker Engine（提供 MySQL、Redis、Kafka）
- JDK 21，并设置 `JAVA_HOME`
- Maven 3.9+
- Node.js 20+、npm
- Python 3.12

## 首次准备

```bash
# 仓库根目录
python -m venv .venv
.venv\Scripts\pip install -r services\monitor-service\requirements-replay.txt

# 自己的 SSH 私钥（默认 ~/.ssh/id_ed25519；也可用 KZ_SSH_IDENTITY 指定）
# 新成员把公钥发给 B 负责人授权，无需登记公网 IP

# 外部能力配置（不提交到 Git）
copy .env.example .env
# 在 .env 中填写自己的 LLM_API_KEY（AI 意图解析）及可选的 ASR_*（语音转写）
# 新版示例已默认 Hy4.1 flash：经本机 WorkBuddy 反向代理 http://127.0.0.1:7864/v1，配置 AGENT_PROVIDER=hy4 / AGENT_MODEL=hy4.1-flash / AGENT_REASONING_EFFORT=none / AGENT_PARSE_TIMEOUT_MS=5000（默认 3000）
# 可选 DeepSeek：AGENT_PROVIDER=deepseek / AGENT_MODEL=deepseek-chat / LLM_BASE_URL=https://api.deepseek.com
# 若沿用旧版 .env，请同时确认以上配置项与示例一致；未填写 LLM_API_KEY 时仍自动保持 deterministic 规则解析
```

`run.py` 启动时会读取根目录 `.env`，并把 `ASR_*`、以及已配置密钥时的 `AGENT_*`/`LLM_*` 传给 C 服务；真实 Key 只保存在各自本地 `.env`。仅 `run.py` 会在 `LLM_API_KEY` 为空时跳过 `AGENT_*`/`LLM_*` 透传；若直接用 IDE 或 Compose 读取 `.env`，请确保填写了 `LLM_API_KEY`，或将 `AGENT_PROVIDER` 改回 `deterministic`。

远端连接配置位于 `services/monitor-service/remote/`：

- `endpoint.json`：默认 `116.205.100.96:22222`，B 地址变化时只修改这里
- `host.pub`：服务器固定公钥（严格校验，禁止关闭）
- `bindings.json`：十路视频布局与 digest 校验清单

## 启动

```bash
.venv\Scripts\python deploy\local\run.py open
```

`run.py` 会自动完成：

1. 缺少服务 JAR 时执行 Maven 打包；缺少 `frontend/dist` 时执行 `npm ci && npm run build`
2. 启动 `deploy/compose/docker-compose.yml` 的 MySQL、Redis、Kafka
3. 校验远端 `health`（10 路视频且布局版本一致）
4. 初始化临时数据库、测试令牌、演示教室/公告数据
5. 启动 A/B/C/D/E、前端页面与云端识别引擎
6. 打开 `http://127.0.0.1:5396/`

## 多人共享同一轮采样

每位成员拉取含新版 `deploy/local` 的分支后，沿用上面的启动命令。若旧版正在运行，先从原目录执行 `run.py stop`。停止会保留原联调数据卷。需要保留这些数据时，在新的工作目录启动新版，原目录已有数据库时启动器会停止并提示。使用各自已授权的 SSH 私钥，禁止复制他人密钥。启动时会核对网关是否支持 `timeline=1`。旧版客户端仍可单独请求帧，不能同步进度。

服务器从开机起每 30 秒发布一批十路结果，正常每 600 秒循环一次。晚加入或断线重连直接接收最新批次，沿用服务器的连续帧判定。首批计算期间短暂等待，首轮 200 个采样点齐全后自动验证历史回放。联网异常不回退到本机推理。回放与实时演示按来源、会话和采集时间区分，回放不发布当前状态事件。

在 `http://127.0.0.1:5396/local/status` 比较各教室的 `latest.*.batch`、`sample` 和 `captureTime`。同一批次的这些字段在不同机器上应完全相同。若本机时钟比采集时间慢两秒以内，启动器会等下一次轮询再写入整批。偏差更大时请校准本机时间。每台机器独立写入五模块本地数据库，网络、教室审批、事件消费和页面刷新会影响显示时间。各自的人工纠错、账号和查询历史仍保留在本机。

## 测试与停止

以下测试不需要 Docker。安装上文 Python 依赖后可运行全部测试，仅有标准库时跳过依赖 B 解析器的集成用例。

```bash
python -m unittest discover -s deploy/local/tests -p "test_*.py" -v
```

检查与停止：

```bash
.venv\Scripts\python deploy\local\run.py check
.venv\Scripts\python deploy\local\run.py stop
```

## 可选环境变量

| 变量 | 默认值 | 说明 |
| --- | --- | --- |
| `JAVA_HOME` | 必填 | JDK 21 |
| `KZ_SSH_IDENTITY` | `~/.ssh/id_ed25519` | 成员自己的 SSH 私钥路径 |
| `LOCAL_MYSQL_PORT` | `13306` | 本地 MySQL 映射端口 |
| `LOCAL_REDIS_PORT` | `16379` | 本地 Redis 映射端口 |
| `LOCAL_KAFKA_PORT` | `19092` | 本地 Kafka 映射端口；未指定 `LOCAL_KAFKA_BOOTSTRAP` 时客户端自动使用 `127.0.0.1:<port>` |
| `LOCAL_MYSQL_ROOT_PASSWORD` | `campus_local_root` | 本地 Compose MySQL root 密码（客户端与管理端统一使用） |
| `LOCAL_REDIS_PASSWORD` | `campus_local_redis` | 本地 Compose Redis 密码 |

## 说明

- 所有联调状态、日志写入 `deploy/local/.state/` 与本地忽略文件，不提交 Git。
- 云端推理只返回座位级结果，不返回或保存图像。
- 运行日志可查看 `deploy/local/.state/run.log`。
- 教务实时刷新脚本（`school/login.py`、`refresh.py` 与 Playwright 依赖）未随仓库提供；本地 `/local/school` 仅展示仓库内预置的可用性 JSON。
- 如 Docker 未启动、SSH 私钥未授权或 B 服务配置错误，`run.py` 会在启动阶段直接报错退出，不会使用模拟数据替代真实云端识别。
