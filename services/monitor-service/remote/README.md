# 云端视觉识别网关连接配置

本目录是成员本地运行 B 模块并连接负责人部署的 `campus-vision-v1` 识别服务器的默认配置。

| 文件 | 用途 |
| --- | --- |
| `endpoint.json` | 识别服务器地址、用户名和端口（默认端口 22222）；服务器地址变化时由成员修改 |
| `host.pub` | 服务器固定 Ed25519 主机公钥，用于严格主机身份校验；不得关闭校验 |
| `bindings.json` | 十路视频素材、教室、机位和座位映射及模型版本；与服务器健康检查 digest 对齐 |

## 成员准备

1. 使用本人已有的 SSH Ed25519 私钥；不要重新生成、不要提交私钥。
2. 新成员只需将自己的 SSH 公钥发给 B 负责人授权，无需登记公网 IP。
3. 私钥路径默认 `~/.ssh/id_ed25519`，也可通过 `--identity` 或 `KZ_SSH_IDENTITY` 指定。
4. 服务器地址变更时修改 `endpoint.json` 的 `host`；端口保持 22222。

## 验证连接

```bash
cd services/monitor-service
python -m monitor.remote \
  --bindings remote/bindings.json \
  --endpoint remote/endpoint.json \
  --host-key remote/host.pub \
  --identity ~/.ssh/id_ed25519 \
  --health
```

健康检查通过要求：

- `site=ECS`、`platform=Linux`
- `clips=10`
- `runtime=ab-4c6fb1431bd3ec`
- `model` 与 `bindings.json` 一致
- `digest` 与本地 `bindings.json` SHA256 一致
- `pictures=false`（服务器不返回图像）

## 回放任务

需先按 B 服务 README 配置 `B_ENV`、数据库、`B_CATALOG`、`B_RESOURCE_URL` 和 `B_SERVICE_TOKEN`，并提交对应 `REPLAY`/`VIDEO` 任务，再执行：

```bash
python -m monitor.remote \
  --bindings remote/bindings.json \
  --endpoint remote/endpoint.json \
  --host-key remote/host.pub \
  --identity ~/.ssh/id_ed25519 \
  --task <taskId> --samples 20
```

远端推理只返回座位级结果，不返回、不保存视频或图片。
