<div align="center">

<img src="docs/keel.svg" width="112" height="112" alt="Keel（龙骨）">

# Keel（龙骨）

**减少 Minecraft Java 版联机流量，支持短暂断网后恢复连接。**

[下载版本](https://github.com/TechCat-Team/Keel/releases) · [常用设置](#常用设置) · [实测数据](#atm10-流量实测) · [English](README.md)

</div>

Keel 通过 QUIC 或增强 TCP 传输游戏数据，利用连续数据包中的重复内容压缩流量。
重访同一区域时，客户端还能复用已接收的地形数据。跑图时，服务端优先发送附近的区块。支持区块批次回执的版本还会为放置方块、打开容器等操作留出带宽。游戏视距和规则保持不变。

**293.77 → 8.90 KiB/s** · 在 ATM10 工业基地[连续 90 秒的实测](#atm10-流量实测)中，Keel 的下行流量约为原版的 **1/33**。

<p align="center">
  <img src="docs/benchmarks/atm10-hud.jpg" width="540" alt="ATM10 游戏内的 Keel 流量面板：实测下载 8.26 KiB/s，原版预估 298 KiB/s"><br>
  <sub>另一场游戏中的流量面板。图中 97.2% 是最近 5 秒相对原版预估速率的下行节省率。</sub>
</p>

## 安装

根据 **Minecraft 版本和模组加载器**选择一个 JAR，使用 64 位 Java。

| Minecraft | 加载器 | Java | 文件名后缀 |
|---|---|---:|---|
| 1.7.10 | Forge 10.13.4.1614 | 8 | `+1.7.10-forge.jar` |
| 1.12.1 | Forge 14.22.1.2485 | 8 | `+1.12.1-forge.jar` |
| 1.12.2 | Forge 14.23.5.2864 | 8 | `+1.12.2-forge.jar` |
| 1.16.5 | Fabric Loader ≥ 0.17.3 | 8 | `+1.16.5-fabric.jar` |
| 1.16.5 | Forge 36.2.42 | 8 | `+1.16.5-forge.jar` |
| 1.20.1 | Fabric Loader ≥ 0.15.0 | 17 | `+1.20.1-fabric.jar` |
| 1.20.1 | Forge 47.4.23 及以上的 47.x 版本 | 17 | `+1.20.1-forge.jar` |
| 1.20.1 | NeoForge 47.1.106（实验性） | 17 | `+1.20.1-neoforge.jar` |
| 1.21.1 | Fabric Loader ≥ 0.15.0 | 21 | `+1.21.1-fabric.jar` |
| 1.21.1 | Forge 52.1.22 及以上的 52.x 版本 | 21 | `+1.21.1-forge.jar` |
| 1.21.1 | NeoForge ≥ 21.1.215 且 < 21.2（实验性） | 21 | `+1.21.1-neoforge.jar` |
| 26.3 | Fabric Loader ≥ 0.20.1 | 25 | `+26.3-fabric.jar` |
| 26.4 | Fabric Loader ≥ 0.20.1 | 25 | `+26.4-fabric.jar` |
| 26.4 | NeoForge 26.4.0.34-beta（实验性） | 25 | `+26.4-neoforge.jar` |

1. 从[发布页](https://github.com/TechCat-Team/Keel/releases)下载对应的 JAR，放入**客户端和服务端**的 `mods/` 目录。两端使用同一版本的 Keel。
2. 保留原有 TCP 端口。使用 QUIC 时，在服务端防火墙中放行同端口号的 UDP（通常是 `25565`）。如果使用端口映射，也要配置 UDP 转发。
3. 重启两端，照常进服。按 **F3** 查看连接方式，管理员也可以使用 `/keel stats`。

发行包内置 [12 个目标平台的原生库](docs/native-bundles.md#runtime-requirements)，无需按操作系统另外下载。

**Java 8 版本：** 五个版本均支持 QUIC、地形复用、实体更新压缩、区块优先排序、流量面板、命令和数据包录制。1.16.5 的两个加载器也支持增强 TCP，Forge 1.7.10 和 1.12.x 回退到原版 TCP。退出服务器后，搜索启动器控制台中的 `stream bytes` 可查看连接方式和本次收发字节数。

Java 8 版本默认使用 Zstd 级别 6、1 MiB 窗口，保留已有配置。用过早期测试包的玩家请检查两端的 `chunkCache.enabled` 和 `compression.play`，设为 `true` 可启用对应优化。

在[登录和传送实测](docs/benchmarks/README.md#java-8-login-and-teleport)中，首次连接时 QUIC 下行数据量比原版 TCP 少 5.57%（1.7.10）、约 36%（1.12.x）和约 44%–48%（1.16.5）。每种组合在本机回环网络上各测一次，统计包含应用层帧头，不含传输层开销。五个客户端重启后均复用了磁盘缓存。

1.20.1 及更早的版本会优先处理附近的区块。基于区块批次回执的限速和飞行延迟发送功能仅在更高的受支持版本上生效。五个 Java 8 版本在[模拟断网测试](docs/benchmarks/README.md#java-8-simulated-outage)中均在断网 10 秒后恢复了原会话，随后完成传送。

## 如何确认已生效？

| 连接类型 | 说明 |
|---|---|
| **QUIC** | 通过 UDP 连接，支持流式 Zstd 压缩和短暂断网后的会话恢复。 |
| **Keel TCP** | 通过原有 TCP 端口连接，支持流式 Zstd 压缩，适合只提供 TCP 的服务器。 |
| **Vanilla TCP** | 使用原版网络。常见原因是只有一端安装了 Keel、原生库加载失败，或两种增强传输均已关闭。 |

客户端优先尝试 QUIC。若 250 毫秒后仍未连上，TCP 会并行连接，先就绪的一方负责登录。
1.7.10 会先结束尚未成功的 QUIC 尝试，再连接 TCP。只安装一端也可以走原版 TCP，整合包里其他模组的安装要求仍然适用。

- **流量面板**：按 `F3` + `K` 或单按反斜杠 `\` 开关。所有版本都显示下载、上传、总带宽和累计流量。绿色表示节省，橙色表示多用。速率取最近 5 秒的平均值。原版流量由抽样估算，登录时大量模组同步可能使预估偏高。按 `F3` 查看缓存、解码耗时和 QUIC 连接详情。
- **局域网房主**在 1.20.1 及以上版本对局域网开放后，可以直接查看全服统计。数据每秒在本地刷新一次，人数只统计远程玩家，不计入房主。
- **OP 全服统计**：在 1.20.1 及以上版本中，双方使用支持此功能的 Keel 连接时，面板下方会显示全服带宽、本次开服以来的收发流量、预计节省量和节省率。已下线玩家的流量也计入总量。全服数据仅在打开面板时下发，约每 5 秒更新一次。
- **断线恢复**：QUIC 超时或收到重置后，最多再尝试恢复 15 秒。期间角色仍在世界中，可能受到伤害。主动退出、被踢或服务器重启会结束会话。
- **安全**：公网服务器请保持 `online-mode=true`。Keel 保留 Minecraft 的登录加密流程；QUIC 临时证书本身无法验证服务器身份。详见[安全说明](docs/protocol.md#security)。

## ATM10 流量实测

测试使用《All the Mods 10》5.3，Minecraft 1.21.1、NeoForge 21.1.215、Java 21.0.6。
一名玩家和独立服务端运行在同一台 Windows 11 电脑上，配备 **AMD Ryzen 9 9950X 和 96 GB 内存**。服务端视距和模拟距离均为 10 个区块。

| 场景 | 测量方法 | 原版 Zlib | Keel | 下行节省 |
|---|---|---:|---:|---:|
| 工业基地，含登录和加载的 150 秒 | 分别进服实测 | 52.90 MiB | 7.91 MiB | **85.04%** |
| ↳ 其中稳定运行的 90 秒 | 分别进服实测 | 293.77 KiB/s | 8.90 KiB/s | **96.97%** |
| 新世界，完整会话约 98 秒 | 同一批数据包回放 | 21.91 MiB | 11.12 MiB | **49.25%** |
| ↳ 其中创造模式飞行的 25 秒 | 同一批数据包回放 | 4.90 MiB | 1.86 MiB | **62.04%** |

工业基地稳定运行时，两轮各收到 **84,600 次方块实体更新**，均无完整区块下发。把这 90 秒分成连续 18 段，**每 5 秒的下行节省率都超过 96.5%**。
机器反复同步的相似数据特别适合流式压缩，探索新地形时节省率会随数据包组成变化。

统计的是下行应用层数据流，含分帧，不含传输协议开销。详见[实验方法、流量计数和弱网测试](docs/benchmarks/README.md)。

## 常用设置

首次启动后，在对应端的 `config/keel.properties` 中修改设置，保存后重启。通常保留默认值即可。

| 需求 | 操作 |
|---|---|
| 服务器只支持 TCP | 将 `quic.enabled` 设为 `false`，保留 `tcp.enabled=true`。 |
| UDP 使用独立端口 | 两端将 `quic.port` 设为相同端口并放行 UDP。默认 `0` 跟随游戏端口。 |
| 使用会解析游戏包且未适配 Keel 的代理 | 将 `quic.enabled` 和 `tcp.enabled` 都设为 `false`，使用原版 TCP。 |
| 关闭跨登录地形缓存 | 客户端设置 `chunkCache.persistent=false`。退出游戏后可删除 `.keel/terrain/` 清空已有缓存。 |
| 排查卡顿 | 服务端用 `/keel diagnose` 查看每 tick 耗时、排队和区块确认；用 `/keel payloads` 找出流量较大的模组通道。 |

地形缓存默认开启，客户端会向该服发送附近已缓存数据的标识。模组通道缓存默认关闭，`payloadCache.channels` 仅用于可信的公开数据。1.7.10 和 1.12.x 的通道名称区分大小写，配置时在实际名称前加 `legacy:`。
请勿将聊天、凭据或玩家专属数据加入列表，也不要公开上传 `.nttrace` 录制文件。

## 帮助与参考

- [完整配置与故障排查](docs/configuration.md) · [命令与测量方法](docs/measurement.md)
- [更新日志](CHANGELOG.md) · [反馈问题](https://github.com/TechCat-Team/Keel/issues/new/choose) · [私下报告安全问题](SECURITY.md)
- [构建与贡献](CONTRIBUTING.md) · [架构](docs/architecture.md) · [传输协议](docs/protocol.md) · [MIT 许可证](LICENSE)
