# JDK21 稳定性验证与后续优化计划（冻结版，2027-01-01）

> 背景：单人渲染栈对照（`benefit_ab` ABBA n=2）已确认 JDK21+LWJGL3（DSA）能进世界跑完场景，且减少了极端卡顿长尾（跑图 max 帧时间从 ~100ms 降到 ~53ms，1% low 指标提升），但平均 FPS 非全面正收益。用户拍板：认可“减少卡顿”收益，**先搞定稳定性，再在此基础上继续优化**。

## 1. 不可违反的纪律

1. **双端同配**：同一对（host 与 guest）必须使用完全相同的模组 jar 集合（SHA-256 逐一相等）且运行同一 JDK 大版本。**禁跨 JDK 配对，禁一端 AL 一端 Keel，禁 LAN 与独立实例混用配置**。
2. **规则冻结**：本计划与执行脚本 `mc_opt/scripts/j21_work/run_j21_stability.py` 在首局 JVM 启动后**不改一个字节、不改任何阈值、不改探针代码、不中途加臂**。失败即按预登记分支停下交证据（包括“跑不通/不稳定”结论）。
3. **生产相关配置**：网络保持 AschersLink 默认 AUTO 配置（QUIC 与自适应压缩按出厂行为，不改 `keel.properties` 特殊开关）；AL 使用单趟 ASM 修复版（worktree `ec40009`，SHA-256 前缀 `1f511852e60a9883`），两端同一构建。
4. **环境性中止单列**：运行时内存底线（commit <3.0 GiB 或物理可用 <2.5 GiB）触发保护时判为 **`ENV_ABORT`（外部环境抢资源中止）**，绝不记为 JDK21 游戏不稳定。

## 2. 模组集与变量声明

- **J21 臂**（host 与 guest 共用同一 `mod_set_key = J21_AL`）：33 个游戏 jar（含 AL `1f511852...`、Lumi、TickIndex；无独立 FCC、无旧 NetFix、无 FullscreenFix）+ `lwjgl3ify 3.1.3` + `hodgepodge 2.8.43-pre`（平台栈模组，两端都装）+ 2 个测试探针（两端都装）。
- **J8 基线臂**（新建 `J8_AL_SP`，host 与 guest 共用）：把原 `J8_AL` 里的旧 AL 替换为**同一个** worktree 单趟 AL jar（`1f511852...`），含 `FullscreenFix`、不含 `lwjgl3ify/hodgepodge`。
- 两臂共有的 32 个非平台模组 jar + AL jar（共 33 个）**逐字节相同**；平台栈差异（LWJGL2+FullscreenFix 对 LWJGL3+lwjgl3ify+hodgepodge）已显式声明。
- 两端 `options.txt` 统一设置：`pauseOnLostFocus:false`、`enableVsync:false`、关闭 AromaBackup 开局自动备份与定时备份（开局备份会挂起服务端线程约 6 秒，属于测试干扰项）。此配置在 J8 与 J21 完全一致。

## 3. 拓扑与执行序列（预登记决策树）

拓扑：两个独立 MC JVM 实例——host 加载 `ABMasterPop` 并 `SHARELAN` 开放局域网端口，guest 通过探针 `FMLCONNECT`（初始化握手闩锁后打开 `GuiConnecting`）以远程客户端身份连接 `127.0.0.1:<port>`（`sp=0` 表示远端服务端）。两端固定不同用户名（避免重名互踢）。

执行顺序与硬停止规则：

1. **第 0 关：J8 基线 1 轮**（完整功能套件）→ 不过则判 **`BASELINE_HARNESS_FAIL`**（说明脚本/模组集本身有毛病，不让 JDK21 背锅），立即停止全部测试。
2. **第 1 关：J21 首连冒烟（`j21_r1`）完整功能套件** → 不过则判 **`J21_MULTIPLAYER_FUNCTION_FAIL`**，立即清理并停止（**约 8–12 分钟内给出联机跑不通的实锤结论，不陪跑后续轮次**）。
3. **第 2 关：J21 `j21_r1` 持续浸泡 20 分钟** → 任一检查失败判 **`J21_SOAK_FAIL`**（记录存活时长与具体原因），停止，不再跑 r2/r3。
4. **第 3 关：J21 全新进程功能回归 `j21_r2`、`j21_r3`**（各跑一遍完整功能套件，无长浸泡）：
   - 3/3 全过 → **`J21_STABILITY_PASS`**（JDK21 同构双端 LAN 联机跑通且 3 次全新启动稳定）。
   - r2/r3 任一失败 → **`J21_STABILITY_FLAKY`**（报告实际通过次数与失败详情）。

最大总时长约 40 分钟（全过情况）；在首连冒烟失败时 8–12 分钟即停止并交付根因日志。

## 4. 完整功能套件判据（逐项独立超时，任一项失败即记录首个失败项并终止该轮）

| 步骤 | 判过标准 | 超时 |
|---|---|---|
| F1 host 世界与 LAN | host 进 `ABMasterPop`（`world=1`）并 `SHARELAN` 成功，原生 TCP 表确认 host PID 正在监听该端口 | 120s / 15s |
| F2 guest 远程进世界 | `FMLCONNECT` 后 `STATE` 同时满足 `world=1` 且 `sp=0` | 90s |
| F3 进服后 10s 稳定 | 连续 10s 每 2s 查询均保持 `world=1 & sp=0`；双方 `Packet was larger`、`Bad packet id`、`Took too long to log in`、`NetworkDispatcher exception` 计数均为 0 | 10s |
| F4 服务端传送同步 | host 执行 `RUNCONSOLE tp <guest> 300 100 300` 与 `450 100 450` 两次，guest 的 `POS` 均在容差内（±5 格）且保持远端连接 | 各 20s |
| F5 方块变更同步 | 传送后先静置 5s 让服务端 tick 追平，再读取 guest 当前 `POS`，在其相邻格 `(int(x)+2, int(y), int(z))` 执行 `setblock ... 35 5 replace`；guest 端 `GETBLOCK` 读到 `block=35 meta=5`（测完置 0 清理） | 20s |
| F6 主动断开与重连 | guest `DISCONNECT` 后 30s 内回到主界面（`world=0`）；再次 `FMLCONNECT` 在 90s 内恢复 `world=1 & sp=0` 并稳定 5s | 30s / 90s |
| F7 类转换健康 | host 与 guest 日志中 `MixinApplyError` = 0、`VerifyError` = 0 | — |

## 5. 20 分钟浸泡规则

- 每 60s 由 host 执行 `RUNCONSOLE tp <guest> ...` 在预生成区 8 个固定偏移点循环传送（模拟跑图区块卸载/加载）。
- 每 15s 检查：guest JVM 存活、`world=1 & sp=0`、协议错误计数为 0、内存底线达标。
- 在第 5、10、15 分钟各执行 1 次完整断开重连（复用 F6 判据），连同功能套件里的 1 次重连共考验 4 次断线重连。

## 6. 稳定性过关后的下一步（本次先不执行）

1. 若第 1 关失败（联机跑不通）：离线分析失败轮次的完整异常栈与网络日志，区分“Keel 上游在 JDK21 管线的协议问题”与“AL 叠加差异”（若需对照，仅做**同 JDK21 双端 + 两端都原版 Keel**的严格配对对照，由用户确认后再跑）。
2. 若稳定性通过，再做“在减少卡顿基础上继续优化”：针对 `benefit_ab` 暴露出的 `dispUpd`（交换缓冲/驱动同步，跑图 1.53 → 3.04ms）瓶颈，先查 Angelica / lwjgl3ify 现成配置项（pacer / vsync / backpressure 等），每次只动一个参数做单变量 A/B，用固定 1% low、max 帧时间和 `renderAll`/`dispUpd` 验证；同时可评估 ZGC 对剩余尖峰的独立贡献。

> 修订记录（仅修测试夹具，未跑任何 J21 轮次，J21 判据不变）：第 1 次运行在 J8 基线 F5 被拦截判 `BASELINE_HARNESS_FAIL`。日志确认 guest 传送后服务端 tick 积压 2.3s，固定坐标 `(450,100,452)` 执行 `setblock` 被服务端拒绝（中文日志 `无法在世界外放置方块`）。基线前 4 项已通过（guest 7.33s 远程进世界、10s 稳定 0 协议错、双点传送 1.62s 同步）。按纪律将 F5 改为相邻当前 POS 坐标 + 5s tick 追平，并重跑完整序列。
