# JDK21 / LWJGL3 兼容与新 API 机制收益：完整实施与验证计划

- 分支 / Worktree：`feat/jdk21-compat` @ `D:\Projects\worktrees\mod-jdk21`（基线 `ascherslink-1.7.10` = `55e181b`）
- 制定日期：2027-01-01
- 本计划吸收的历史教训：假完成计时（旧位置数区块 + 0.1s 连发 `tp`）、多变量捆绑对照（`chunkCache` 关一堆连带项、J8 与 JDK21 模组集不一致含 `hodgepodge`）、帧率锁封顶掩盖 `renderAll` 收益、外部游戏/编译进程争抢 CPU 造成 1% low 乱跳、写死端口冲突、测试存档未 `TerrainPopulated` 触发 HBM 主线程矿化、`keel.properties` 全量默认覆盖 AUTO、清理误伤他人进程/批量删除触发保护、git 抢跑（tag/Release/PR）。

---

## 0. 目标与硬红线

### 目标
1. **Spike 1（兼容性，先做）**：验证 AschersLink（含 QUIC、内置 libdeflate、LAN/人数/正版验证/白名单、自动重连）能否在 **JDK21 + LWJGL3 + RFB（RetroFuturaBootstrap）** 栈上正常启动、单人进世界、LAN 开房并与 Java 8 旧包双向互通，且 QUIC 到手能力不劣于 Java 8 基线。
2. **Spike 2（新 API 机制收益，Spike 1 过了且机器独占后才做）**：在**完全相同模组 jar 集合**与**无帧率锁**下，量化 DSA 开启的 LWJGL3 OpenGL 后端、原生贴图加载/拼接、鼠标新机制，以及探索性的 SDL_GPU（Vulkan / Direct3D 12）后端，相对 Java 8 + LWJGL2 的实际净收益。

### 硬红线（任何阶段违反即停止）
- **Git**：只在 `feat/jdk21-compat` 本地 commit；**不 push、不打 tag、不建 GitHub Release、不动 PR**。不改动 `mod` 主工作区（`D:\Projects\aschers-requiem\mod`，正交给审计会话）和主分支 `ascherslink-1.7.10`。
- **实例与上游目录**：真实 PCL2 实例 `D:\Program\PCL2\.minecraft\` 与 `D:\wbkit_perf_gd` 只读；分叉目录 `mc_opt\jdk21_fork\` 全程**只读**，所有运行写盘只发生在 `D:\Projects\aschers-requiem\runtime\jdk21_lab\` 下。
- **用户正在运行的程序**：绝不关闭/杀除用户的 VRChat、Roblox、DeepSeek、浏览器、其他会话进程或既有 Gradle daemon。清理测试 JVM 只按**本脚本自己启动并记录的 PID**（校验其命令行 `--gameDir` 在本 lab 目录内）执行 `taskkill /PID <pid> /T /F`。
- **模组默认纪律**：未经验证的改动不混进 `ascherslink-1.7.10` 主分支；本分支的任何改动均需独立验证后由用户决定是否合回。

---

## 1. 环境硬门禁（防内存挤爆与脏基准）

### 1.1 当前实测环境状态（2027-01-01 02:37）
- 物理内存 31.8 GiB，**当前可用仅约 4.55 GiB**；系统 commit 限额 57.73 GiB，**当前 commit 可用余量仅约 1.59 GiB**（用户 VRChat 私有提交约 12.2GB、Roblox 约 3.4GB、DeepSeek 与常驻应用占用大量提交内存）。
- **结论**：当前状态**严禁启动任何游戏 JVM**（照搬分叉 `-Xms8192m -Xmx8192m -XX:+AlwaysPreTouch` 会立即触发系统级 commit 耗尽/换页，既可能拖崩 VRChat，也会制造大量内存卡顿假数据）。

### 1.2 分级放行门槛（每个启动脚本开头强制自检，不达标直接退出并打印原因）
| 测试阶段 | 放行硬门槛（Python 通过 `GlobalMemoryStatusEx` + 进程扫描核验） | JVM 内存参数上限 |
|---|---|---|
| 离线编译 / 静态 ASM 验收 | `commit avail >= 3 GiB`（编译期限制 Gradle `-Dorg.gradle.jvmargs=-Xmx2g`；Rust 缓存硬链接复用，不全量重编） | 不开游戏 JVM |
| Spike 1 兼容性（串行单客户端为主） | **`commit avail >= 10 GiB` 且 `avail phys >= 8 GiB`**；启动后每 5s 复查一次，若 `commit avail < 3 GiB` 主动安全收尾本轮 | JDK21 与 Java 8 统一 **`-Xms1536m -Xmx2560m`**；**禁止 `AlwaysPreTouch`**；`renderDistance` 固定低值（8）降低内存与生成负载 |
| Spike 2 性能 A/B | 除上述外，**必须用户明确确认 VRChat / Roblox / 其他 MC 窗口 / 并行 Gradle 构建全部关闭（独占机器）**；`commit avail >= 20 GiB` 且 `avail phys >= 16 GiB` | 统一 **`-Xms4096m -Xmx4096m`**（G1GC 对照与 ZGC 对照单独分组，不混为一谈） |

---

## 2. 已知事实、假设与最小代码改动

### 2.1 已证事实（来自分叉报告、日志、字节码核实）
1. 分叉启动链（JDK 21.0.13 + RFB 1.1.1 + lwjgl3ify 3.1.3 `forgePatches` + LWJGL 3.4.3 + Angelica 2.2.54 + Hodgepodge 2.8.43-pre + 35 jar 减 NetFix/FullscreenFix，SmoothFont 保留）可进世界跑通 `steady20`/`explore20`。
2. **唯一已确认卡登录根因**：NetFix 对 `NetworkManager`（混淆名 `ej`）的 ASM5 改写 `func_74428_b` 中 `SIPUSH 1000 → 5000`。表现：服务端 30s `Disconnecting local: Took too long to log in`、客户端回 `world=0 gui=GuiMainMenu`，jcmd 显示**无 JVM 死锁**（Client thread 在 `FramePacer.parkNanos/SDL_DelayNS` 正常循环），说明客户端主循环活着但本地 FML 握手始终未完成。
3. AschersLink 现状（`55e181b`）在 `NetworkManager` 上有**两处叠加风险**：
   - Keel 原生 `NetworkTransformer`（流式 `ClassVisitor(ASM5)` + `COMPUTE_MAXS`）注入 `channelActive`（`StreamTotals.install` / `LegacyNetwork.finishRegistration`）与 `connect` 拦截（QUIC 连接）、`routeCiphers` 等；
   - 随后 `AschersLinkTransformer` **又用 `ClassNode(ASM5)` 对已被 Keel 改过的 `NetworkManager` 做第二趟整类树重编**，且包含**一模一样的 `1000 → 5000` `SIPUSH` 修改**和 `channelActive` RETURN 注入 `AschersLink.onChannelActive`。
   - 因此 AL 原版 jar 在 JDK21 栈上**踩中同一个已证雷区的概率极高**（但它是否唯一雷区，必须实测，不能预设“改完必好”）。
4. `AschersLink.onChannelActive` 只是观测性追踪（维护 `CHANNELS` 弱引用列表供 `primaryClientChannel()` 等查询），内部自带 `try/catch Throwable`，调用时机为 `channelActive` RETURN 且紧接 `LegacyNetwork.finishRegistration` 之后。

### 2.2 最小代码改动（本分支已实施，共 2 个 Java 文件）
| 文件 | 改动 | 不变的部分 |
|---|---|---|
| `dev/ascherslink/legacy/asm/AschersLinkTransformer.java` | `isTarget` 与 `apply` 中移除 `net.minecraft.network.NetworkManager`；删除 `hookNetworkManager`（连带彻底移除 `1000→5000` 与对 `NetworkManager` 的第二趟 ClassNode ASM 重编） | 其余 15 个目标类（LAN、白名单/正版验证、自动重连、FCC `LibDeflateDeflater` 替换、`EntityPlayerMP` 上 `PacingHook` 原样保留不动）、GUI 与 `KeelPlugin` 注册列表全部不动 |
| `dev/keel/legacy/LegacyNetwork.java` | 在现有 `finishRegistration(ctx)` 末尾（`register.run()` 之后）加一行纯 Java 调用 `dev.ascherslink.legacy.AschersLink.onChannelActive(ctx);`（同包跨包引用方式与该文件已有的 `ConnectRegistry` 调用一致） | `NetworkTransformer.java` **零改动**；`KeelPlugin.java` **零改动** |

### 2.3 设计要点与离线可证断言
- **`NetworkManager` 的 ASM 字节码输出与原版 Keel 100% 逐字节一致**：因为不再由第二个 ASM transformer 重编它，`onChannelActive` 改为在 Keel 已有 Java 钩子方法体内调用（时机仍是 `channelActive` RETURN 紧接 `register.run()` 之后，与原顺序一致）。Java 8 端行为变化仅为移除未验证且有害的 `1000→5000` 收包上限改写，GUI/LAN 追踪功能不变。
- **离线构建与验证（无需游戏 JVM）**：
  1. `native/target` 用硬链接从主仓已有缓存复制到 worktree（Rust 源码零改动，避免全量重编 Rust）。
  2. 离线执行 `:platform:legacy:1.7.10-forge:jar`，核验 jar 内 `KeelPlugin`、`NetworkTransformer`、`AschersLinkTransformer`、`LegacyNetwork` 编译无误。
  3. 独立 Java 静态校验器（JVM 参数 `-Xverify:all`）：
     - 断言 `AschersLinkTransformer.transform("net.minecraft.network.NetworkManager", ..., bytes)` 返回字节与输入 `Arrays.equals`；
     - 断言同一 vanilla `NetworkManager.class` 经 `NetworkTransformer.transform` 输出后，`javap -c` 反汇编显示 `channelActive` 中 `AschersLink.onChannelActive` 调用为 **0 处**（由 Java 体内调用承担）、`SIPUSH 1000` **保持原值不被改为 5000**、Keel 的 `StreamTotals.install` 与 `finishRegistration` 钩子各在；
     - 用 ASM `CheckClassAdapter`（配合 `SimpleVerifier` 仅以类层次校验，不在转换期触发类初始化）或隔离 `defineClass` 验证转换后 `NetworkManager` 无 `VerifyError`。

---

## 3. 隔离实验环境准备（全部在 D 盘 lab 目录，离线完成）

### 3.1 目录与文件映射
- Lab 根：`D:\Projects\aschers-requiem\runtime\jdk21_lab\`
  - `runtime/libraries` ← 硬链接/复制自分叉 `runtime/libraries`（约 30 MB；LWJGL3、forge universal patched 等）
  - `runtime/downloads` ← 复制自分叉 `runtime/downloads`（约 39 MB；`version.json`、`java9args.txt`、lwjgl3ify forgePatches 等）
  - `runtime/natives` ← 新建空目录（与分叉一致，LWJGL3 原生库由 lwjgl3ify 从 classpath 解包；同时核对分叉原生库解压逻辑，若启动日志报 `UnsatisfiedLinkError` 再指向 `runtime/libraries` 的 `natives-windows.jar`）
  - `base_gd` ← 分叉 `runtime/gd` 的 `config/`、`options.txt`、`shaderpacks/`、`resourcepacks/`（**排除** `logs/`、`saves/`、`.mixin.out/`、`crash-reports/`、`mods/`、`config` 里的临时探针配置）；`options.txt` 强制写 `pauseOnLostFocus:false` 并固定 `renderDistance:8`、固定光影开关状态并记录具体 `shaderPack` 值。
- `generated_classpath.txt` 处理：读分叉同名文件，将所有指向分叉 `runtime` 的绝对路径前缀统一替换为 `D:/Projects/aschers-requiem/runtime/jdk21_lab/runtime`（统一正斜杠）；**逐条断言全部文件存在（预期 93 项）**，且输出新的 `jdk21_lab/classpath.txt`。**写盘目录零引用分叉 `jdk21_fork`**（断言写检查：除 `D:/Program/PCL2/.minecraft` 下只读库与只读 `灰烬余晖.jar` 外，其余路径必须都在 `jdk21_lab` 下）。

### 3.2 Java 启动参数模板（复用分叉已跑通的参数，去掉危险项）
- `java.exe`：`C:\Program Files\Microsoft\jdk-21.0.13.103-hotspot\bin\java.exe`（与分叉完全相同二进制）。
- JVM 参数：`java9args.txt` 全部非空行原样展开（含 `RfbSystemClassLoader`、`--enable-native-access ALL-UNNAMED`、全套 `--add-opens`） + `-Djava.library.path=<lab>/runtime/natives` + `-Xms1536m -Xmx2560m -XX:+UseZGC -XX:+ZGenerational -XX:+PerfDisableSharedMem`（**去掉 `AlwaysPreTouch`**）+ `-Dlog4j2.formatMsgNoLookups=true -Dsun.stdout.encoding=UTF-8 -Dsun.stderr.encoding=UTF-8 -Dfml.queryResult=confirm -Dfml.doNotBackup=true -Dfml.readTimeout=120` + 动态端口 `-Dpackprobe.out=<本轮raw目录> -Dpackprobe.port=<P1> -Dalguiprobe.port=<P2>`。
- 主类：`version.json` 的 `mainClass`（`com.gtnewhorizons.retrofuturabootstrap.MainStartOnFirstThread`）。
- 游戏参数：`--username` 各角色不同账号（避免同名互踢）、唯一 `--uuid`、 `--gameDir <角色独立目录>`、`--tweakClass cpw.mods.fml.common.launcher.FMLTweaker`、`--width 1280 --height 720`。
- 端口管理：全部用 Python 先 `bind(('127.0.0.1', 0))` 申请空闲端口再释放；PackProbe 就绪后校验其监听 PID 与启动进程 PID 一致（防旧进程抢答）。LAN 端口同样动态申请空闲端口并由 AschersLink LAN 配置写入。
- 存档：统一从**已离线修复 `TerrainPopulated=1` 的完整预生成副本 `ABMasterPop`**（只读源 `C:\Users\CelestNya\WorkBuddy\系统空间\mc_opt\wbkit\perf\populated_save\ABMasterPop`）复制进各沙盒 `saves/ABMasterPop`，避免 HBM 主线程现场 populate 造成假卡顿/超时。**不用 `ABMaster`/`CUTSCRATCH` 未置位存档。**

### 3.3 测试模组装态（哈希清单写入 JSON 报告）
| 组名 | 基础与网络栈 | 模组数 | 说明 |
|---|---|---|---|
| `J21_AL`（主测） | 分叉已验证 35 jar 集 − `fastchunkcodec-1.0.jar` + worktree 新编的 AschersLink jar（+ `zz_packprobe_ab.jar` 外置探针仅诊断轮放） | 35（含探针则 36，正式结果记录纯净/探针分开） | 保留 Lumi、TickIndex、SmoothFont、hodgepodge、lwjgl3ify 3.1.3，无 NetFix、无 FullscreenFix、无独立 FCC（libdeflate 由 AL 内置，防重复改 `deflate()`） |
| `J8_AL`（互通对端） | 已验收 34-jar 包 `D:\Projects\aschers-requiem\releases\aschers-requiem-v0.4.3-cf.zip`（v0.4.2-perf 基座 + AL） | 34 | Java 8u514 + LWJGL2 + G1GC 跑法，含 Lumi/TickIndex/FullscreenFix，与 J21 端同 AL 逻辑 |
| `J21_AL_ORIG`（负向 sanity，可选 1 次） | 同 `J21_AL` 但 AL jar 换成未改的正式 `3115ae3d...`（含 `1000→5000` 双趟改写） | 35 | 仅跑一次确认测试台能复现卡登录；45s 早停，不重复烧时间 |

### 3.4 探针使用策略（不给 JDK21 增加新雷）
- **主力探针 `PackProbe`（`zz_packprobe_ab.jar`）**：分叉已在 JDK21 RFB 实测可用（`PING`/`STATE`/`LOAD`/`GUI close`/`CMD`/`CONNECT`/`SHARELAN`/`FLY`/`ROT`）。它不改 `NetworkManager`。
- **辅助 `AlGuiProbe`**：已核实构造函数用反射注册 `AlPingTransformer`（失败只记录 `pingRegInfo` 不崩游戏），ASM 转换目标只有 Keel 内部类与 `NetHandlerPlayServer`，**不碰 `NetworkManager`**，且 `ClassWriter` 用 `COMPUTE_MAXS`、异常兜底返回原字节。放它进来只为读 `QSTATS`（QUIC 传输方式/流字节）、`KEELCFG`（确认运行参数）、`LOADLIST`（固定绝对坐标区块计数）和干净断开 `DISCONNECT`（先 `markUserCancel` 再关真实 Keel channel 防幽灵连接）。若 `AlGuiProbe` 在 RFB 下加载异常，只记日志并降级为纯日志判据（Keel 日志含连接与 `StreamTotals` 输出），绝不因探针失败重启游戏反复试。

---

## 4. Spike 1 执行序列与预登记二分决策树（串行、早停、可复现）

所有单轮硬超时写进脚本；任何超时/失败先落盘现场（stdout 尾部、FML 日志关键字、`STATE`、jcmd 栈一次）再按 PID 清理进程。

### S1-0 测试台负向 sanity（最多 1 次，≤45s 早停，可选但强烈建议先做）
- 用 `J21_AL_ORIG`（未改 AL）进单人 `ABMasterPop`。
- 预期：在服务端 30s 左右观察到 `Took too long to log in` 或 45s 内 `world!=1`。
- 作用：证明我们的隔离测试台能真实暴露问题，后续变绿不是判据放水。若意外通过（说明原 jar 已可进），仍继续做 S1-1 对比功能完整度（QUIC 是否拿到、`1000→5000` 是否改了收包循环），记录事实。

### S1-1 主候选：JDK21 + 单趟 AL 单人进世界（1 次启动）
- 流程：启动 → 探针 `PING` 就绪（≤180s 早停）→ `LOAD ABMasterPop` → 30s 内 `STATE` 出现 `world=1 gui=none`（若弹 `GuiIngameMenu` 执行 `GUI close` 并继续判定，不误杀）→ `CMD /gamemode 1` + `FLY 1` → 传送至固定预生成目标点（间隔 5s 一次，最多 2 次，确认玩家服务端/客户端坐标到位）→ 原地稳定 15s。
- 通过判据（全部满足）：
  1. 世界加载成功且无 30s 登录超时掉回主菜单；
  2. 连续 15s `STATE` 为 `world=1`（期间每 2s 采样）；
  3. 日志确认 `ascherslink` 与 `LibDeflate` 就绪（`ldReady=true` 或 `LibDeflateDeflater` 加载无错）；
  4. `KEELCFG` 回读 `tcpDelay=1500`、`quicTimeout=4000`、`adaptive=true`（若探针不可用则从配置文件与启动日志核对）；
  5. `LOADLIST <cx> <cz> <csv>` 固定绝对坐标核心区块加载数随传送后增长（不拿旧位置数区块充数）；
  6. `MixinApplyError=0`、`VerifyError=0`、`NoClassDefFoundError=0`、`ClassCircularityError=0`，无 `[AschersLink] Transformer failed`、无未捕获 `Exception in thread "Client thread"`。

### S1-1-FAIL 预登记二分决策树（只有失败才进入，每步最多 1 次启动 + ≤45s 进世界早停，不做穷举）
- **Step B1（切网络模组，一刀切两半）**：保持 JDK21 模组集其余完全不变，把 `J21_AL` 中的 AschersLink jar 换成**未改的上游原版 Keel jar**（`keel-baseline` `c56868c` 编译物）进单人世界：
  - **情况 I：原版 Keel 也失败** → 问题在**上游 Keel 原生改动本身**与 RFB/JDK21 不兼容（与 AschersLink 自研无关）。继续二分上游 Keel 注入点（每次仅关一项）：
    - B1a：通过临时测试开关让 Keel `connect` 钩子不拦截、强制走 TCP（检验“TCP 能进而 QUIC 不能进”还是“TCP 也进不去”）；
      - **TCP 能进、QUIC 进不去** → 结论：上游 Keel 的 QUIC 连接路径在该 RFB 栈不兼容。**触发止损线**：不强塞 QUIC；记录报告，交由用户决定是否只保留 TCP 模式或放弃该 feat。
      - **TCP 也进不去** → 查 Keel `channelActive`（`StreamTotals.install` 内安装 `ChunkCache`/`PlayCompression`/ForgeUpgrade 管道）或 `routeCiphers` 加密钩子：分别二分关闭测试定位到具体注入点。定位到具体类/方法后才讨论最小兼容补丁，**不瞎改默认配置**。
  - **情况 II：原版 Keel 能进，说明问题在 `AschersLinkTransformer` 其余 15 个目标类** → 用**半分二分法**对 15 个目标分组临时跳过（通过测试专用 JVM 属性 `-Dascherslink.asm.skip=<类名前缀逗号分隔>` 控制，只加在测试分支，正式默认空字符串）：
    - 第 1 步跳一半（7–8 个），看能否进；按结果递归半分。**15 个目标最多 4 次二分启动即可精确定位到单个类**（对比逐个排除最多 15 次，节省约 70% 时间）。
    - 定位到具体类后分析该类 ASM 改写点（重点嫌疑：FCC `S21/S26` `Deflater` 类替换、或 LAN/白名单服务端类在 RFB 下的 ClassNode 栈映射），只对那一个类做最小修复并回归。

### S1-2 LAN 开房与 Java 8 客户端连入（S1-1 通过后做，最多 2 个 JVM）
- JDK21 客户端 `J21_AL` 进 `ABMasterPop` 后执行 `SHARELAN`（PackProbe 已支持）或点击原版局域网联机页（GUI 功能本身属于 AschersLink 验证点之一，先自动 `SHARELAN` 测底层互通，GUI 页另在后续人工/半自动验）。
- 确认 LAN 端口真实监听（`netstat`/TCP connect 验证）且 `config/ascherslink-lan.properties` 中设置的端口/人数/正版验证参数生效（`KEELCFG` 或 GUI 状态接口读取）。
- 启动 1 个 Java 8 客户端（`J8_AL`，内存 `-Xms1536m -Xmx2560m`，`pauseOnLostFocus:false`）执行 `CONNECT 127.0.0.1:<lanPort>`（本机直连，不经中继限速/丢包，先验证纯净协议互通）：
  - 通过判据：Java 8 客户端 30s 内进世界（`world=1`），固定目标区块加载数 >0，连续 15s 在线不掉线，`QSTATS`/日志记录传输协议（QUIC 或 `Keel_TCP`），双端日志 0 致命异常。
- 完成后先断干净连接（显式关闭真实 channel）再按 PID 关 Java 8 客户端。

### S1-3 跨版本互连：JDK21 AL 客户端 → Java 8 AL 服务端（复用 S1-2 形态反转角色）
- 优先使用**轻量 Java 8 Forge 独立服务端（dedicated server）**跑 `J8_AL` 网络模组环境（若 `mc_opt/wbkit/dedicated_test` 或 `mp_srv` 已有现成 Forge 1.7.10 服务端环境则复制到 `jdk21_lab` 下加 AL jar 并配置 `online-mode=false`、视距 8；无现成环境则用 1 个 Java 8 客户端 `J8_AL` 开 LAN 充当服务端）。
- JDK21 客户端 `J21_AL` `CONNECT` 该 Java 8 服务端：
  - 通过判据：30s 进世界、区块加载、15s 在线稳定、记录协议（QUIC 直连优先；若掉 TCP 查日志原因区分参数还是原生库/QUIC 栈问题）。
  - **原生 JNI 检查**：若 JDK21 报 `UnsatisfiedLinkError` 或 Keel native 加载失败，单独定位 JDK21 下 native DLL 提取/加载路径（`java.library.path` 或 jar 内 natives 释放到临时目录逻辑），这是 Java 版本升级最常见的非 ASM 卡点。

---

## 5. Spike 2：新 API 机制收益 A/B（严格前置条件，不在拥挤环境下跑）

### 5.1 启动前提（缺一不可）
1. Spike 1 全部通过，且 AschersLink 在 JDK21 上能拿到 QUIC（否则“用 Keel 弱网栈 + 新渲染 API”的整体价值大幅缩水，需先报告用户再决定是否只测纯渲染栈）。
2. **用户明确确认机器已清空**：VRChat、Roblox、其他 MC 窗口、其他 Gradle 编译任务全部关闭；`commit avail >= 20 GiB` 且 `avail phys >= 16 GiB`；后台 CPU 空闲占用低。

### 5.2 测试臂（模组 jar 哈希清单完全一致，唯一变量是受测项）
| 臂 | 栈与参数 | 验证的机制 | 模组一致性处理 |
|---|---|---|---|
| **B0** | Java 8 + LWJGL2.9.1 + G1GC + 同一 AL 兼容网络配置（去 `1000→5000` 对齐行为） | 基线（Java8 下 GLSM 走 `DSAUnsupported` 绑定回退） | 与 B1 使用**完全相同**的模组 jar 集合与版本（含相同版本 `hodgepodge`、`lwjgl3ify` 是否能在 Java8 加载需核实：lwjgl3ify 官方支持在 Java8 启动后 relaunch，纯 Java8 基线**不放** `lwjgl3ify`/`forgePatches`——因此 B0 与 B1 必然相差 `lwjgl3ify` 自身，这是栈的一部分；**其余全部第三方模组（hodgepodge、Lumi、TickIndex、SmoothFont 等）保持逐字节相同**，不再犯 J8 缺 hodgepodge 的错） |
| **B1** | JDK21 + LWJGL3 OpenGL（确认 `enabling DSA` 日志）+ ZGC（与 B0 G1GC 的对比标为“整栈对比”，另加一臂 B1-G1GC 用于分离运行时 JIT/GC 与 LWJGL3/DSA 渲染机制的贡献） | DSA（18/21 方法免全局 bind/`glGet`）+ LWJGL3 后端 + 776 个 v17 类 | 与 B0 同模组 jar 哈希清单 |
| **B2** | B1 + `config/lwjgl3ify.cfg` `B:rawMouseInput=true`（单变量） | 原始鼠标输入（绕过 OS 加速）与 GLFW 输入队列 | 仅配置一项不同 |
| **B3（探索臂，单列不混主对比）** | B1 + `-Dangelica.sdlgpu.enable=true -Dangelica.sdlgpu.driver=d3d12`（失败换 `vulkan` 各最多 1 次冒烟） | SDL_GPU（D3D12/Vulkan）后端 + 独立呈现线程（若启用） | 仅 JVM 参数不同；日志若显示回退 OpenGL 立即标记该臂无效 |

- **B1-G1GC 补充臂（强烈推荐）**：B0 是 Java8 G1GC，B1 是 JDK21 ZGC，直接比会把 JVM/GC 差异混入 LWJGL3/DSA 收益。加一臂 `B1-G1GC`（JDK21 + LWJGL3 用 `-XX:+UseG1GC`）或让 B0 与 B1 都用 G1GC（B0 用 G1GC、B1 用 G1GC 测“纯 LWJGL3+DSA+J21 编译器”增量；另列一组 `B1-ZGC` 看 GC 单独贡献）。**主判据采用同 GC（G1GC vs G1GC）臂**，ZGC 组单列参考——把“换 API”与“换 GC”彻底解耦。
- **堆大小统一**：B0/B1/B2/B3 全部 `-Xms4096m -Xmx4096m`（不预触摸），消除 `Xms8g vs Xmx4g` 或 GC 堆大小不对等。
- **画质与帧率设置**：固定 `options.txt` 模板（`renderDistance=16` 固定值各臂一致，光影状态固定——默认先关光影测裸渲染后端收益，另开一组固定光影验证光影下的收益，不混在一组；不修改任何玩家自定义光影文件本身，只在沙盒 options 里选官方内置/随包同版本包并记录）；`enableVsync:false` 且 `maxFps` 设为不限（或 `260` 以上并在日志/实测确认 `p50_ms` 不再贴死上限），让 CPU 渲染节省能真实反映到帧时间。

### 5.3 场景、采样与统计纪律
- 路线与场景：沿用分叉 `steady20 + explore20`（同种子、同预生成副本、同坐标起终点、同旋转脚本），但**所有 `tp` 后必须校验玩家坐标已到位（容差 ≤1 格）再开始计时/采样**，区块完成判据使用**固定绝对坐标列表 `LOADLIST`**（预生成已核实区块），严禁用客户端实时位置数区块造成假完成。
- 每个场景 10s 预热 + 20s 正式采样；每臂 **n=4 轮**，运行顺序采用 **B0-B1-B1-B0（ABBA）交叉**再反序一轮（消除机器温度/缓存漂移），每臂取各轮 `renderAll` 均值的中位数与极小区间。
- 指标定义统一：`renderAll` 均值与 P50/P95（ms，越低越好）、帧时间 P50/P99/max（ms，越低越好）、`1%low` 统一用 `100 / 最慢 1% 帧平均帧时(ms)`（FPS，越高越好，**不用 `1000/p99` 伪口径**）、加载/传送窗口内 `>50ms` 卡顿帧数与最大帧时间。
- **贴图加载单列计时**：在主菜单就绪后执行两次 `F3+T`（原版键位模拟或触发资源重载）用日志首尾时间戳计重载耗时，单独验证 spng + stb_rectpack 机制收益（n=5 次重载取中位数，不掺进帧率指标）。
- **过关线（预登记，测完不改标准）**：
  - 主对比（同 G1GC 下）B1 vs B0：`renderAll` 均值降幅 **≥12%** 且各轮区间不重叠；或 `explore20` `1%low` 提升 **≥15%**（区间不重叠）；或加载/传送 `>50ms` 帧数显著减少且 `renderAll` 不劣化超过 5%。
  - B3（SDL_GPU）必须在 B1 基础上**额外**明显胜出（renderAll 再降 ≥10% 或帧时间 P99 再降 ≥15%）且 20 分钟运行无渲染崩溃/明显材质错误（截图抽核 + 日志），才可作为后续候选特性。

---

## 6. 产物、报告与 Git 纪律

- 测试原始结果：`mc_opt/ab_lab/JDK21_COMPAT/`（`results.json` + 每轮 stdout/FML 日志索引 + 模组哈希清单 + 实际 JVM 参数数组原样记录）。
- 报告文档（本 worktree `docs/`）：
  - 本计划文档 + 结果报告（含方法、变量控制、有效/无效数据标注、撤回项）。
  - 若发现 AschersLink 正式配置在 Java 8 下也应改（例如永久移除 `1000→5000` 是否对 Java8 网络表现有影响），单独列一节供用户与审计会话评估，**不擅自合回主分支**。
- Git：本地 `feat/jdk21-compat` 上分职责清晰 commit（① 计划与实验脚本说明；② `NetworkManager` 单趟化最小兼容改动），commit message 写明改动原因、验证证据与边界。**绝不打 tag、绝不 push、绝不发 Release。**
- 同步更新唯一权威交接 `C:\Users\CelestNya\WorkBuddy\系统空间\mc_opt\HANDOFF.md`，方便审计会话与后续会话对齐。

## 当前状态对齐（2027-01-02 01:49，以 docs/INDEX.md 与主线 311eb65 为准）

上文中的 `55e181b`、`0dc16b7` 与「主仓保持未动 / 待批准 / 禁止实施」均为**当时历史快照**，不是当前状态。当前代码现状：

- 模组主线 `ascherslink-1.7.10`（`D:\Projects\aschers-requiem\mod`）：`311eb65`（merge(feat): integrate Netty 4.1.93 and four Keel feats into AschersLink 1.7.10 line），已按序并入 `6f257c9`（JDK21/lwjgl3ify）、`0dc16b7`（PR #1）、`4315e10`+`57e2ed3`（上游 Keel `fa00330`）、`93c2f70`（Netty 4.1.93）、`c20674e`（TCP 恢复握手）、`3bfa390`（1.7.10 调度与飞行延迟）。**JDK21 + lwjgl3ify + Netty 4.1.93 即交付栈**，不存在「退回 JRE8」。
- 权威 JDK21 启动资产：`mc_opt\jdk21_fork\runtime\launch_plan.json`、`generated_classpath.txt`（含 `lwjgl3ify-3.1.3-forgePatches.jar`）、`generated_classpath_netty41.txt`（11 个 4.1.93 分模块 + AttributeKey 垫片），见 `mc_opt\jdk21_fork\docs\Netty4.1升级验证_2027-01-01.md`。
- **交付栈夹具已就位**：`mc_opt\runtime\launch_ref_jdk21_netty41.json`（JDK21 + lwjgl3ify 3.1.3 + 4.1.93 104 条 classpath + 3 JVM 参数）已用于全套实机回归（40/40、56/56、Round R 12/16）；旧 `launch_ref.json` 仅历史参照，是否切默认夹具见移交档案。
- Netty 4.0→4.1 底座与四备忘 feat 已按方向 B **全部实施并并入主线**（`Targets.kt` 1.7.10 `netty="4.1.93"`）；裁决 A 保留上游「正常 FIN 不恢复」语义。
- 纪律不变：不 push、不打 tag、不建 Release、不动真实实例 `D:\Program\PCL2\.minecraft\versions\灰烬余晖\`。
- **移交总索引**：`D:\Projects\aschers-requiem\docs\INDEX.md`；全部手尾留档：`D:\Projects\aschers-requiem\docs\HANDOFF_2027-01-02.md`。
