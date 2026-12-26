# NFR 验证脚本（TN-E-001 ~ TN-E-012）

这些脚本用于模块 E 非功能验收的真实环境/压测复现，不参与 `mvn test`。脚本不包含任何密钥；令牌、数据库口令、上下文密钥均通过环境变量传入。

## 1. 前置环境（独立 MySQL / eligibility 桩 / 服务 JAR）

```bash
# 业务数据库（独立库，避免污染演示数据；建议 MySQL 8.0，sort_buffer_size>=4M）
export MYSQL_ADMIN_PWD='<local admin password>'
python seed_tickets.py --db campus_governance_nfr --count 10000 --events 1000 --clear

# A 资格桩（反馈提交需要 IF-A-02，返回 AVAILABLE）
python eligibility_stub.py --port 28091 &

# 治理服务（示例：已构建 target/governance-service-0.1.0-SNAPSHOT.jar）
export SERVER_PORT=28085 MYSQL_PORT=13306 GOVERNANCE_DB_NAME=campus_governance_nfr \
  GOVERNANCE_DB_USER=svc_governance_app GOVERNANCE_DB_PASSWORD='<app password>' \
  GOVERNANCE_FEEDBACK_CONTEXT_KEY='<base64 32B key>' GOVERNANCE_SERVICE_TOKEN='<service token>' \
  RESOURCE_BASE_URL=http://127.0.0.1:28091 FLYWAY_ENABLED=false
java -Xmx768m -jar services/governance-service/target/governance-service-0.1.0-SNAPSHOT.jar
```

## 2. 各 NFR 对应命令

- **TN-E-001（首轮 500 并发 10 分钟独立压测）**
  ```bash
  E001_DURATION_SECONDS=600 E001_CONCURRENCY=500 E001_THINK_MS=5000 E001_RAMP_MS=10000 \
  E001_ADMIN_TOKEN=... E001_STUDENT_TOKEN=... E001_CONTEXT_KEY_B64=... \
  E001_OUTPUT_DIR=<evidence-dir> node E001LoadTest.mjs
  ```
  输出 `tn-e-001-report.json`、`tn-e-001-raw.csv`；P95 SLO 300ms、成功率 99.9%。二期 30000 QPS 联合混合压测（含十路视频 30 分钟）按 SRS 随 P1 十路就绪后执行。

- **TN-E-005 / TN-E-006（1000 条工单+事件报告性能与源表对账，真实 MySQL/JAR）**
  ```bash
  E56_BASE_URL=http://127.0.0.1:28085 E56_ADMIN_TOKEN=... \
  E56_FROM=2026-12-16T00:00:00Z E56_TO=2026-12-16T00:16:39.999Z \
  E56_STORAGE_DIR=<service-cwd>/target/reports E56_OUTPUT_DIR=<evidence-dir> \
  MYSQL_HOST=127.0.0.1 MYSQL_PORT=13306 MYSQL_USER=svc_governance_app \
  MYSQL_PWD='<app password>' MYSQL_DB=campus_governance_nfr \
  python e005_e006_real_check.py
  ```
  输出 `tn-e-005-real.json`、`tn-e-006-real.json`。

- **TN-E-007（重复提交幂等 + 真实重启演练）**
  ```bash
  E007_BASE_URL=http://127.0.0.1:28085 E007_ADMIN_TOKEN=... E007_STUDENT_TOKEN=... \
  E007_CONTEXT_KEY_B64=... E007_STOP_CMD='<stop service cmd>' E007_START_CMD='<start service cmd>' \
  E007_OUTPUT_DIR=<evidence-dir> MYSQL_HOST=127.0.0.1 MYSQL_PORT=13306 \
  MYSQL_USER=svc_governance_app MYSQL_PWD='<app password>' MYSQL_DB=campus_governance_nfr \
  node e007_restart_drill.mjs
  ```
  输出 `tn-e-007-restart.json`。

- **TN-E-012（独立部署复现与清单检查）**
  ```bash
  E12_BASE_URL=http://127.0.0.1:28085 E12_ADMIN_TOKEN=... E12_STUDENT_TOKEN=... \
  E12_JAR_PATH=services/governance-service/target/governance-service-0.1.0-SNAPSHOT.jar \
  E12_MIGRATION_DIR=database/governance/migration E12_OUTPUT_DIR=<evidence-dir> \
  python e012_deploy_check.py
  ```
  输出 `tn-e-012.json`。

- **TN-E-002 ~ TN-E-004、TN-E-008 ~ TN-E-011**：在 `services/governance-service` 目录执行
  ```bash
  mvn -Dnfr.evidence.dir=<evidence-dir> -Dtest='NfrE*Test' test
  ```
  输出 `tn-e-002.json` ~ `tn-e-011.json`（不含 001/007-restart）。
