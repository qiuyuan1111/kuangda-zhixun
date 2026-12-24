# 本地编排目录

`docker-compose.yml` 为本地联调提供 MySQL 8、Redis 7 和 Kafka 3.8（KRaft）三个基础服务：

```bash
docker compose -f deploy/compose/docker-compose.yml up -d
```

- MySQL 映射 `127.0.0.1:13306`，Redis 映射 `127.0.0.1:16379`，Kafka 映射 `127.0.0.1:19092`
- 默认账号密码只用于本机隔离联调，可通过 `LOCAL_MYSQL_PORT`、`LOCAL_REDIS_PORT`、`LOCAL_KAFKA_PORT`、`LOCAL_MYSQL_ROOT_PASSWORD`、`LOCAL_REDIS_PASSWORD` 覆盖
- 成员通常不需要手动执行本文件命令，直接运行 `python deploy/local/run.py open` 即可

本地数据库只用于开发验证，不是正式数据库实施；正式 TEST/PERF/DEMO 环境编排与部署由 CodeArts 运维流程管理。
