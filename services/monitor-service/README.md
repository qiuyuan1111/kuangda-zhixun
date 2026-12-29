# monitor-service（模块 B：座位状态智能识别）

- 技术栈：Python / FastAPI（推理 worker 与 HTTP 请求隔离）
- 端口：8082
- 接口契约：`contracts/openapi/module-b.yaml`
- 数据库：`database/monitor/migration/`（`campus_monitor`）
- 公共契约：`contracts/common/`、`contracts/asyncapi/`

## 本机监测助手（实拍回放）

在单人 TEST 电脑上运行。助手独立监听 `127.0.0.1:5408`，使用本机演示管理员身份。正式 B 服务不挂载此页面或本地命令，不要把助手端口转发到其他机器。

### 首次运行

准备 Python 3.12、Node.js 20 和获授权的本机回放素材。以下命令从 `services/monitor-service` 目录执行，把示例目录换成本机实际路径。

```powershell
py -3.12 -m venv .venv
.\.venv\Scripts\python.exe -m pip install -r requirements-replay.txt
.\start-agent.ps1 -Build -Assets 'D:\replay\original' -Mapping 'D:\replay\demo\bindings.json' -Layouts 'D:\replay\demo\layouts.json' -Cache 'D:\replay\work\index.json'
```

- `-Assets` 指向包含原机位 `bindings.json`、`videos` 和 `models` 的素材目录。使用本机 ONNX 模型、MP4 和对应的 NPZ 标定。仅有云端识别结果时无法进行本机画面复核。
- `-Mapping` 和 `-Layouts` 分别是演示教室的媒体绑定和逐座布局。素材摘要、媒体集合、模型和布局必须一致。若持有经过核验的逐座对照表，可将 `seat-map.csv` 放在缓存旁。缺少对照表时，无法定位的位置保持未知。
- `-Cache` 使用仓库外的独立 JSON 文件。首次建立索引需要处理录像，后续启动可去掉 `-Build`。前端变化后加 `-Build`，需要重新采样时加 `-Refresh`。用 Ctrl+C 退出服务。

### 启动与停止

从本机管理端的「座位监测 → 启动监测助手」进入，或直接打开 [启动配置](http://127.0.0.1:5408/admin/monitor/agent#setup)。页面上的「启动助手」应用当前会话的 AI 设置，启动前仍可用本机规则。若通过 `-Port` 改了端口，请在浏览器地址中一并修改。

1. 在「启动配置」填写 OpenAI API Key。默认选用 `gpt-5.4-mini`。点击「读取可用模型」可查询当前密钥能看到的 GPT 文本模型。查询只访问 OpenAI 的 `GET /v1/models`，不执行推理，也不改变当前助手设置。列表权限受限时可选择预设，或手动输入支持 Responses API 和函数调用的模型 ID。
2. 分别设置「一键巡检」「异常诊断」「视觉复核」。关闭某项后，该项由本机规则选择检查步骤。三项全关可直接启动，无需密钥。开关不影响本机视觉检测。
3. 点击「确认启动」。启用 OpenAI 时会发送一次仅含测试计数的验证请求，可能计费。使用「启动配置」调整开关时，留空可沿用当前密钥。同一服务和模型仅调整开关可免重复验证。新配置验证失败时保留之前的设置。
4. 每个服务进程最多尝试 30 次模型调用，含启动验证和失败请求。读取列表不占次数。达到上限或模型调用失败时自动使用规则，界面显示实际来源。点击「停止助手」清除本浏览器会话的模型配置和密钥，继续本机规则检查。

读取列表和启动验证时，密钥经本机服务发送给 OpenAI。只有启动验证成功后，服务才在当前浏览器会话对应的进程内存中保留密钥。同一浏览器可能共享会话，离开前请点击「停止助手」。不要把密钥写进命令行、代码或配置文件。模型只接收固定的检查项和汇总计数，录像、局部图、教室和座位编号留在本机。

模型出现在列表中仅表示当前密钥可见。启动时才验证函数调用。若原型号已停用或无权访问，手动选择新型号。可在 [模型限额](https://platform.openai.com/settings/organization/limits) 和 [停用公告](https://developers.openai.com/api/docs/deprecations) 核对。订阅附送的 API 赠额按关联组织抵扣，余额和到期日见 [Credit grants](https://platform.openai.com/settings/organization/billing/credit-grants)。本机调用次数和组织余额分别计算。

模型只选择检查项。管理员可以查看相邻画面、确认建议、手动纠错或撤销。结果写入缓存旁的 SQLite 记录，按回放索引区分。操作不会覆盖原始识别、修改正式库或发布座位事件。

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

## B-01 测试监测任务

`POST /api/v1/monitor/tasks` 只受理授权素材，成功返回 `200` 和 `PENDING` 回执。请求需携带监测管理员的 Bearer 令牌和 `Idempotency-Key`。照片、视频、模拟序列的请求示例见 [IF-B-05](../../contracts/openapi/module-b.yaml)。B-API-06 按 R13 延期。

首次受理前，B 通过 IF-A-01 查询对应日期、节次的开放清单，通过 IF-A-03 检查最新布局。B 校验授权目录、机位与教室的绑定，再将任务和幂等回执写入同一个事务。重试先复核身份和对象权限，命中相同内容时复用任务号。单进程按用户限制每秒 20 次，多副本部署需要网关统一限流。

### 启动

在本目录使用 Python 3.12 的独立环境，执行 `python -m pip install -r requirements.txt`。由部署方在 `campus_monitor` 执行 [三份冻结迁移](../../database/monitor/migration/)，并登记已启用的机位。服务不执行 DDL。

| 环境变量 | 配置 |
| --- | --- |
| `B_ENV` | 日志环境标识 |
| `B_DB_HOST`、`B_DB_PORT`、`B_DB_USER`、`B_DB_PASSWORD` | B 的 MySQL 连接，默认端口 3306 |
| `B_IDEMPOTENCY_HOURS` | 幂等保留小时数，正整数，由部署方设置 |
| `B_ISSUER`、`B_AUDIENCE`、`B_JWKS_URL` | Auth 的用户令牌签发者、受众和可信公钥地址 |
| `B_SERVICE_AUDIENCE` | B 查询接口接受的服务令牌受众，缺省沿用 `B_AUDIENCE` |
| `B_QUERY_POLICY` | 查询权限及校园节次的只读 JSON 文件路径。对外提供查询时配置，未配置不影响管理员提交任务 |
| `B_RESOURCE_URL`、`B_SERVICE_TOKEN` | A 服务根地址及受控注入的 SERVICE_B 令牌，轮换时更新服务配置 |
| `B_CATALOG` | 只读的 B 授权素材目录文件路径。请求时重新加载，授权信息缺失时拒绝访问 |

机位和素材授权暂由 B 侧配置提供。目录使用 JSON，以下为虚拟示例。每个素材键固定对应教室、输入种类、来源和机位，变更绑定时分配新键。照片省略 `camera_id` 并登记带时区的 `captured_at`。实际目录、密钥和令牌放在仓库外。

```json
{
  "users": {"demo-admin": {"authVersion": 1, "mediaRefs": ["series_demo_01", "media_demo_01"]}},
  "media": {
    "series_demo_01": {"room_id": "B3-B101", "input_kind": "SEQUENCE", "source": "SIMULATED", "camera_id": "CAM-01"},
    "media_demo_01": {"room_id": "B3-B101", "input_kind": "VIDEO", "source": "REPLAY", "camera_id": "CAM-01"}
  }
}
```

启动命令为 `python -m uvicorn monitor.main:build --factory --port 8082`。只启动 HTTP 服务时，已受理任务保留在待处理队列。

#### 本机健康检查

在服务所在主机或容器中执行 `curl -i http://127.0.0.1:8082/health`。管理探针仅接受本机回环直连，网关不得转发。非本机请求或带有 `Forwarded`、`X-Forwarded-For`、`X-Real-IP` 的请求返回 HTTP 403（40301）。

探针解析授权目录及已配置的查询策略，用 B 运行账号检查当前状态表和幂等表的读取权限。检查成功返回 HTTP 200（code 0），文件缺失、格式错误或数据库不可用返回 HTTP 503（50301）。响应只含统一响应字段，`data` 为空。探针不提交任务，也不调用 A、Auth 或 Kafka。联调时仍须分别验证 IF-B-05、IF-B-02、IF-B-03 及异步事件。

#### 首轮 TEST 联调

由启动环境注入配置。显式的 `B_*` 变量优先，空值或纯空白按未配置处理。密码和服务令牌保留原值，其他配置去除首尾空白。不要在仓库保存令牌、私钥或密码。

| 用途 | 统一配置与 B 的对应关系 |
| --- | --- |
| 环境 | `APP_ENV=TEST` 或 `B_ENV=TEST`。两者都有值时忽略大小写比较，任何环境下不一致都拒绝启动。 |
| 签名验证 | 仅在 TEST 下，`AUTH_JWKS_URI`、`AUTH_ISSUER`、`AUTH_AUDIENCE` 分别补充 `B_JWKS_URL`、`B_ISSUER`、`B_AUDIENCE`。签发者也可由 `JWT_ISSUER` 提供。使用组内指定的测试公钥地址与签发参数，保留 RS256 验签及权限校验。其他环境须独立注入正式的 B 鉴权配置。 |
| B 调 A | TEST 缺省地址为 `http://127.0.0.1:8081`，可用 `RESOURCE_BASE_URL` 覆盖。`MONITOR_SERVICE_TOKEN` 对应 `B_SERVICE_TOKEN`，使用 A 端认可的 `monitor-service` 身份和受众，映射为 `SERVICE_B`。 |
| C、D、E 调 B | 令牌的 `aud` 要匹配 `B_SERVICE_AUDIENCE`，各调用方的 `clientId`、`scope` 和教室范围与 `B_QUERY_POLICY` 对应。`AUTH_AUDIENCE` 用英文逗号分隔多个受众时，须显式指定单个 `B_AUDIENCE`，并按需单独指定服务受众。D、E 的 `FEEDBACK_CONTEXT_KEY` 不属于 B。 |
| 持久化 | `MYSQL_HOST`、`MYSQL_PORT` 提供地址和端口。`MONITOR_DB_NAME=campus_monitor`，`MONITOR_DB_USER=svc_monitor_app`，`MONITOR_DB_PASSWORD` 由凭据管理注入。运行账号与 Flyway 迁移账号分离。 |

部署前还要指定 `B_CATALOG`、`B_IDEMPOTENCY_HOURS`，查询联调需提供 `B_QUERY_POLICY`。时间和教室以 A 的实际开放节次、机位登记和布局版本为准。先提交授权的 SIMULATED 序列，核对任务回执，再由 worker 发布一帧，检查 IF-B-02 最新状态及 IF-B-03 历史查询。仅启动 HTTP 进程不会自动生成帧。

### 处理采样

独立 worker 取得已受理的测试任务号后，调用 `monitor.worker.run_test`，传入 B 库适配器 `TestRuns`、A 资源适配器、素材目录的 `media`、任务号、模型版本及按采集顺序生成的 `Sample`。视频和模拟序列按 30 秒间隔提供观测，漏采时保留序号空档。照片按登记时刻只处理一次。缺失、遮挡和识别失败的位置给出无效的 UNKNOWN。会话和逐座结果分别写入 `monitoring_session`、`seat_observation`，不更新日常快照。

### B-06 实时联调与历史回放

| 场景 | 来源与入口 | 验证结果 |
| --- | --- | --- |
| 开发联调 | `SIMULATED` 搭配 `SEQUENCE`。为已运行的模拟会话调用 `SessionGuard.publish`，再由 `deliver` 投递 | IF-B-02 返回模拟帧，C、D 接收 `seat.state.published` |
| 正式监测 | 已接入机位使用 `LIVE` | 同一发布流程，保留真实来源 |
| 视频回放与验收 | `REPLAY` 搭配 `VIDEO`，通过 `run_test` 写入历史观测 | D、E 经授权用 IF-B-03 按采集时刻查帧。最新状态保持不变 |

实时入口按会话所属任务校验来源。误传回放会话时拒绝发布座位状态、中断和恢复事件。历史遗留的回放事件不会重发。单张照片没有机位，仅保留内部观测。

## B-02 座位查询

通过同一个 `monitor.main:build` 入口提供以下接口。请求和响应示例见 [B 接口契约](../../contracts/openapi/module-b.yaml)。

| 调用方 | GET 路径 | 用途 |
| --- | --- | --- |
| C、D | `/api/v1/monitor/rooms/{roomId}/states/latest` | 核验 A 的当期开放资格与当前布局后读取 B 快照。无快照返回 40401，超出 90 秒或已失效的帧保留原时间并将各座位置为 UNKNOWN |
| D、E | `/api/v1/monitor/rooms/{roomId}/states/history` | D 管理回放、E 工单核查。带时区的 `at` 或 `from` 和 `to` 必选一组，按帧分页。历史查询不刷新当前状态 |

B 通过 JWKS 验证 RS256 签名、签发者、受众、时效、主体及令牌编号。服务令牌需有 `tokenType=SERVICE`、`clientId` 和 `scope`（以空格分隔的字符串或数组）。服务身份、教室和用途由本地授权文件限定。历史请求须完整落在单条授权的左闭右开时段内，E 还须绑定工单。不要给不同工单复用同一个授权范围。

`B_QUERY_POLICY` 的虚拟示例如下。联调前与 Auth 确认客户端标识、受众及范围值，与 A 确认北京时间的实际单节作息。配置由部署方维护，保存在仓库外，撤销授权时原子替换文件。每次请求重新读取。

```json
{
  "slots": {"S3": ["10:10", "11:00"]},
  "clients": {
    "demo-c": {"principal": "SERVICE_C", "latest": {"B3-B101": "read-b101"}},
    "demo-d": {"principal": "SERVICE_D", "latest": {"B3-B101": "read-b101"},
      "history": [{"scope": "replay-b101", "roomId": "B3-B101",
        "start": "2026-12-16T10:00:00+08:00", "end": "2026-12-16T11:00:00+08:00"}]},
    "demo-e": {"principal": "SERVICE_E",
      "history": [{"scope": "check-demo-1", "ticketId": "demo-1", "roomId": "B3-B101",
        "start": "2026-12-16T10:12:00+08:00", "end": "2026-12-16T10:13:00+08:00"}]}
  }
}
```

最新状态通过 IF-A-02 查询当前单节，再通过 IF-A-03 查询当期布局。教室关闭返回 40302，无法核实资格或权限配置时返回 50301。历史查询按授权时段读取已发布的监测帧和带机位的回放观测。未携带身份的请求返回 40101，越权访问返回 40301。

### 单机并发读

查座只读已发布的状态。查座人数增加时，接口不会触发摄像头采样、视觉推理或助手调用。采样进度和模型队列见 [识别服务说明](remote_server/README.md)。

每个请求单独验签、校验教室和用途、检查时效并生成响应。一个 B 进程内，执行时间重叠的相同操作共享一次 I/O。资格和布局分别按教室、日期和节次合并。当前帧按教室和布局版本合并，历史帧按教室、完整时间窗和分页参数合并。操作结束立即移除记录，后到的查询重新核实。资格、帧和错误都不会跨批次复用。读取不会刷新采集时间或延长 90 秒有效期。

部署入口为最新与历史查询共用一个按需创建的 MySQL 连接池，每个进程最多 8 条连接。借用前检查空闲连接，每次读取单独提交或回滚，失败连接直接丢弃。等待连接超过 200 毫秒返回 50301。合并读取的跟随请求最多等待 2 秒，向 A 查询还受原有总预算约束。写入、幂等处理与健康检查保持独立连接。增加 HTTP 进程数时应按进程总量核算数据库连接上限。

IF-A-02 的 `validFrom`、`validTo` 使用带时区的时间，标准示例为 `2026-12-22T00:00:00+08:00`。B 仅在读取这两个字段时兼容 Java 省略整分秒值的写法（如 `2026-12-22T00:00+08:00`）。到达起点即可查询，到达终点即关闭。缺少时区或无法解析时返回 50301。IF-B-03 的 `at`、`from`、`to` 仍须包含秒和时区。

## 本地验证

```text
python -m pip install -r requirements-test.txt
python -m compileall -q monitor tests
python -m ruff check monitor tests
python -m ruff format --check monitor tests
python -m pytest -q
```

默认跳过数据库测试。运行全套测试时使用本机独立的一次性 MySQL 8 空库，库名以 `campus_monitor_test_` 开头。先执行三份 B 迁移，用环境变量注入 `B_TEST_DATABASE`、`B_TEST_PORT`、`B_TEST_PASSWORD`。测试账号 `monitor_test` 只需对该测试库有数据读写权限。每次全量测试使用新的测试库。A 的 HTTP 响应和 JWKS 公钥获取使用替身，签名验证使用临时生成的 RSA 密钥。

## 云端识别网关（远端回放/推理）

负责人部署的 `campus-vision-v1` 网关允许成员在本地运行其他模块和 B HTTP 服务，通过 SSH 调用远端模型与录像，无需在本地保存模型权重或视频。默认连接配置、`host.pub` 主机公钥和十路 `bindings.json` 位于 [`remote/`](./remote/README.md)。

1. 成员使用自己的 SSH 私钥（默认 `~/.ssh/id_ed25519`，也可用 `--identity` / `KZ_SSH_IDENTITY` 指定）；新成员仅需把公钥发给 B 负责人授权，无需登记公网 IP。
2. 服务器地址变更时修改 `remote/endpoint.json` 中的 `host`，端口为 `22222`。
3. 客户端 `monitor.remote` 固定使用 `StrictHostKeyChecking=yes`、`UserKnownHostsFile=host.pub`、`HostKeyAlias=seat-vision`、`HostKeyAlgorithms=ssh-ed25519`、`PasswordAuthentication=no`、`ForwardAgent=no` 与 `ClearAllForwardings=yes`。
4. 健康检查必须确认 `site=ECS`、`platform=Linux`、`clips=10`、`runtime=ab-4c6fb1431bd3ec`、`pictures=false`、模型版本及 `bindings.json` 的 SHA256 digest 一致。
5. 推理结果只接受 `ref/n/seq/media/model/rows` 等字段；包含图像字段、未知字段、缺失座位、非法 confidence/reason 或采样顺序异常的响应一律拒绝。

健康检查示例：

```bash
python -m monitor.remote \
  --bindings remote/bindings.json \
  --endpoint remote/endpoint.json \
  --host-key remote/host.pub \
  --identity ~/.ssh/id_ed25519 \
  --health
```

服务器端部署脚本与协议源码保存在 [`remote_server/`](./remote_server/README.md)；不得提交模型、视频、私钥、密码或服务器私有凭据。

## E 健康巡检（FR-E-009）

`GET /api/v1/monitor/health/rooms` 返回授权范围内所有启用机位，追加 `?roomId=B3-B101` 可限定教室。该接口直接读取监测库，不调用 A、视频流或模型。空数组代表没有匹配机位，不能据此关闭已有告警。本机运维探针 `/health` 保持原用途。

在 `B_QUERY_POLICY` 的 `clients` 下给 E 的实际服务 clientId 增加独立的 `health` 映射。以下为示例，部署时保留原有 history 工单授权，按实际教室和服务端签发的 scope 配置。没有配置时默认拒绝。

```json
{"governance-service":{"principal":"SERVICE_E","health":{"B3-B101":"monitor.health.read","B3-B102":"monitor.health.read"}}}
```

使用 B 的服务 audience 和 SERVICE 令牌。缺少或无效令牌返回 401，非 E、缺少 scope 或指定未授权教室返回 403。批量请求仅返回令牌 scope 与配置匹配的教室。重复参数、空教室号或额外参数返回 400。

每台机位读取最新 LIVE 或 SIMULATED 会话。无运行会话为 IDLE，等待首帧为 STARTING，有观测为 OK。PAUSED、STREAM_LOST、INFERENCE_FAILED、STALE 对应暂停、断流、推理失败和停更。超过 90 秒未更新时也会推算 STALE。RECOVERED 表示收到恢复信号、仍在等待新帧。OK 仅表示采样更新，座位是否可用仍以原查询为准。

建议 E 每 5 秒批量轮询，按 `roomId:cameraId` 与 `monitor.invalid` 共用范围。用 reason 和 occurredAt 关联故障，recoveredAt 关联恢复。同一故障持续期间避免重复告警。恢复后的 OK 可能携带上一条故障及其恢复时刻。仅由超时推算的停更若未收到故障事件，后续以新观测越过停更时刻判断恢复。10 秒目标从故障判定时刻起计算，需与 E 实测。
