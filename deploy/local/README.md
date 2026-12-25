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
```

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

单元测试（仅标准库，不需要 Docker）：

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
