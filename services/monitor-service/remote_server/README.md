# B 模块云端识别

现有服务器已部署，监听 SSH 端口 22222。普通同学运行本地联调启动器即可，仅 B 负责人维护本目录。客户端从 `services/monitor-service/remote/endpoint.json` 读取连接地址，用 `host.pub` 核对服务器身份。每个人分别使用自己的私钥，不共享管理员凭据。

## 维护已有环境

受限账号 `seatview` 只允许 `campus-vision-v1` 协议，禁用转发、终端和文件传输。`relay.py` 仅转发 `health` 和 `infer`。systemd socket 使用本机 Unix 套接字，后台 `seatb` 在共享进程中运行 CPU 识别，服务器不向队友返回图像。

当前部署已支持跨网络访问，成员只需把 SSH 公钥发给 B 负责人授权，无需登记公网 IP。旧版按来源 IP 限定的服务器可使用 `python3 grant.py allow <公钥.pub> [公网IPv4]` 追加 `from="<IPv4>/32"`；不传 IPv4 时不限制来源地址。撤销使用 `revoke`，参数相同，且云端防火墙仍需放行对应 TCP 端口（默认 22222）。不要共享私钥或管理员凭据。

用 `systemctl status campus-ten.socket campus-ten.service` 查看状态。启动后可调用 `health` 核对版本，使用 0 到 19 的采样序号读取 L01–L08、S01、S02 的逐座识别结果。视频标注与室内布局版本必须一致。不要把模型、原始视频或私钥提交到 Git。

## 单机排队与固定录像复用

网关最多同时接入 10 条连接，使用一个推理线程和一套模型。健康检查不进入模型队列。前台取帧按到达顺序处理，排队期间同一录像的同一序号可以合并。一旦开始处理，新请求就需要下一次实际解码。队列最多容纳 10 个待处理采样点，每次调用最多等待 25 秒，超时仍未开始的任务跳过。已开始的模型计算会执行完，失败沿用 `request_not_available`。可从服务日志分别查看 `queue_ms`、`compute_ms` 和 `cache_hit`。

只对绑定清单内的固定 MP4 启用复用。每次前台处理仍重新解码并记录实际采集时间，逐项比对录像、序号、媒体时间、帧号、形状和像素摘要。匹配才复用座位检测结果和预览摘要。缓存只驻留在当前进程，最多 200 个采样点，每条序列化结果不超过 20 KiB，不保留图像、采集时间或已发布座位状态。更换模型、素材或标定后须按新版本重启，禁止将这套复用方式用于实时摄像头。

前台空闲 350 毫秒后，服务为从头或连续读取的录像预先计算下一个采样点。每路只保留一个待预取点，有前台请求排队时暂停启动新的预取任务。正在计算的单帧不能被抢占。预取不产生观测事件，也不写入当前快照。首次十路同时冷启动仍需逐帧计算。如果采集端允许分散请求，保持每路 30 秒周期并将相邻两路的起点隔开 3 秒。需要同一时刻采集的场景应单独验证首批等待时间。

## 仅供全新主机部署

Ubuntu 24.04 x86_64，预装 Python 3.12、python3-venv、OpenSSH、systemd、libgomp1。把 `remote_server` 目录和 `services/monitor-service/monitor`、`services/monitor-service/remote/bindings.json` 一起带到管理员控制的路径，通过私有渠道准备授权素材。素材下 `videos` 包含十个同名 MP4，`models` 包含 `general.onnx`、`person.onnx` 及 `A103`、`B102`、`B204`、`C104` 四个 NPZ。`source-bindings.json` 保留原机位标定，`remote/bindings.json` 对应十间独立演示教室，程序会校验素材摘要和发布指纹。

在新机检查脚本后，以管理员运行 `python3 prepare.py 素材目录`，安装到 `/srv/seat-b`；该脚本从仓库 `services/monitor-service/monitor/` 复制 B 模块运行源码，从 `remote/bindings.json` 复制客户端一致的绑定清单。然后运行 `python3 setup.py` 安装本机 Unix 套接字与受限账号，再按上节授权。更换服务器时由管理员核验并更新 `remote/endpoint.json` 和 `remote/host.pub`，主机公钥行别名为 `seat-vision`。此步骤不适用于已经安装好的 ECS，新机从零部署尚未在第二台机器验证。
