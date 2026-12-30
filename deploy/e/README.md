# E 模块云端部署（Huawei Cloud ECS）

E 模块（governance-service）在华为云的独立部署脚本与运行说明。按 A 档规格验证：Flexus X 2vCPU/4GiB、40GiB 通用型 SSD、Ubuntu 22.04.5、EIP 5Mbit/s（按流量计费），按需计费 ¥0.3758/小时 + 出流量 ¥0.80/GB。

## 云端服务访问（组员连接方式）

云端 E 服务已对外开放（无需 SSH 登录）：

| 访问方式 | 地址 | 说明 |
|---|---|---|
| 公网 HTTP（推荐） | `http://124.70.70.236/` | Nginx 80 端口反代到 E 服务 8085，标准端口不易被网络拦截 |
| 直连 E 服务 | `http://124.70.70.236:8085/` | 安全组已放通 TCP 8085 |

- 健康检查：`GET http://124.70.70.236/actuator/health` → `{"status":"UP"}`（无需令牌）。
- 业务接口：`/api/v1/governance/tickets`、`/api/v1/governance/statistics?groupBy=type`、`/api/v1/governance/health-events` 等，需 `Authorization: Bearer <演示令牌>`；演示令牌（治理管理员/学生）由组长在组内分发，**不写入仓库**。
- 本地前端联调：把 Vite 代理中 `/api/v1/governance` 的目标指向 `http://124.70.70.236`，并配置对应的 `FRONTEND_DEMO_GOVERNANCE_ADMIN_TOKEN` / `FRONTEND_DEMO_STUDENT_TOKEN`；或在本机执行 `ssh -N -L 28085:127.0.0.1:8085 root@124.70.70.236` 后用 `http://127.0.0.1:28085`。
- 其他模块（C/D 调 E 的 `IF-E-03` 限制快照等）需使用与云端 E 配置一致的服务令牌；当前云端 E 仅配置了治理管理员与学生演示令牌，服务间令牌待与组长确认后注入。

## 目录

| 文件 | 作用 |
|---|---|
| `deploy.sh` | 初始化 MySQL、幂等执行 10 个迁移、可选幂等种子、启动 JAR 并等待 `/actuator/health` UP |
| `run.sh` | systemd 前台启动包装：加载 `/opt/campus-e/env` 并注入演示令牌映射后 `exec java` |
| `campus-e.service` | systemd 单元：开机自启、失败自动重启（`Restart=on-failure`） |
| `nginx-campus-e.conf` | Nginx 80 端口反代到 `127.0.0.1:8085`（支持 SSE 不缓冲） |
| `rollback.sh` | 停止进程、备份当前 JAR、可选恢复上一版 JAR 并重启 |
| `backup.sh` | `mysqldump` 生成 `campus_governance` 压缩备份 |

## 常驻运行（systemd + Nginx）

```bash
cp /opt/campus-e/campus-e.service /etc/systemd/system/campus-e.service
systemctl daemon-reload && systemctl enable --now campus-e
cp /opt/campus-e/nginx-campus-e.conf /etc/nginx/sites-available/campus-e.conf
ln -sf /etc/nginx/sites-available/campus-e.conf /etc/nginx/sites-enabled/campus-e.conf
rm -f /etc/nginx/sites-enabled/default && nginx -t && systemctl enable --now nginx && systemctl restart nginx
```

`deploy.sh` 为前台/手动启动方式（nohup）；生产常驻请使用 `campus-e.service`。

## 运行环境前置

- JDK 21（`openjdk-21-jre-headless`）、MySQL 8.0（`mysql-server`），监听 `127.0.0.1:3306`
- 安全组放通 TCP 22（SSH）、TCP 80（Nginx 反代）与 TCP 8085（E 服务直连）；MySQL 不对外暴露
- 应用目录 `/opt/campus-e`：
  - `governance-service.jar`：构建产物（与 `develop` 当前代码一致）
  - `migration/V*.sql`：10 个 Flyway 等价 SQL
  - `testdata/demo_seed_governance.sql`：仅隔离/演示环境使用
  - `env`：环境变量文件（含数据库、上下文密钥、服务令牌、下载签名密钥与演示 Bearer 令牌，禁止入库）
  - `bin/e012_deploy_check.py`：独立部署验收脚本
  - `logs/`、`backup/`、`evidence/`

## 部署命令

```bash
chmod +x /opt/campus-e/*.sh
E_DEPLOY_SEED=false /opt/campus-e/deploy.sh
curl -fsS http://127.0.0.1:8085/actuator/health
```

`deploy.sh` 对已应用的迁移（重复建表/重复索引/已存在列）自动跳过，避免重跑报错；首次干净库会依次应用 10 个迁移。开启 `E_DEPLOY_SEED=true` 时额外导入幂等演示种子。

## 关键配置（`env` 中注入，不写入仓库）

| 变量 | 说明 |
|---|---|
| `GOVERNANCE_DB_PASSWORD` | `svc_governance_app` 数据库账号密码，仅授予 `campus_governance` 的 DML 权限 |
| `GOVERNANCE_FEEDBACK_CONTEXT_KEY` | 与 D 共享的 32 字节 Base64 AES-256-GCM 上下文密钥 |
| `GOVERNANCE_SERVICE_TOKEN` | 调用 A `IF-A-02` 的服务令牌 |
| `GOVERNANCE_ADMIN_TOKEN` / `GOVERNANCE_STUDENT_TOKEN` | 演示 Bearer 令牌，脚本注入 `SPRING_APPLICATION_JSON`；生产须替换为 Auth/Gateway |
| `GOVERNANCE_REPORT_DOWNLOAD_SECRET` | 报告下载链接 HMAC-SHA256 签名密钥 |
| `GOVERNANCE_OUTBOX_KAFKA_ENABLED` / `GOVERNANCE_HEALTH_KAFKA_ENABLED` | 暂保持 `false`；云 Kafka 与 A/B/C/D 上云后改为 `true` |
| `GOVERNANCE_HEALTH_PATROL_ENABLED` | 暂保持 `false`；B HTTP 服务部署并授权后开启 |

## 上游切换（不修改代码）

未上云的 A/B/C/D 保持本地运行；成员上云后只更新 `env` 中下列变量并重启 E：

- `RESOURCE_BASE_URL`：A 服务基地址（未就绪时资格核验按 `503/50301` 降级，不推断可用）
- `MONITOR_BASE_URL`：B HTTP 服务基地址（B 已部署的 `116.205.100.96:22222` 是受限 SSH 视觉网关，不是 HTTP 服务）
- `KAFKA_BOOTSTRAP_SERVERS`：统一云 Kafka broker（全系统最终只保留一个事实 broker）
- `GOVERNANCE_FEEDBACK_CONTEXT_KEY`：与 D 所在环境共用

## 验收与回滚

```bash
export E12_BASE_URL=http://127.0.0.1:8085
export E12_ADMIN_TOKEN="$(grep ^GOVERNANCE_ADMIN_TOKEN= /opt/campus-e/env | cut -d= -f2)"
export E12_STUDENT_TOKEN="$(grep ^GOVERNANCE_STUDENT_TOKEN= /opt/campus-e/env | cut -d= -f2)"
export E12_JAR_PATH=/opt/campus-e/governance-service.jar
export E12_MIGRATION_DIR=/opt/campus-e/migration
python3 /opt/campus-e/bin/e012_deploy_check.py
```

回滚：`E_DEPLOY_START=false ROLLBACK_JAR=<上一版 JAR> /opt/campus-e/rollback.sh`；只回滚应用版本，不自动回滚已提交迁移。备份：`/opt/campus-e/backup.sh`。

## 已知边界

- 当前 A/B/C/D 未上云，Kafka Outbox/健康事件消费与 A/B 定时巡检保持关闭；DEF-E-001（真实 A/B 隔离栈联调）待 B HTTP 服务上云后关闭。
- 当前为 E 独立部署，不支持 10 万条数据下 30000 QPS；该目标需后续按云上内网 + 读缓存 + 多实例 + RDS 方案专项实施。
