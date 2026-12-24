# B 模块云端识别

现有服务器已部署。普通同学运行包根目录的连接检查即可。仅 B 负责人维护此目录。客户端从 endpoint.json 读取公开连接地址，从 host.pub 核对服务器身份。每个人分别使用自己的私钥，不共享管理员凭据。

## 维护已有环境

受限账号 seatview 只允许 campus-vision-v1 协议。固定来源 IPv4，每人一把公钥，禁用转发、终端和文件传输。relay.py 仅转发 health 和 infer。systemd socket 使用本机 Unix 套接字，后台 seatb 在共享进程中运行 CPU 识别，减少多位同学同时加载模型的内存开销。四秒内完全相同的录像取帧请求可复用一次结果。服务器不向队友返回图像。

新增成员前核对其身份、公钥、当前公网出口和有效期。在云端防火墙仅为该来源 /32 放行 TCP 22。管理员在服务器上运行 python3 grant.py allow 该成员公网IPv4 该成员的公钥文件.pub。撤销使用 revoke，参数相同。换网先撤销旧授权再加新授权。撤销同时移除不再使用的云端规则。现有连接可能持续到断开。

用 systemctl status campus-ten.socket campus-ten.service 查看状态。启动后可调用 health 核对版本，使用 0 到 19 的采样序号读取 L01–L08、S01、S02 的逐座识别结果。视频标注与室内布局版本必须一致。不要把模型、原始视频或私钥提交到 Git。

## 仅供全新主机部署

Ubuntu 24.04 x86_64，预装 Python 3.12、python3-venv、OpenSSH、systemd、libgomp1。把 server 目录传到管理员控制的路径，通过私有渠道准备授权素材。素材下 videos 包含十个同名 MP4，models 包含 general.onnx、person.onnx 及 A103、B102、B204、C104 四个 NPZ。source-bindings.json 保留原机位标定，worker/bindings.json 对应十间独立演示教室。程序会校验素材摘要。

在新机检查脚本后，以管理员运行 python3 prepare.py 素材目录，安装到 /srv/seat-b。然后运行 python3 setup.py 安装本机 Unix 套接字与受限账号，再按上节逐人授权。更换服务器时由管理员核验并更新 endpoint.json 和 host.pub，其中主机公钥行的别名为 seat-vision。此步骤不适用于已经安装好的 ECS。新机从零部署尚未在第二台机器验证。