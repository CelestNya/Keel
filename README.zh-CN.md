<div align="center">

<img src="docs/keel.svg" width="128" height="128" alt="Keel（龙骨）">

# Keel（龙骨）

**为 Minecraft 多人游戏提供 QUIC 传输。**

[English](README.md) · 简体中文

</div>

> [!WARNING]
> 项目处于早期开发阶段，提供 Minecraft 1.21.1 和 26.3 的 Fabric 构建，以及 1.21.1 的实验性 NeoForge 构建。
> 26.3 的客户端和服务端均需 Java 25 和 Fabric Loader 0.20.1 或更高版本。
> QUIC 和增强 TCP 使用流式 zstd 压缩，再按原版登录流程加密。原版 TCP 沿用原有压缩与加密。

## 试用 QUIC

客户端和服务端都安装 Mod，放行与 Minecraft TCP 端口同号的 UDP 端口，然后正常进服。
客户端日志会显示 `QUIC connected to`，服务端会显示 `QUIC accepted from`。
服务器列表刷新也会建立 QUIC 连接，验证进服时请核对服务端接收连接的地址、端口与玩家登录日志是否一致。

- 客户端优先尝试 QUIC。默认 250 毫秒后若握手仍未完成，TCP 并行建连，先就绪的一方负责登录。
  QUIC 提前失败时会立即尝试 TCP。`connect.tcpDelayMillis` 设为 0 可同时开始，设为 QUIC 超时时间可恢复串行等待。
- 如果 TCP 先建立，默认开启的 `tcp.enabled=true` 会在登录阶段协商 **Keel TCP**。两端均需安装 Mod 并加载原生库，
  仅需游戏原有的 TCP 端口。原版客户端会拒绝查询，原版服务器不会发起查询。查询多花一次往返和服务端调度时间。
  设 `quic.enabled=false` 可以单独测试 TCP。任一端关闭 `tcp.enabled` 只停用增强协商，不会关闭原版 TCP 监听。
  透明 TCP 转发可用；会解析游戏协议的代理需要专门适配，未适配时请关闭增强协商。
- 使用 QUIC 时，同一 IP 协议族内切换网络，客户端会优先尝试迁移现有连接。
  QUIC 空闲超时（默认 8 秒）或收到无状态重置后，Keel 最多再用 15 秒尝试恢复原会话。
  游戏界面会提示正在恢复连接，成功后提示保留 2 秒。
  F3 和 `/keel stats` 中的 `recovering` 表示恢复中，`resumed N` 表示已恢复 N 次。
- 宽限期内玩家仍在世界中，游戏超时和队列上限仍然生效。主动退出、被踢或服务器重启会终止会话。
  详见[恢复限制](docs/architecture.md#session-recovery)。
- 未安装 Mod 的玩家仍可通过原版 TCP 进服。
- NeoForge 专用服开启 `advertiseDedicatedServerToLan=true` 时，若只监听回环地址（例如 `server-ip=127.0.0.1`），
  局域网房间公告仅发给本机。其他绑定地址沿用 NeoForge 的局域网组播。
- 在游戏中按住 `F3` 再按 `K`，或单按反斜杠 `\`，开关左上角的流量面板。Mac 若将 F3 用作系统快捷键，可试 `Fn+F3+K`。
  在「控制 → 按键绑定」中修改组合键的第二个键（26.3 在「调试」下，1.21.1 在「杂项」下），或在「杂项」下修改单键。
  26.3 会跟随游戏的调试修饰键。面板、F3 网络统计和按键名跟随游戏语言（简体中文或英文）。
  `F1` 会隐藏 HUD。单人世界使用本地连接，只显示状态，不计算网络流量。
  面板每秒更新，速率取近 5 秒平均值，累计流量从连接建立开始计算。客户端对同一批游戏包抽样模拟原版
  zlib 压缩（默认阈值 256 字节），与 Keel 实测数据流比较；负节省率表示多用流量。
  登录时的大型模组同步可能使预估值和累计节省率产生明显偏差。可用原版 TCP 连接[核对基准](docs/measurement.md#checking-the-hud-estimate)。
  UDP 收发量单独列出，包含 QUIC 开销和重传，不含 IP/UDP 包头。增强 TCP 显示节省率但不显示 UDP，原版 TCP 仅显示实测值。
- 按 F3 可查看传输方式和流量速率。管理员可用 `/keel status` 查看原生库状态、实际监听的 UDP 端口和三种连接的数量，
  也可使用 `/keel stats`、`/keel packets`
  和 `/keel trace`，详见[网络测量](docs/measurement.md)。
- 在 `config/keel.properties` 中设置 `quic.enabled=false` 可禁用 QUIC，`connect.quicTimeoutMillis` 控制握手超时。
  如需单独的 UDP 端口，两端都要设置 `quic.port`，默认值 `0` 表示沿用 TCP 端口号。
- 客户端和服务端按各自的 Minecraft 版本和模组加载器选择发行 Jar，原生库加载失败时会使用原版 TCP。
  在 Windows 上开服时，请在防火墙中允许游戏端口的 UDP 入站流量，重启后检查服务端日志是否出现 `QUIC listening on udp/`。
- `quic.resumeGraceSeconds` 控制本端的恢复宽限期，范围为 0 到 15 秒，默认 15 秒。
  设为 0 可关闭本端恢复和回放缓存。恢复成功需要两端都保留原会话。
- `/keel diagnose`、`/keel chunks` 和 `/keel performance` 显示当前连接的排队、区块确认和编解码耗时。
  `/keel payloads` 按压缩前流量列出模组通道，不录制包内容。
- `compression.play=true` 默认开启[实体同步与光照增量压缩](docs/measurement.md#play-traffic)。
  双方协商成功后，服务端无损压缩实体移动、朝向、速度、传送及独立光照更新。
  如果多个模组通道交错发送小包，双方支持时还会用短编号代替重复的下行通道名，无需模组注册表或额外等待。
  不改变视距、同步频率或游戏逻辑。任一端设为 `false` 即可关闭，区块缓存仍可独立使用。
- `payloadCache.channels` 默认留空。若要缓存大型**公开**同步数据，在两端明确列出可信的通道名，
  例如 `payloadCache.channels=example:public_recipes,example:public_tags`。需要开启 `compression.play`。
  客户端会在 `.keel/terrain/public/` 下每份快照最多保存 512 KiB 正文，并向服务端发送内容标识。
  请勿添加含有凭据、私人信息或玩家专属数据的通道。清空该项可停用此功能。
- `chunkCache.enabled=true` 默认开启[区块去重](docs/architecture.md#chunk-deduplication)，需要两端都支持。
  `chunkCache.retention=true` 将每端每连接的会话缓存数据上限提高到 10 MiB，
  全部分段命中时使用[紧凑的重访记录](docs/measurement.md#revisit-and-payload-replay)，不延迟原版卸载。
  任一端关闭 `chunkCache.retention` 时沿用 8 MiB 和普通分段引用。关闭 `chunkCache.enabled` 则停用区块去重。
  缓存未命中时，Keel 会根据相邻方块预测调色板索引和光照亮度。参见[首次加载对照](docs/measurement.md#cold-grid-replay)。
  **开发版网格格式已变更，客户端和服务端必须同时更新。**
  F3 和 `/keel stats` 显示分段命中率、跨登录缓存引用次数、差量分段数、zstd 压缩前的净节省量和会话缓存数据量。
- 服务端默认开启 [区块差量传输](docs/measurement.md#terrain-revisits)（`chunkCache.delta=true`）。
  客户端已有旧分段时，可只发送改动的字节。每个 QUIC 或增强 TCP 监听器最多保留 32 MiB 的地形和光照数据，
  包含[多人共享的空间编码结果](docs/measurement.md#concurrent-chunk-loads)。相同分段可复用同一份字节，
  各连接的缓存编号仍然独立。设为 `false` 可关闭这部分历史缓存、编码复用和差量发送。
- 客户端默认开启 `chunkCache.persistent=true`，将地形和光照分段保存到 `.keel/terrain/`。
  按服务器和玩家隔离，最多保留 8 份快照，每份最多 16 MiB 数据。剩余空间会保留更早登录的分段。
  客户端在本地记录分段的大致位置。再次登录后，收到附近区块时才向该服发送相关区域的分段标识，
  最多 32 KiB，清单中不包含坐标。
  `chunkCache.regionalOffers=true` 允许双方在玩家移动时分最多四批发送清单，总额度保持不变。各维度分别保存快照。
  将 `chunkCache.persistent` 设为 `false` 可关闭地形缓存读写和摘要发送。退出游戏后删除该目录即可清空缓存。
- 服务端默认开启 `chunks.prioritize=true`，优先发送玩家附近的区块。
  高速移动时根据实际位移和往返延迟预测路线，侧头观察时仍优先发送沿途区块。
  服务端根据 QUIC 拥塞窗口、往返延迟和近期压缩大小[调整每批区块数量](docs/measurement.md#play-latency-during-chunk-loading)，
  在连接恢复期间或发送队列拥堵时暂停新批次。增强 TCP 根据原版区块确认和 Netty 可写状态限制积压批次。
  多人同时通过 BBR 加载地形时，服务端按活跃发送人数分配字节额度，并根据排队延迟调整总量。
  参见[多人弱网测试](docs/measurement.md#multiplayer-chunk-loads)。
- QUIC 和增强 TCP 默认启用 `chunks.interactionAware=true`，在攻击、挖掘、使用物品、放置方块和点击容器后为交互留出带宽。
  [增强 TCP](docs/measurement.md#tcp-interaction-replay) 根据登录查询的往返耗时和未确认批次数量缩小区块批次。
  默认持续 `chunks.interactionHoldMillis=500` 毫秒，`chunks.targetQueueMillis=40` 是目标排队时间，不是延迟保证。
  `chunks.flightDeferral=true` 在持续高速飞行时[短暂延后即将离开视距的后方区块](docs/flight.md)，最多 10 个 tick。
  两项均由服务端控制，需要 `chunks.prioritize=true`。
- `chunkCache.heightmaps=true` 默认协商[高度图无损预测](docs/terrain-codecs.md)。QUIC 带宽紧张时，可在两端开启
  `compression.adaptive=true`，允许服务端临时对地形使用 [Zstd 6](docs/adaptive-compression.md)。该功能需要区块缓存、
  服务端区块调度和 `compression.level=3`，会额外消耗 CPU 和内存，默认关闭。
- 新配置默认使用 `quic.congestion=bbr`。开启 `chunks.prioritize=true` 时，服务端会在往返延迟升高时减少区块发送量，
  缩短交互包的排队时间。已有配置会保留原来的选择。要在已有服务器上启用，请将 `quic.congestion` 改为 `bbr` 并重启。
  也可选择 `cubic` 或 `newreno`。参见[加载耗时、游戏延迟和 UDP 流量对照](docs/measurement.md#comparing-congestion-controllers)。
- 两端分别通过 `compression.level`（默认 3）和 `compression.windowLog`（默认 22，即 4 MiB）设置发送压缩参数。
  窗口超过对端的 `compression.maxPeerWindowLog`（默认 24，即 16 MiB）时会回退到 TCP。

## 多平台版本

无需按操作系统区分。每个发行 Jar 均包含以下 12 个 64 位 JVM 目标：

| 系统 | 架构 |
|---|---|
| Windows、macOS、Linux（musl） | x86_64、ARM64 |
| Linux（glibc） | x86_64、ARM64、RISC-V 64、龙芯 LoongArch64 |
| Android（Java 版启动器） | ARM64 |
| FreeBSD | x86_64 |

多平台 Jar 按 CPU 架构分组压缩。首次启动会顺序解码到目标库，只将与 JVM 匹配的库写入磁盘并加载。
以后启动先校验缓存，内容一致就跳过解压，损坏时从 Jar 重新提取。整个过程不需要联网。
打包 JNI 库不代表对应平台一定有可用的 Java 21/25、游戏启动器和图形依赖。
Android 支持仍属实验性，需要允许加载原生库的 Java 版启动器，不适用于基岩版。
在 Linux 上通常自动识别 libc；若启动器限制了检测，可按实际运行环境指定 `-Dkeel.libc=gnu`、`musl` 或 `bionic`。

## 构建

需要一个 JDK（Gradle 会自动为自己下载 JDK 25）和 Rust stable 工具链。

```sh
./gradlew build            # 构建原生库、Java 模块和 mod jar
./gradlew :platform:modern:26.3-fabric:build  # 仅构建 26.3 Fabric 版
cd native && cargo test    # Rust 单元测试与本地回环测试
```

开发构建默认只含本机原生库，输出在 `platform/modern/versions/<版本>/build/libs/`。
发行构建可手动运行 GitHub Actions 的 **Cross-platform jars**，或在配置好[交叉编译工具链](docs/native-bundles.md)
的 macOS 上运行以下命令。成品保存在 `build/bundles/`，每个 Minecraft 版本与加载器组合一个 Jar。

```sh
./gradlew build collectModJars -Pkeel.natives=release
```

## 文档

- [架构](docs/architecture.md)
- [线协议](docs/protocol.md)
- [网络测量](docs/measurement.md)：统计信息、数据包录制与弱网模拟器
- [贡献指南](CONTRIBUTING.md)

## 许可证

[MIT 许可证](LICENSE)
