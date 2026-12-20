<div align="center">

# NetTest

**为 Minecraft 多人游戏提供 QUIC 传输。**

[English](README.md) · 简体中文

</div>

> [!WARNING]
> 项目处于早期开发阶段。Fabric 1.21.1 已支持通过 QUIC 登录和游玩。
> 当前沿用原版压缩和加密，原生 zstd 编解码器仅在测试中使用。NetTest 是暂定名。

## 试用 QUIC

客户端和服务端都安装 Mod，放行与 Minecraft TCP 端口同号的 UDP 端口，然后正常进服。
客户端日志会显示 `QUIC connected to`，服务端会显示 `QUIC accepted from`。
服务器列表刷新也会建立 QUIC 连接，验证进服时请核对服务端接收连接的地址、端口与玩家登录日志是否一致。

- 客户端默认等待 1500 毫秒。QUIC 或 NetTest 握手失败、超时时自动改用原版 TCP。游戏中掉线不会自动重连。
- 未安装 Mod 的玩家仍可通过原版 TCP 进服。
- 按 F3 可查看传输方式、延迟、丢包和流量速率。管理员可使用 `/nettest stats`、`/nettest packets`
  和 `/nettest trace`，详见[网络测量](docs/measurement.md)。
- 在 `config/nettest.properties` 中设置 `quic.enabled=false` 可禁用 QUIC，`connect.quicTimeoutMillis` 控制握手超时。
  如需单独的 UDP 端口，两端都要设置 `quic.port`，默认值 `0` 表示沿用 TCP 端口号。
- 本地构建只包含当前平台的原生库。两端请分别使用与各自系统和架构匹配的构建，原生库加载失败时会使用原版 TCP。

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
