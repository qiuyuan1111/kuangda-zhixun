# B 模块云端识别

现有服务器已部署，监听 SSH 端口 22222。普通同学运行本地联调启动器即可，仅 B 负责人维护本目录。客户端从 `services/monitor-service/remote/endpoint.json` 读取连接地址，用 `host.pub` 核对服务器身份。每个人分别使用自己的私钥，不共享管理员凭据。

## 维护已有环境

受限账号 `seatview` 只允许 `campus-vision-v1` 协议，禁用转发、终端和文件传输。`relay.py` 仅转发 `health` 和 `infer`。systemd socket 使用本机 Unix 套接字，后台 `seatb` 在共享进程中运行 CPU 识别，减少多位同学同时加载模型的内存开销。四秒内完全相同的录像取帧请求可复用一次结果。服务器不向队友返回图像。

当前部署已支持跨网络访问，成员只需把 SSH 公钥发给 B 负责人授权，无需登记公网 IP。旧版按来源 IP 限定的服务器可使用 `python3 grant.py allow <公钥.pub> [公网IPv4]` 追加 `from="<IPv4>/32"`；不传 IPv4 时不限制来源地址。撤销使用 `revoke`，参数相同，且云端防火墙仍需放行对应 TCP 端口（默认 22222）。不要共享私钥或管理员凭据。

用 `systemctl status campus-ten.socket campus-ten.service` 查看状态。启动后可调用 `health` 核对版本，使用 0 到 19 的采样序号读取 L01–L08、S01、S02 的逐座识别结果。视频标注与室内布局版本必须一致。不要把模型、原始视频或私钥提交到 Git。

## 仅供全新主机部署

Ubuntu 24.04 x86_64，预装 Python 3.12、python3-venv、OpenSSH、systemd、libgomp1。把 `remote_server` 目录和 `services/monitor-service/monitor`、`services/monitor-service/remote/bindings.json` 一起带到管理员控制的路径，通过私有渠道准备授权素材。素材下 `videos` 包含十个同名 MP4，`models` 包含 `general.onnx`、`person.onnx` 及 `A103`、`B102`、`B204`、`C104` 四个 NPZ。`source-bindings.json` 保留原机位标定，`remote/bindings.json` 对应十间独立演示教室，程序会校验素材摘要和发布指纹。

在新机检查脚本后，以管理员运行 `python3 prepare.py 素材目录`，安装到 `/srv/seat-b`；该脚本从仓库 `services/monitor-service/monitor/` 复制 B 模块运行源码，从 `remote/bindings.json` 复制客户端一致的绑定清单。然后运行 `python3 setup.py` 安装本机 Unix 套接字与受限账号，再按上节授权。更换服务器时由管理员核验并更新 `remote/endpoint.json` 和 `remote/host.pub`，主机公钥行别名为 `seat-vision`。此步骤不适用于已经安装好的 ECS，新机从零部署尚未在第二台机器验证。
