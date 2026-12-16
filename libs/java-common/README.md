# java-common（Java 公共技术能力库）

只提供技术能力：统一响应/错误码基础类型、鉴权上下文、幂等键、日志 Trace 字段、时间与序列化约定等；不包含任何模块业务逻辑，不访问数据库。

依据：`contracts/common/`（`response.schema.json`、`response_examples.json`、`errors.csv`、`log_fields.csv`、`call_policies.csv`）及组内共享的安全/规范文档。

由组长或指定公共层负责人维护；模块业务 PR 不得随手修改本库。
