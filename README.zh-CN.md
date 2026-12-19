<div align="center">

# NetTest

**为 Minecraft 多人游戏提供 QUIC 传输与流式压缩。**

[English](README.md) · 简体中文

</div>

> [!WARNING]
> 项目处于早期开发阶段（`0.1.0-alpha`）。原生传输层和协议已经在测试中跑通，
> 但还没有接入 Minecraft。"NetTest" 是暂定名。

## 它做什么

NetTest 需要客户端**和**服务端同时安装。它替换的是 Minecraft 的网络传输层，游戏协议本身不变：

- **同端口 QUIC**：服务端在原 TCP 端口号上额外监听 UDP。装了 NetTest 的客户端默认先尝试 QUIC，
  连接失败或超时再改用 TCP。没装 mod、或者所在网络封了 UDP 的玩家，照常走 TCP 进服。
- **流式压缩**：用整条连接共享的 zstd 上下文替代原版逐包的 zlib，后面的数据可以引用前面
  发过的内容。走 TCP 时同样生效。
- **对其他 mod 透明**：Minecraft 自己的 Channel 初始化器和处理器照常运行，mod 的数据包原样传输。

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
- [贡献指南](CONTRIBUTING.md)

## 许可证

[Apache License 2.0](LICENSE)
