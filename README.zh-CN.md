<div align="center">

# Keel（龙骨）

**为 Minecraft 多人游戏提供 QUIC 传输。**

[English](README.md) · 简体中文

</div>

> [!WARNING]
> 项目处于早期开发阶段。Fabric 1.21.1 已支持通过 QUIC 登录和游玩。
> QUIC 使用流式 zstd 压缩，再按原版登录流程加密。TCP 沿用原版压缩与加密。

## 试用 QUIC

客户端和服务端都安装 Mod，放行与 Minecraft TCP 端口同号的 UDP 端口，然后正常进服。
客户端日志会显示 `QUIC connected to`，服务端会显示 `QUIC accepted from`。
服务器列表刷新也会建立 QUIC 连接，验证进服时请核对服务端接收连接的地址、端口与玩家登录日志是否一致。

- 客户端优先尝试 QUIC。默认 250 毫秒后若握手仍未完成，TCP 并行建连，先就绪的一方负责登录。
  QUIC 提前失败时会立即尝试 TCP。`connect.tcpDelayMillis` 设为 0 可同时开始，设为 QUIC 超时时间可恢复串行等待。
- 同一 IP 协议族内切换网络时，客户端会优先尝试迁移现有连接。
  QUIC 空闲超时（默认 8 秒）或收到无状态重置后，Keel 最多再用 15 秒尝试恢复原会话。
  游戏界面会提示正在恢复连接，成功后提示保留 2 秒。
  F3 和 `/keel stats` 中的 `recovering` 表示恢复中，`resumed N` 表示已恢复 N 次。
- 宽限期内玩家仍在世界中，游戏超时和队列上限仍然生效。主动退出、被踢或服务器重启会终止会话。
  详见[恢复限制](docs/architecture.md#session-recovery)。
- 未安装 Mod 的玩家仍可通过原版 TCP 进服。
- 按 F3 可查看传输方式、延迟、丢包和流量速率。管理员可使用 `/keel stats`、`/keel packets`
  和 `/keel trace`，详见[网络测量](docs/measurement.md)。
- 在 `config/keel.properties` 中设置 `quic.enabled=false` 可禁用 QUIC，`connect.quicTimeoutMillis` 控制握手超时。
  如需单独的 UDP 端口，两端都要设置 `quic.port`，默认值 `0` 表示沿用 TCP 端口号。
- 本地构建只包含当前平台的原生库。两端请分别使用与各自系统和架构匹配的构建，原生库加载失败时会使用原版 TCP。
- `quic.resumeGraceSeconds` 控制本端的恢复宽限期，范围为 0 到 15 秒，默认 15 秒。
  设为 0 可关闭本端恢复和回放缓存。恢复成功需要两端都保留原会话。
- `compression.play=true` 默认开启[实体同步与光照增量压缩](docs/measurement.md#play-traffic)。
  双方协商成功后，服务端无损压缩实体移动、朝向、速度、传送及独立光照更新。
  不改变视距、同步频率或游戏逻辑。任一端设为 `false` 即可关闭，区块缓存仍可独立使用。
- `chunkCache.enabled=true` 默认开启[区块去重](docs/architecture.md#chunk-deduplication)，需要两端都支持。
  每条连接在两端各缓存最多 8 MiB 的区块数据，任一端设为 `false` 即可关闭。
  缓存未命中时，Keel 会根据相邻方块预测调色板索引。收益不足的区段保留原始数据交给 zstd 压缩。
  客户端和服务端请使用同一构建。参见[原版对照测试](docs/measurement.md#vanilla-comparison)。
  F3 和 `/keel stats` 显示分段命中率、跨登录缓存引用次数、差量分段数、zstd 压缩前的净节省量和会话缓存数据量。
- 服务端默认开启 [区块差量传输](docs/measurement.md#terrain-revisits)（`chunkCache.delta=true`）。
  客户端已有旧分段时，可只发送改动的字节。每个 QUIC 监听端口最多保留 32 MiB 的地形和光照数据，
  所有连接共享。设为 `false` 可关闭这部分历史缓存和差量发送。
- 客户端默认开启 `chunkCache.persistent=true`，将地形和光照分段保存到 `.keel/terrain/`。
  按服务器和玩家隔离，最多保留 8 份快照，每份最多 16 MiB 数据。剩余空间会保留更早登录的分段。
  客户端在本地记录分段的大致位置。再次登录后，收到附近区块时才向该服发送相关区域的分段标识，
  最多 32 KiB，清单中不包含坐标。
  设为 `false` 可关闭磁盘读写和摘要发送。退出游戏后删除该目录即可清空缓存。
- 服务端默认开启 `chunks.prioritize=true`，优先发送玩家附近的区块。
  高速移动时根据实际位移和往返延迟预测路线，侧头观察时仍优先发送沿途区块。
  服务端根据 QUIC 拥塞窗口、往返延迟和近期压缩大小[调整每批区块数量](docs/measurement.md#play-latency-during-chunk-loading)，
  在连接恢复期间或发送队列拥堵时暂停新批次。
  多人同时通过 BBR 加载地形时，服务端按活跃发送人数分配字节额度，并根据排队延迟调整总量。
  参见[多人弱网测试](docs/measurement.md#multiplayer-chunk-loads)。
- 新配置默认使用 `quic.congestion=bbr`。开启 `chunks.prioritize=true` 时，服务端会在往返延迟升高时减少区块发送量，
  缩短交互包的排队时间。已有配置会保留原来的选择。要在已有服务器上启用，请将 `quic.congestion` 改为 `bbr` 并重启。
  也可选择 `cubic` 或 `newreno`。参见[加载耗时、游戏延迟和 UDP 流量对照](docs/measurement.md#comparing-congestion-controllers)。
- 两端分别通过 `compression.level`（默认 3）和 `compression.windowLog`（默认 22，即 4 MiB）设置发送压缩参数。
  窗口超过对端的 `compression.maxPeerWindowLog`（默认 24，即 16 MiB）时会回退到 TCP。

## 构建

需要一个 JDK（Gradle 会自动为自己下载 JDK 25）和 Rust stable 工具链。

```sh
./gradlew build            # 构建原生库、Java 模块和 mod jar
cd native && cargo test    # Rust 单元测试与本地回环测试
```

mod jar 输出在 `platform/modern/versions/<版本>/build/libs/`。

## 文档

- [架构](docs/architecture.md)
- [线协议](docs/protocol.md)
- [网络测量](docs/measurement.md)：统计信息、数据包录制与弱网模拟器
- [贡献指南](CONTRIBUTING.md)

## 许可证

[Apache License 2.0](LICENSE)
