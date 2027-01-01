# JDK21 / LWJGL3 Spike 1：离线准备与静态验证记录

日期：2027-01-01（运行于新 worktree `D:\Projects\worktrees\mod-jdk21`，分支 `feat/jdk21-compat`）

## 1. 离线已完成事项（全部完成，未启动任何游戏进程）

1. **新 worktree 与依赖隔离**
   - 分支：`feat/jdk21-compat`（基线 `ascherslink-1.7.10` = `55e181b`）。
   - 为保持 Gradle `rootDir.parentFile/mc-libs` 相对引用有效，建立了目录联接 `D:\Projects\worktrees\mc-libs` → `D:\Projects\aschers-requiem\mc-libs`。
2. **最小代码改动（2 个文件）**
   - `AschersLinkTransformer.java`：移除对 `net.minecraft.network.NetworkManager` 的目标匹配与 `hookNetworkManager`，彻底去掉 `SIPUSH 1000 → 5000` 和对 `NetworkManager` 的第二趟 `ClassNode(ASM5)` 整类树重编；其余 15 个目标类（LAN、白名单/正版验证、自动重连、内置 libdeflate `LibDeflateDeflater`、`EntityPlayerMP` 上原逻辑）全部原样保留。
   - `LegacyNetwork.java`：在 Keel 现有钩子回调 `finishRegistration(ctx)` 末尾（`register.run()` 之后）直接以 Java 方法调用 `dev.ascherslink.legacy.AschersLink.onChannelActive(ctx)`（其内部自带 `catch Throwable`）。`NetworkTransformer.java` 与 `KeelPlugin.java` 零改动。
3. **离线编译与字节码级验证（5/5 通过）**
   - 构建命令：离线 `:platform:legacy:1.7.10-forge:jar`（`RUSTUP_TOOLCHAIN=stable-x86_64-pc-windows-msvc`、JDK21 Gradle、`--offline`，限制 Gradle `-Xms128m -Xmx1536m`、`workers.max=2` 防挤占内存）。
   - 产物：`platform/legacy/versions/1.7.10-forge/build/libs/ascherslink-0.1.0+1.7.10-forge.jar`
   - SHA-256：`1f511852e60a988321755f188ae0afef53ce5a6f92dabf1edfd72da3c5347a64`
   - 静态校验器（`mc_opt/scripts/j21_work/J21StaticCheck.java`，以 `java -Xverify:all` 运行）：
     1. `AschersLinkTransformer.transform(NetworkManager)` 返回字节与输入 **100% 相等**；
     2. Keel `NetworkTransformer` 输出中 `func_74428_b` 保留 `SIPUSH 1000` 且无 `5000`，Keel 的 `StreamTotals.install` 与 `LegacyNetwork.finishRegistration` 注入均在，`channelActive` 中 AschersLink ASM 钩子数为 **0**；
     3. 转换结果通过 ASM `CheckClassAdapter` 全类结构校验；
     4. 其他 AL 目标（如 `GuiOptions`）仍被正常改写；
     5. `LegacyNetwork.finishRegistration` 的 Java 字节码确认调用 `AschersLink.onChannelActive`。
4. **D 盘隔离实验环境就绪（`D:\Projects\aschers-requiem\runtime\jdk21_lab\`）**
   - 库与下载缓存独立复制到 `runtime/` 下；`classpath.txt` 共 **93 项全部存在**且**无任何路径指向分叉 `jdk21_fork`**（分叉目录全程只读未写）。
   - 模组集（哈希登记于 `prep_manifest.json`）：
     - `J21_AL`（35 jar：分叉 35 jar 减独立 FCC + 新编 AL jar）；
     - `J21_KeelStock`（35 jar：换为上游原版 Keel，用于决策树 Step B1）；
     - `J21_OrigAL`（35 jar：未改正式 AL jar，用于 1 次负向 sanity）；
     - `J8_AL`（34 jar：已验收的 `v0.4.3` 完整 perf 血统包，用于 Java 8 互通对端）；
     - 另有 `J21_StockCore`（35 jar 分叉原始核）备用。
   - 固定 `options.txt`（`pauseOnLostFocus:false`、`renderDistance:8`）与 `shaders.properties`（`enableShaders=false`，Spike 1 关闭光影以缩短启动、省显存；Spike 2 另设固定光影组）。存档统一用离线置位 `TerrainPopulated=1` 的副本 `ABMasterPop`（8.9MB 普通复制，绝不硬链接共享母本 inode）。
   - 执行脚本 `mc_opt/scripts/j21_work/run_spike1.py` 已通过 `--selfcheck`（内存门禁单测拦截与放行双路径、classpath 93 项与模组哈希一致、目标区块 `(4,-1)` 249 个预生成偏移校验、PackProbe 命令字节码存在性）。

## 2. 当前阻塞原因（环境硬门禁拦截，未强行启动游戏）

- 用户当前正在运行 VRChat（私有提交约 12.2GB）、Roblox 及其他大型应用。实测（02:50 前后）系统物理可用内存约 **4.8 GiB**，系统 **commit 可用余量仅约 2.35 GiB**（57.73 GiB 限额几乎用满）。
- `run_spike1.py` 对每次游戏 JVM 启动都强制要求 **`commit_avail >= 10 GiB` 且 `avail_phys >= 8 GiB`**，不达标抛出 `MEM_GATE_BLOCKED` 并拒绝启动；运行中若跌破 `commit_avail < 3 GiB` 会安全收尾当轮。
- 另外：正式 Spike 2（帧率/渲染 A/B）**必须在用户关闭 VRChat/Roblox/其他 MC 窗口并确认机器独占后**才可执行，否则结果无效。

## 3. 待机器腾出内存后的执行顺序（已就绪，逐条单阶段调用，禁止无人值守连跑未知分支）

1. `python run_spike1.py --stage s1_0`：未改原 AL 负向 sanity（单客户端，预期复现卡登录，早停清理）；
2. `python run_spike1.py --stage s1_1`：单趟版 JDK21 AL 单人进世界与参数/健康度验证；
   - 若 `s1_1` 失败 → 跑 `python run_spike1.py --stage b1_keelstock`（原版 Keel 二分），再按计划文档 §4 决策树半分定位，**绝不盲目重跑**；
3. `s1_1` 通过后依次：
   - `python run_spike1.py --stage s1_2_j8toj21`（J21 开 LAN，Java8 客户端连入）；
   - `python run_spike1.py --stage s1_3_j21toj8`（Java8 开 LAN，J21 客户端连入）；
4. 汇总结果与内存/CPU/环境记录，本地提交结果说明（不 push、不打 tag），交由用户决定是否继续 Spike 2 或合回主分支。

## 当前状态对齐（2027-01-02 01:49，以 docs/INDEX.md 与主线 311eb65 为准）

上文中的 `55e181b`、`0dc16b7` 与「主仓保持未动 / 待批准 / 禁止实施」均为**当时历史快照**，不是当前状态。当前代码现状：

- 模组主线 `ascherslink-1.7.10`（`D:\Projects\aschers-requiem\mod`）：`311eb65`（merge(feat): integrate Netty 4.1.93 and four Keel feats into AschersLink 1.7.10 line），已按序并入 `6f257c9`（JDK21/lwjgl3ify）、`0dc16b7`（PR #1）、`4315e10`+`57e2ed3`（上游 Keel `fa00330`）、`93c2f70`（Netty 4.1.93）、`c20674e`（TCP 恢复握手）、`3bfa390`（1.7.10 调度与飞行延迟）。**JDK21 + lwjgl3ify + Netty 4.1.93 即交付栈**，不存在「退回 JRE8」。
- 权威 JDK21 启动资产：`mc_opt\jdk21_fork\runtime\launch_plan.json`、`generated_classpath.txt`（含 `lwjgl3ify-3.1.3-forgePatches.jar`）、`generated_classpath_netty41.txt`（11 个 4.1.93 分模块 + AttributeKey 垫片），见 `mc_opt\jdk21_fork\docs\Netty4.1升级验证_2027-01-01.md`。
- **交付栈夹具已就位**：`mc_opt\runtime\launch_ref_jdk21_netty41.json`（JDK21 + lwjgl3ify 3.1.3 + 4.1.93 104 条 classpath + 3 JVM 参数）已用于全套实机回归（40/40、56/56、Round R 12/16）；旧 `launch_ref.json` 仅历史参照，是否切默认夹具见移交档案。
- Netty 4.0→4.1 底座与四备忘 feat 已按方向 B **全部实施并并入主线**（`Targets.kt` 1.7.10 `netty="4.1.93"`）；裁决 A 保留上游「正常 FIN 不恢复」语义。
- 纪律不变：不 push、不打 tag、不建 Release、不动真实实例 `D:\Program\PCL2\.minecraft\versions\灰烬余晖\`。
- **移交总索引**：`D:\Projects\aschers-requiem\docs\INDEX.md`；全部手尾留档：`D:\Projects\aschers-requiem\docs\HANDOFF_2027-01-02.md`。
