# JDK21 启动动画修复、全屏修复实证与 ZGC 对比：冻结计划

- 制定时间：2027-01-01 14:25
- 状态：**计划已冻结，尚未执行任何游戏 JVM 测试**。当前 worktree `feat/jdk21-compat` 干净（HEAD `3c8d8d7`），本文件尚未 commit。
- 用户输入顺序：① 启动动画想修好；② 看看全屏 bug 有没有正确修复；③ 试试 ZGC。

---

## 0. 离线核查已确认的事实（均来自字节码 / 日志 / 上游 issue，非猜测）

### 0.1 启动动画（Forge `SplashProgress`）为什么偶发 `0xC000041D`
- 失败现场：`runs/j21_r2_1798780270/cli`，13:14:52 打印完 `Loading screen debug info`（Forge 正常的硬件信息转储）后立刻死亡，退出码 `3221226525`（`0xC000041D` = `STATUS_FATAL_APP_EXIT`），**无 `hs_err`、无 Java 异常栈、Windows Application 1000 事件无对应记录**——典型 native 层直接 fatal exit。
- Forge `SplashProgress.start()` 字节码（`enabled=true` 分支）：
  1. offset 377 `new org/lwjgl/opengl/SharedDrawable(Display.getDrawable())` 存入静态字段 `d`；
  2. offset 390–401 `Display.getDrawable().releaseContext()` 后 `d.makeCurrent()`；
  3. 启动后台线程 `Thread(SplashProgress$3)`。
- lwjgl3ify 3.1.3 真实实现（`org.lwjglx.opengl.*`，RFB 重定向 `org.lwjgl.*`）：
  - `DrawableGL.createSharedContext()` 并非轻量句柄共享：先 `SDL_GL_MakeCurrent(sdlHiddenWindow, sdlCloneableGlContext)` 切到隐藏窗口的 cloneable 上下文，再**新建一个 1×1 隐藏 SDL 窗口**（`SDL_CreateWindow(..., 1, 1, flags=10=OPENGL|HIDDEN)`）并 `SDL_GL_CreateContext`（共享属性 `SDL_GL_SetAttribute(21, 1)` 已确认在 `Display.create` 中开启），再恢复原 current。
  - **`Display.swapBuffers()` 硬编码 `SDL_GL_SwapWindow(sdlWindow)`（主窗口句柄）**，不看调用线程 current 的 context 属于哪个窗口。
  - `ContextGL.makeCurrent()` 首次调用执行 `GL.createCapabilities()`（线程局部 GL 能力表）；`ContextGL.releaseCurrent()` 执行 `GL.setCapabilities(null)` + `SDL_GL_MakeCurrent(sdlWindow, 0)`。
- Forge `SplashProgress$3` 后台渲染循环（已核字节码）：
  - `setGL()` 里对 **`Display.getDrawable()`（主 drawable）做 `makeCurrent()`**（加 `lock`）；
  - 画完一帧后调用 `Display.update()`（底层即 `SDL_GL_SwapWindow(主窗口)`）；
  - 随后 `Semaphore`/`Lock` 交接、`clearGL()` 释放主 context。
  - 同时 `SplashProgress.pause()/resume()` 由主线程反向做 `releaseContext()/makeCurrent()` 抢回/归还 context。
- **机制结论**：lwjglx 下 Forge Splash 不是“后台线程读共享资源画小窗口”，而是 **Client 主线程与 Splash 后台线程通过 `makeCurrent/releaseContext` 每 ~100ms 在单一主窗口 context 与隐藏窗口 context 之间来回倒手并 swap 主窗口**。叠加 `GL.setCapabilities(null)` 线程局部清理与新建隐藏窗口上下文，`wglMakeCurrent`/`SwapBuffers` 跨线程跨 DC 交错，正是 NVIDIA 驱动偶发无栈 fatal exit 的结构性强嫌疑。`splash.properties enabled=false` 之所以稳，是因为字节码 offset 331 `ifeq 338` 在 `SharedDrawable` 之前直接 `return`。
- **修复可行性**：绕开 `SharedDrawable`、后台 `Thread` 和 context 倒手，改成**主线程单上下文节流分帧渲染**，从结构上消灭上述竞态，而不是靠调参碰运气。

### 0.2 全屏 bug 当前是“接管了但未实测证明修好”，不能直接宣称已修复
- 原 `AschersRequiem-FullscreenFix-1.0.jar`（反汇编核实）：
  - 找到 `Minecraft` 中含 `Display.getAvailableDisplayModes()` 的方法（混淆类 `bao.ai()`，由全屏切换 `bao.o()` 和初始化路径 `ag()` 调用）；
  - 把该方法**整个替换为** `Display.setDisplayMode(Display.getDesktopDisplayMode())` + `return`，强制全屏显示模式=桌面原生分辨率，绕过原版模式枚举匹配。原版 `o()` 进全屏先 `ai()`/`setDisplayMode`，再 `setFullscreen(N)`；退出全屏设回 `new DisplayMode(V, W)`。
- JDK21 + lwjgl3ify 3.1.3 栈：
  - `FullscreenFix` 已移除（它直接引用 LWJGL2 `Display/DisplayMode`，与 LWJGL3 硬冲突）。
  - lwjglx `Display` 有完整实现：`getAvailableDisplayModes` 走 `SDL_GetFullscreenDisplayModes`（主显示器 `SDL_GetPrimaryDisplay`），`getDesktopDisplayMode` 取 `SDL_GetDesktopDisplayMode`（刷新率 `Math.round`），`setDisplayMode` 会立即 `SDL_SetWindowSize`，`setFullscreen(true/false)` 按配置走：
    - `borderless=false`：`SDL_SetWindowFullscreen`（独占路径）；
    - `borderless=true`：自研 `setWindowsBorderless`（Windows 无边框覆盖显示器工作区，来自上游 PR #382，已在 3.0.41 合入，3.1.3 包含）。
  - Hodgepodge 2.8.43-pre 自带：`fixUnfocusedFullscreen=true`（切出游戏不退全屏）与 `fixResizableFullscreen=true`（**默认已开，配置已核实**）。注意：**`jdk21_lab` 稳定性栈装了 Hodgepodge，而 `benefit_ab` 收益栈没有装 Hodgepodge**，两套环境的全屏表现不能混为一谈。
- 未闭环风险点：
  1. 上游 issue **#395**（lwjgl3ify 3.1.0 下 Windows 无法进入全屏/失焦退全屏）截至 2027-01-01 仍为 **open**；3.1.3（2026-12-23 发布）changelog 仅键盘输入修复，**未声明修复 #395**。
  2. 上游 issue **#319** 评论区反映部分 NVIDIA 驱动在 `Vulkan/OpenGL present method` 默认设置下无边框会闪烁或退化成驱动独占模式；**纪律：不改玩家显卡控制面板全局设置**，只在默认驱动设置下测。
  3. lwjglx `getDesktopDisplayMode()` 固定取 `SDL_GetPrimaryDisplay()`，多显示器副屏全屏可能拿错分辨率。

### 0.3 ZGC 现状
- `jdk21_lab` 稳定性轮已用 `-Xms1536m -Xmx2560m -XX:+UseZGC -XX:+ZGenerational` 通过 20 分钟浸泡，说明 JDK21.0.13 下 `ZGenerational` 无需额外实验开关即可用、能进世界联机。
- 开光影收益场景从未测过 ZGC；此前 B1 收益 A/B 为了和 Java 8 G1GC 对齐用的是 G1GC。ZGC 对剩余帧尾/`dispUpd` 的净贡献完全未知。

---

## 1. 全局硬红线（违反即停）

1. **Git / 正式仓库**：不 push、不打 tag、不建 Release；不改 `D:\Projects\aschers-requiem\mod`（主仓保持 `55e181b`）与 `pack-recipe.json`；不动 PCL2 真实实例 `D:\Program\PCL2\.minecraft\`；不删除/改写上游 lwjgl3ify、Forge jar。
2. **补丁归属原则**：启动动画修复**不塞进 AschersLink 网络逻辑/ASM 目标列表**（AL 是网络模组，混进启动画面补丁属于职责污染）。先在实验室隔离补丁 jar / 测试 coremod 中验证；验证通过后是否进正式包、放在哪个模块由用户拍板。测试探针一律只放 lab `probes/`，不进正式模组 jar。
3. **执行纪律**：阶段严格串行（绝不双开多个测试实例并发跑）；先离线编译 + 自检通过再启动 JVM；任何臂失败按预登记规则早停，**不现场改判据、不无限加实验臂、不临时改探针后冒充同计划重测**（若夹具本身有 bug，记录夹具修订并重跑完整阶段序列）。
4. **内存与进程**：只杀脚本自身 `Popen` 持有的 PID（核对命令行 `--gameDir` 在实验目录内）；运行时每秒兜底 commit `<3.0GiB` 或物理可用 `<2.5GiB` 立即中止本轮并记 `ENV_ABORT`（不算游戏失败），绝不动用户其他应用和外部进程。
5. **每次阶段结束输出实测摘要并更新 `HANDOFF.md`**，确认测试 Java 残留为 0 后再进入下一阶段。

---

## 2. 阶段 A：启动动画根因证实 + 单上下文修复（预算 30–40 分钟）

### A0. 离线最小复现（预算 ≤5 分钟，硬超时封顶）
- 用 lab classpath（93 项，含 LWJGL 3.4.3 SDL/GL jar）写 ~150 行独立 Java 复现器，**不开 MC、不走 Forge**，直接复刻原版 Splash 的 context 倒手模型：
  - 对照模型 S-Threaded：主窗口 GL context + 后台线程每帧 `makeCurrent → 画简单三角形/清屏 → SDL_GL_SwapWindow(主窗口) → releaseCurrent`，主线程同时模拟 FML 初始化的 GL 调用与交替 `makeCurrent/releaseCurrent`，循环 60 秒。
  - 修复模型 S-SingleContext：同一主窗口 context 常驻主线程，后台线程只负责产生进度数值，主线程按 30ms 节流绘制并 swap，循环 60 秒。
- 判定：
  - S-Threaded 出现非零退出 / `0xC000041D` / SDL_GL 错误或画面异常，且 S-SingleContext 60 秒 0 错 → **根因与修复方向双重机制证实**。
  - 若独立 SDL 环境因 native 加载/初始化问题 5 分钟内未跑起来，或 S-Threaded 未复现 → **不纠缠**，如实记录，直接进入 A1 用整包冷启动结果验证（不把未复现写成“根因已证伪”）。

### A1. 单上下文主线程分帧 Splash 补丁（离线开发，不开游戏测直到静态自检全过）
- 形式：实验室专用 ASM 补丁（`IClassTransformer` 或独立 coremod jar，只在目标类 `cpw.mods.fml.client.SplashProgress` 上变换；专用服务端无该类自然不生效）。
- 离线开发步骤（写死后再测）：
  1. 先离线 `javap` 确认 `SplashProgress$3` 的单帧绘制方法（已知存在 `glPopMatrix` 后独立 `return` 的方法段）及 FML 主线程进度回调点 `cpw.mods.fml.common.ProgressManager` 的方法签名。
  2. 变换内容（内存字节码，不改磁盘 Forge jar）：
     - `start()`：保留 `0–337` 配置读取/资源包加载逻辑；**删除/跳过** offset `377–474` 的 `SharedDrawable` 创建、`releaseContext/makeCurrent`、`Thread.start()`；改为设置 `done=false`、`pause=false`、记录主线程渲染开关开启。`enabled` 保持配置原值（测试配置写 `splash.properties enabled=true`）。
     - 帧泵 `renderMainThreadFrame()`：若 `!enabled || done` 直接返回；按时间戳节流（默认 ≥33ms 一帧），在主线程当前已 current 的主 context 下执行原版单帧绘制逻辑（优先调用原版单帧方法；若其内部含 `mutex` 等待或 `d` 操作导致耦合，则在 A1 离线阶段改为精简绘制：背景色矩形 + 进度条 + 已有 logo 纹理，**离线写定后不再改方案**），随后调 `Display.update()`，**绝不调用 `releaseContext()`、绝不 `makeCurrent` 切换 context**。
     - 挂钩点：`ProgressManager` 的主线程进度步进方法（bar step / next step，离线选定唯一签名写入脚本）尾部调用 `renderMainThreadFrame()`；同时首帧延迟到首次进入渲染时初始化字体/logo 纹理，避免 `start()` 早期 GL 资源未就绪。
     - `pause()`/`resume()`：改为无 context 切换的安全空操作（`pause` 时可选立即补画一帧）。
     - `finish()`：改为不 `join` 线程、不释放/切换 context，在当前主 context 清理已加载的 splash 纹理并置 `done=true`、`enabled=false`（仅内存标记本次会话结束）；异常兜底**只禁用本次会话内存标志，不写 `splash.properties` 文件**。
- 静态自检（不启动 MC）：用 ASM `CheckClassAdapter` / 隔离 `defineClass` 校验变换后 `SplashProgress` 字节码可加载、方法签名兼容 `FMLClientHandler` 调用点，且断言常量池/字节码中对 `SharedDrawable.<init>` 与 `Thread.start`（Splash 分支）的调用为 **0**。

### A2. 冷启动压力验收（目标：消除偶发，标准从严）
- 环境：`jdk21_lab` 全新角色 gameDir（每次全新复制 base_gd，确保无缓存假阳性），模组集 `J21_AL`（单趟 AL `1f511852...`），`splash.properties enabled=true`，`lwjgl3ify.cfg` `sharedContext` 保持默认 `true`（证明不再依赖关掉共享上下文来保命）。
- 预登记样本：**12 次全新 JVM 冷启动**（串行；前 10 次到主菜单即干净退出，后 2 次用探针 `FMLCONNECT` 进单人世界确认 FML 加载完成后纹理/渲染/世界正常）。单轮硬超时 180 秒（超时按该轮失败计，记清卡在哪个日志阶段）。
- 观测项：
  - 每次 JVM 是否存活至目标、退出码、日志是否含 `0xC000041D`/`hs_err`/`Splash thread Exception`/`VerifyError`；
  - 探针/字节码计数断言：`SharedDrawable` 构造函数调用次数 **=0**、Splash 后台线程 `makeCurrent` 次数 **=0**；
  - 前 3 次冷启动各在加载中段（约启动后 35s/45s 或首次进度回调 N 次时）保存一张真实窗口/帧缓冲截图 PNG 到结果目录，人工/程序确认启动画面非纯白/纯黑、含进度条色块（证明动画不是“静默黑屏跳过”）。
- 预登记裁决：
  - `SPLASH_FIX_PASS`：12/12 成功 + `SharedDrawable` 调用为 0 + 截图确认有启动画面渲染。
  - `SPLASH_FIX_FLAKY`：12 次中失败 1 次 → **不算修好，不交付**，回退 `enabled=false`。
  - `SPLASH_FIX_FAIL`：失败 ≥2 次 → 立即停止 Splash 方向，不现场迭代第 2 版补丁；汇报失败栈/现场，由用户决定是否继续修。期间回退 `enabled=false` 不影响后续 B/C 阶段继续。
- 若 A0 复现器 + A2 全过，将 `enabled=true` 标记为后续正式 pack 配方候选配置（仍需用户拍板后才写入 pack）。

---

## 3. 阶段 B：全屏修复实证（预算 15–20 分钟）

- 环境：`J21_AL` 模组集（**含 Hodgepodge**，与计划交付栈一致），不开 LAN、单客户端进单人世界即可测全屏（全屏属客户端窗口行为，省内存、避免联机变量）。
- 探针（lab 专用 jar，主线程执行）命令：
  - `WININFO`：返回 `isFullscreen`、窗口宽高、GL viewport 宽高、`Display.getDisplayMode()`、桌面分辨率、`glGetError`、当前显示器数量/索引。
  - `TOGGLEFS`：主线程调用原版 `Minecraft.o()` 全屏切换（等价 F11 完整 vanilla 路径）。
  - `FSPIX`：读取帧缓冲像素均值/非黑像素比例并保存一张 PNG（验证切全屏不是黑屏/花屏）。

- 测试配置（单变量）：
  - `B-CFG1`（主默认）：`lwjgl3ify.cfg` `borderless=false`；Hodgepodge `fixUnfocusedFullscreen=true`、`fixResizableFullscreen=true`；`options.txt` `fullscreen:false` 起步，窗口尺寸 **1280×720**（特意与桌面分辨率拉开差距，避免窗口=桌面分辨率导致误判）。
  - `B-CFG2`（仅 `borderless` 改为 `true`，其余字节不变）：测上游 PR #382 的 Windows 无边框路径。`options.txt` 起步同样窗口化，避免 `borderless` 配置键把启动直接变成无边框全屏混淆基线。
- 每组预登记步骤：
  1. 窗口化基准记录：确认 `isFullscreen=false` 且窗口宽高 = 1280×720。
  2. `TOGGLEFS` 进全屏，等 2.0s 稳定：断言 `isFullscreen=true`、窗口/帧缓冲宽高 = 桌面分辨率（单显示器时=主屏桌面）、`glGetError=0`、`FSPIX` 非全黑。
  3. `TOGGLEFS` 退全屏，等 2.0s：断言 `isFullscreen=false`、窗口尺寸回到 **1280×720**（不拉伸、不残留桌面尺寸、不缩成 1×1）。
  4. 重复 2–3 共 **5 个循环**（第 3 循环保存全屏 PNG 一张）。
  5. 失焦保持测试：全屏态下检查切出（用脚本将本测试窗口设为最小化/失焦一次，或发送 SDL window focus lost 等效事件；为避免打扰用户桌面，优先用 SDL 窗口事件注入，若探针不支持则只做无焦点后台窗口下的状态检查并如实注明未做真实 Alt-Tab），检查 `fixUnfocusedFullscreen=true` 下是否意外退出全屏（记录实测值，不篡改 Hodgepodge 配置）。
- 预登记裁决：
  - 某组 5/5 循环尺寸断言 + 画面非黑 + `glGetError=0` 全过 → 该路径 `FS_MODE_PASS`。
  - `B-CFG1` 过、`B-CFG2` 失败 → 建议正式默认 `borderless=false`，无边框列未通过项。
  - `B-CFG1` 也失败（例如复现 #395 进不去全屏）→ 阶段 B 立即停止，保存日志与截图，不现场写全屏补丁。后续是否要针对 `o()`/`setFullscreen` 顺序做补丁，由用户看了证据再定。
- 多显示器：先读显示器数量；>1 块屏时把窗口移到副屏加做 1 次 `TOGGLEFS` 验证分辨率是否用副屏桌面；只有 1 块屏时在结论里明确“副屏未覆盖”。
- **机器测之外的 2 分钟人工终验**：机器全过后，请用户在测试窗口亲自按 3 次 F11 + 2 次 Alt-Tab，确认画面不闪黑、鼠标可点中按钮、分辨率无糊化——全屏体验以用户肉眼拍板为准。

---

## 4. 阶段 C：ZGC vs G1GC 同栈收益 A/B（预算 25–30 分钟）

- 位置与时机：放在 A（及 B 如需）之后跑，避免 Splash 崩溃污染性能数据。
  - 若阶段 A 判 `SPLASH_FIX_PASS`：C 阶段顺带使用 `splash.properties enabled=true`（再白赚 4 次开启动画的冷启动稳定性样本），并在报告中注明。
  - 若 A 未通过：C 阶段统一 `splash.properties enabled=false`，不混淆变量。
- 变量控制（直接复用 `run_benefit_ab.py` 的场景生成、模组复制、关闭 AromaBackup、`maxFps=1000`、`enableVsync=false`、`pauseOnLostFocus=false`、`1920x1080`、Complementary 光影开启）：
  - 两臂**同一 JDK21.0.13、同一 lwjgl3ify 3.1.3、同一单趟 AL、同一模组 jar 集合与 SHA 清单**（沿用 `benefit_ab` B1 模组集，保证还能与上次 B1 G1GC 数据横向参照，并记录当时是否有外部 CPU 负载）。
  - **Z0（G1GC 基准臂）**：完全复用上次 `gc_common`：
    `-XX:+UnlockExperimentalVMOptions -Xms4g -Xmx4g -XX:+UseG1GC -XX:G1NewSizePercent=20 -XX:G1ReservePercent=20 -XX:G1HeapRegionSize=32M -XX:MaxGCPauseMillis=50 -XX:+PerfDisableSharedMem -XX:+ParallelRefProcEnabled`
  - **Z1（ZGC 试验臂）**：同一 GC 参数组替换（唯一变化是 GC 选择及 GC 专属子参数）：
    `-XX:+UnlockExperimentalVMOptions -Xms4g -Xmx4g -XX:+UseZGC -XX:+ZGenerational -XX:+PerfDisableSharedMem`
    （去掉 G1 专属参数，避免把 G1 旋钮误传给 ZGC；Xms/Xmx 保持 4g/4g 一致。）
  - 两臂统一加 `-Xlog:gc*,safepoint:file=<run>/gc.log:time,uptime,level,tags` 记录停顿。
- 样本与顺序：ABBA **n=2**：`Z0_r1 → Z1_r1 → Z1_r2 → Z0_r2`。每轮跑与上次完全一致的 `steady20` + `explore20`（时长与路线常量不改）。
- 记录指标：
  - 帧率口径（与上次一致）：`avgFPS`、`1% low`、p99、max 帧时间、`>33ms` 卡顿次数、`renderAll`、`dispUpd`；
  - GC 机制口径：从 `gc.log` 统计两次臂的 GC 总停顿时间、最大单次停顿、停顿次数（只作机制解释，不替代帧率判据）。
- 启动内存门禁：单实例运行（每轮结束确认 JVM 退出再启下一轮），启动前 commit 可用 ≥6GiB、物理可用 ≥5GiB；运行时保留 3.0/2.5GiB 每秒兜底，触发记 `ENV_ABORT`（外部抢资源导致的中止不冒充 ZGC 失败；若因外部抢资源不足 2 组有效 ABBA 数据，只重跑被中断的那一轮并注明）。
- 预登记裁决（事先写死，不事后改口）：
  - 判 `ZGC_WIN` 需同时满足：
    1. `explore20` 的 `avgFPS` 相对 Z0 均值下降 ≤3%；
    2. `explore20` 的 `1% low` 提升 ≥15% **或** `p99` 帧时间下降 ≥15%；
    3. `explore20` 的 `max` 帧时间均值不高于 Z0 均值 +10%；
    4. `steady20` 的 `avgFPS` 下降 ≤3%。
  - 其余情况判 `ZGC_NO_NET_BENEFIT`：结论为“ZGC 不值得替换 G1GC”，正式配置建议保留 G1GC。
  - 任一轮若进不了世界、崩溃或 `mixin/verify` 报错，立即中止 C 阶段判 `ZGC_RUN_FAIL` 并报告现场，不换参数重试。

---

## 5. 执行顺序、检查点汇报与时间预算

| 顺序 | 阶段 | 预计耗时 | 检查点动作 |
|---|---|---|---|
| 1 | A0 离线复现 + A1 补丁开发/静态自检 | 12–18 分钟 | 静态自检不过不开游戏 JVM |
| 2 | A2 12 次冷启动验收 | 18–25 分钟 | **向用户汇报阶段 A 结果**（含截图与失败现场或 PASS 数据），清理残留进程 |
| 3 | B-CFG1 / B-CFG2 全屏切换验证 | 15–20 分钟 | **向用户汇报阶段 B 机器结果**，邀请做 2 分钟人工 F11/Alt-Tab 终验 |
| 4 | C ZGC vs G1 ABBA n=2 | 22–28 分钟 | **向用户汇报阶段 C 裁决与原始数据** |

- 总计约 **70–95 分钟**（若用户希望更快看到 ZGC 答案，也可以指定顺序改为 **C → A → B**；计划默认按用户消息顺序 A → B → C）。
- 每个检查点都会确认测试 Java 残留为 0，并更新 `HANDOFF.md`。
- 所有验证通过的改动，commit 前再经用户确认归属；commit message 写明“改了什么、为什么改、怎么验证的”。不 push、不打 tag、不动 `pack-recipe.json`，直到用户明确批准集成。

## 当前状态对齐（2027-01-02 01:49，以 docs/INDEX.md 与主线 311eb65 为准）

上文中的 `55e181b`、`0dc16b7` 与「主仓保持未动 / 待批准 / 禁止实施」均为**当时历史快照**，不是当前状态。当前代码现状：

- 模组主线 `ascherslink-1.7.10`（`D:\Projects\aschers-requiem\mod`）：`311eb65`（merge(feat): integrate Netty 4.1.93 and four Keel feats into AschersLink 1.7.10 line），已按序并入 `6f257c9`（JDK21/lwjgl3ify）、`0dc16b7`（PR #1）、`4315e10`+`57e2ed3`（上游 Keel `fa00330`）、`93c2f70`（Netty 4.1.93）、`c20674e`（TCP 恢复握手）、`3bfa390`（1.7.10 调度与飞行延迟）。**JDK21 + lwjgl3ify + Netty 4.1.93 即交付栈**，不存在「退回 JRE8」。
- 权威 JDK21 启动资产：`mc_opt\jdk21_fork\runtime\launch_plan.json`、`generated_classpath.txt`（含 `lwjgl3ify-3.1.3-forgePatches.jar`）、`generated_classpath_netty41.txt`（11 个 4.1.93 分模块 + AttributeKey 垫片），见 `mc_opt\jdk21_fork\docs\Netty4.1升级验证_2027-01-01.md`。
- **交付栈夹具已就位**：`mc_opt\runtime\launch_ref_jdk21_netty41.json`（JDK21 + lwjgl3ify 3.1.3 + 4.1.93 104 条 classpath + 3 JVM 参数）已用于全套实机回归（40/40、56/56、Round R 12/16）；旧 `launch_ref.json` 仅历史参照，是否切默认夹具见移交档案。
- Netty 4.0→4.1 底座与四备忘 feat 已按方向 B **全部实施并并入主线**（`Targets.kt` 1.7.10 `netty="4.1.93"`）；裁决 A 保留上游「正常 FIN 不恢复」语义。
- 纪律不变：不 push、不打 tag、不建 Release、不动真实实例 `D:\Program\PCL2\.minecraft\versions\灰烬余晖\`。
- **移交总索引**：`D:\Projects\aschers-requiem\docs\INDEX.md`；全部手尾留档：`D:\Projects\aschers-requiem\docs\HANDOFF_2027-01-02.md`。
