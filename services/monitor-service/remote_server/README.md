# B 模块云端识别

现有服务器已部署，监听 SSH 端口 22222。普通同学运行本地联调启动器即可，仅 B 负责人维护本目录。客户端从 `services/monitor-service/remote/endpoint.json` 读取连接地址，用 `host.pub` 核对服务器身份。每个人分别使用自己的私钥，不共享管理员凭据。

## 维护已有环境

受限账号 `seatview` 只允许 `campus-vision-v1` 协议，禁用转发、终端和文件传输。`relay.py` 仅转发 `health` 和 `infer`。systemd socket 使用本机 Unix 套接字，后台 `seatb` 在共享进程中运行 CPU 识别，服务器不向队友返回图像。

当前部署已支持跨网络访问，成员只需把 SSH 公钥发给 B 负责人授权，无需登记公网 IP。旧版按来源 IP 限定的服务器可使用 `python3 grant.py allow <公钥.pub> [公网IPv4]` 追加 `from="<IPv4>/32"`；不传 IPv4 时不限制来源地址。撤销使用 `revoke`，参数相同，且云端防火墙仍需放行对应 TCP 端口（默认 22222）。不要共享私钥或管理员凭据。

用 `systemctl status campus-ten.socket campus-ten.service` 查看状态。启动后可调用 `health` 核对版本，使用 0 到 19 的采样序号读取 L01–L08、S01、S02 的逐座识别结果。视频标注与室内布局版本必须一致。不要把模型、原始视频或私钥提交到 Git。

## 共享十路采样

`campus-ten.service` 随主机启动，无人连接也继续运行。服务端每 30 秒按固定次序读取十路同一采样序号，0 至 19 为一轮，正常 600 秒后从 0 循环。十路共用一套模型，逐路采集时间可能有秒级差异。校验十路完整后一次发布整批观测、采集时间与判定结果。跨轮重置前帧，避免把片尾和片头当作连续画面。单路失败保留上一个完整批次，下次重试该序号。超载时不堆积补采，最早一帧超过 90 秒就拒绝提供旧数据。

- `health` 返回 `timeline=1`，首轮 200 个采样点全部完成后 `archive_ready=true`。
- `{"op":"infer","mode":"latest","after":""}` 返回最新十路。传入上次的 `id`（进程标识与递增批号）可只收未变提示。冷启动尚无完整批次时返回 `pending`。迟到和重连的客户端直接沿用服务器基于前一帧得到的座位判定。
- `{"op":"infer","mode":"archive","ref":"L01","n":0}` 只读首轮归档，保留实际采集时间。回放和当前监测可能同一时刻采集，读回时还要匹配来源与会话。
- 老客户端仍可按 `ref` 和 `n` 读取单帧，无法控制共享进度。成员需要更新公共启动器才能同步。所有响应均不含图像。

## 单机容量与复用范围

网关最多接入 24 条连接。读快照、查归档、健康检查均不进入推理队列。采样线程和旧客户端共用有界队列，最多等待 10 个不同采样点，等待中的相同请求合并。单次调用超时 25 秒，过期排队任务跳过。共享循环关闭额外预取。可从服务日志核对 `cycle`、`duration_ms`、`queue_ms`、`compute_ms`、`cache_hit`。

授权演示素材为四个实拍机位的十段固定 MP4，按十间教室独立绑定。每次循环重新解码并记录采集时间，录像、采样序号、媒体时间、帧号、形状和像素摘要全部吻合时复用检测结果。正常情况下，同一服务进程对不变的素材只计算 200 个采样点。缓存、最新整批与首轮归档仅驻留内存，不保留图像。重启会重新预热，更换模型、素材或标定须重新发布。禁止直接把固定录像的跨轮复用策略用于实时摄像头。

## 仅供全新主机部署

Ubuntu 24.04 x86_64，预装 Python 3.12、python3-venv、OpenSSH、systemd、libgomp1。把 `remote_server` 目录和 `services/monitor-service/monitor`、`services/monitor-service/remote/bindings.json` 一起带到管理员控制的路径，通过私有渠道准备授权素材。素材下 `videos` 包含十个同名 MP4，`models` 包含 `general.onnx`、`person.onnx` 及 `A103`、`B102`、`B204`、`C104` 四个 NPZ。`source-bindings.json` 保留原机位标定，`remote/bindings.json` 对应十间独立演示教室，程序会校验素材摘要和发布指纹。

在新机检查脚本后，以管理员运行 `python3 prepare.py 素材目录`，安装到 `/srv/seat-b`；该脚本从仓库 `services/monitor-service/monitor/` 复制 B 模块运行源码，从 `remote/bindings.json` 复制客户端一致的绑定清单。然后运行 `python3 setup.py` 安装本机 Unix 套接字与受限账号，再按上节授权。更换服务器时由管理员核验并更新 `remote/endpoint.json` 和 `remote/host.pub`，主机公钥行别名为 `seat-vision`。此步骤不适用于已经安装好的 ECS，新机从零部署尚未在第二台机器验证。
