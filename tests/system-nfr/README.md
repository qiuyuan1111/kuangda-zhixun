# 系统级 SYS-NFR 验收核查脚本

本目录存放系统级非功能验收（SYS-NFR-001..015）的 Python 核查脚本。脚本只做静态核查与可复现的真实执行编排，未执行/缺口项会以 `not_executed` 记录，不伪造通过结论。

## 运行方式

```bash
# 语法检查（不生成仓库内缓存）
PYTHONPYCACHEPREFIX=/tmp/sys-nfr-pycache python -m py_compile tests/system-nfr/*.py

# 示例：执行某一项核查脚本
python tests/system-nfr/tn_sys_002_contracts_compat.py
```

依赖：Python 3.10+、`PyYAML`。部分脚本会按需调用 Maven/Java、pytest、docker、MySQL 8 等外部命令，缺失时按 `not_executed` 如实记录。

## 环境变量与默认路径

脚本不包含任何个人机器绝对路径，默认路径均由仓库位置推断或由环境变量显式提供：

| 环境变量 | 默认值 | 说明 |
| --- | --- | --- |
| `SYS_NFR_EVIDENCE_DIR` | `sys_nfr_evidence`（当前工作目录下） | 核查结果 JSON 输出目录；已在 `.gitignore` 中忽略，运行产物不得提交 |
| `WORKSPACE_DIR` | `<repo>/../code`（`ROOT.parent / "code"`） | 组长分发的工作区设计/需求/过程文档目录（可选） |
| `E_NFR_EVIDENCE_DIR` | `<repo>/../.qoder_state/e_nfr_evidence`（`ROOT.parent / ".qoder_state" / "e_nfr_evidence"`） | E 模块既有验收证据目录（可选） |
| `SYS_NFR_JAVA_HOME` / `JAVA_HOME` | 仓库内 `.run/jdk-21`（若存在） | 需要执行 Maven 的脚本（TN-SYS-006/015）优先使用该 JDK；都没有时记为 `not_executed` |
| `MAVEN_REPO_LOCAL` | `<repo>/.run/m2/repository` | Maven 本地仓库（可选） |
| `B_PYTHON` | 当前 `sys.executable` | 执行 monitor-service pytest 的 Python 解释器（可选） |
| `SYS_NFR_RUN_UNIT_TESTS` | `0` | 设为 `1` 时 TN-SYS-006 才会执行真实五模块单元测试 |
| `MYSQL_BIN_DIR` | 自动从 `PATH` 查找 `mysqld`（找不到则记录阻塞并退出非 0） | TN-SYS-012 灾备演练所需 MySQL 8 二进制目录（含 `mysqld/mysql/mysqladmin/mysqldump/mysqlbinlog`）；也可在 Linux/macOS 下将 MySQL 8 二进制加入 `PATH` |
| `SYS_NFR_KEEP_WORKDIR` | `0` | 设为 `1` 保留 TN-SYS-012 临时演练目录，便于排查 |

## 退出码约定

- 所有脚本在写入结果 JSON 后统一以 `acceptancePassed` 决定退出码：`True` 返回 `0`，存在 `failed` 或 `not_executed` 返回 `1`。
- TN-SYS-012 以 `passed` 决定退出码：通过返回 `0`，否则返回 `1`。
- 因此默认执行在存在未执行/缺口项时返回非 0，避免接入 CI/自动汇总时出现假绿；如需仅生成报告而不以退出码判定，请显式检查 JSON 中的 `summary` / `blockers` / `missingItems`。

## 平台与外部依赖说明

- TN-SYS-012 需要 MySQL 8 可执行文件与可写的临时目录；在 Windows 下使用 `mysqld.exe`/`mysql*.exe` 并附加 `creationflags`，在非 Windows 平台自动改用无 `.exe` 文件名且不传 `creationflags`，前提是 `MYSQL_BIN_DIR` 或 `PATH` 中提供对应二进制。
- TN-SYS-006/015 的 Maven 执行依赖 JDK 与 `mvn`；TN-SYS-014 的 Compose 校验依赖 `docker` CLI/daemon；缺失时会记录为 `not_executed` 并返回非 0。
- 当前 `quality-gate` 工作流仅按改动路径触发 Java/monitor/frontend 检查，尚未覆盖 `tests/system-nfr/`；如需纳入公共门禁，请按公共变更流程单独提交 `.github/` 变更。
