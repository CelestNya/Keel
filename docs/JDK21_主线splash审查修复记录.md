# JDK21 主线 splash 审查修复记录

- 基线：`6f257c9`（修复分支从该提交新建）。
- 分支：`fix/mainline-jdk21-review`。
- 范围：仅 `ALSplashTransformer.java`、`ALSplashFix.java`、`AschersLink.java` 的文案/注释，以及新增 `ALSplashTransformerTest.java`。
- 计划：工作区根目录 `主线splash审查修复计划.md`。

## 修改内容

### F1/F2：保留 Forge 启动门控，失败回退原始字节

- `SplashProgress.start()` 不再整段替换：保留 Forge 原配置读取、`enabled`/OptiFine 判定、禁用提前返回和 `miscPack` 初始化前缀；仅将启用分支替换为 `ALSplashFix.onSplashStart(configFile, resourcePackDir)` 调用后返回。
- 两个 `File` 槽按 `config/splash.properties` / `resources` 字符串常量和 `ASTORE` 定位，不依赖混淆字段名。
- 删除被替换段中的旧启动代码（`SharedDrawable`、`Thread.start`、崩溃回调、提示文本）及其异常表项和 StackMap 帧；保留前缀异常表项和帧。
- 所有结构不匹配、ASM 异常或注入失败均记录日志并返回原始字节，不再抛出运行时异常；类匹配同时检查 `transformedName`/`name`，仅处理三个精确 FQCN。
- `finish()` 重写为 `getstatic enabled; ifeq 末尾; onSplashFinish(); 末尾 RETURN`，不调用会写盘的 `disableSplash()`。
- `pause()`/`resume()` 只保留 `RETURN`。

### F3：生命周期、资源与 GL 状态

- `onSplashStart(File, File)` 保存 Forge 传入的绝对配置和资源路径；`ensureTextures()` 读取该配置，不再使用相对 CWD 路径。
- 资源查找顺序：`resourcePackDir` 目录或 zip 中的 `assets/<domain>/<path>`、`<path>`，然后 `Launch.classLoader`，最后自身类加载器。zip 条目读入内存后关闭文件句柄。
- `onSplashFinish()`（仅在 `active` 时）释放 logo/forge/font 纹理并清空引用、`charWidth`、`texInit` 和统计；异常路径也调用同一清理；`draw()` 进入时压入投影/模型矩阵及 GL 属性，`finally` 恢复。
- 资源缺失（文件不存在或无 ImageIO reader）视为本局无该纹理，不重试但不禁用整局 splash；I/O、ImageIO 或 GL 失败时清理本次已上传纹理、`texInit=false`、`active=false` 在本会话禁用。
- 未改变字体颜色和 Forge 动画的原有几何/矩阵布局。

### F5：AschersLink 文案

- TCP 状态行删除“收包预算 5000/帧”。
- `onChannelActive` 注释改为 `LegacyNetwork.finishRegistration` 经 Keel 的 `NetworkTransformer` 调用。
- 不改网络代码、不恢复 `NetworkManager` 变换。

### F6：静态测试

新增 `platform/legacy/src/launchwrapper/test/dev/aschers/splash/ALSplashTransformerTest.java`：

- 测试内用 ASM 合成 `SplashProgress`（含配置 `File` 槽、门控、旧启动代码、异常表、StackMap 帧、`finish()` 的 `enabled` 态和 `pause/resume`）、`ProgressManager`、`ProgressBar`；不加载 Forge/LWJGL/Minecraft 类。
- 断言启用门控保留、旧启动代码移除、禁用分支在 helper 调用前返回、`finish()` 共享末尾 `RETURN`、`pause/resume` 仅剩 `RETURN`。
- 断言缺少 `pause()` 或损坏字节时返回原始字节且不抛出。
- 断言 `push/pop/step` 每个返回前恰好一次 `pump()`。
- 用临时 `splash.properties` 断言 `readConfig` 字段；用临时目录和 zip 断言 `openResource` 内容。

## 离线验证结果

- `gradlew.bat -p D:/Projects/worktrees/mod-mainline-fixes :platform:legacy:1.7.10-forge:test --rerun-tasks --console=plain`：`BUILD SUCCESSFUL`；测试 XML 合计 18 项，失败 0（新增 `ALSplashTransformerTest` 5 项，原有 13 项）。
- `gradlew.bat -p D:/Projects/worktrees/mod-mainline-fixes :platform:legacy:1.7.10-forge:build --console=plain`：`BUILD SUCCESSFUL`。
- 构建产物 `platform/legacy/versions/1.7.10-forge/build/libs/ascherslink-0.1.0+1.7.10-forge.jar`：1,820,473 字节，SHA-256 `9905386F801956087061E09A28D5F71FD9C008E6E0F0A205C8E8E707245BD75C`；含 `dev/aschers/splash/ALSplashFix*.class`、`ALSplashTransformer.class`，清单含 `FMLCorePlugin: dev.keel.legacy.launchwrapper.KeelPlugin`。
- 真实 Forge 1.7.10.1614 `SplashProgress.class`（本地 jar，仅离线、不提交）经转换器处理：12015 → 10092 字节；反汇编确认 `start()` 保留 `getBool("enabled")`/OptiFine/`putstatic enabled` 门控和禁用提前返回，启用分支只调用 `onSplashStart(File,File)` 后返回；旧启动代码标记均不存在；`finish()` 为 `getstatic enabled; ifeq; onSplashFinish(); return`，禁用分支跳到共享 `RETURN`；`pause()/resume()` 仅 `RETURN`。转换结果通过 ASM `CheckClassAdapter` 校验。临时运行器位于仓库外，未提交，也未向项目添加 Forge 依赖。

## 未在本次 PR 进行的验收

- 12 次全新 JVM 冷启动、截图、`SharedDrawable` 计数、主线程渲染真机验证。
- Angelica `-Dorg.lwjgl.util.Debug=true` 调试 Mixin 实机验证。
- Java 8 Forge 实机启动验证。
- 真实 GL 驱动下的纹理生命周期、画面表现和异常清理验证。

以上仅由后续独立批准与执行的实机验收覆盖；本记录不代表这些项目已通过。

## 当前状态对齐（2027-01-02 01:49，以 docs/INDEX.md 与主线 311eb65 为准）

- 本分支 `fix/mainline-jdk21-review` HEAD `07e8782`（F1–F6 代码已通过主线 `6f257c9` 并入；本分支仅余本审查记录文档 57 行未合）。
- 主线 `ascherslink-1.7.10` 已前进至 `311eb65`（`6f257c9` JDK21、`0dc16b7` PR #1、`4315e10`/`57e2ed3` 上游 `fa00330`、`93c2f70`/`c20674e`/`3bfa390` Netty 4.1.93 与四 feat）；splash 代码已在主线，本分支无未合并代码冲突面。
- 上文「Java 8 Forge 实机验证未做」属历史事实；交付栈为 JDK21 + lwjgl3ify + Netty 4.1.93（见 `D:\Projects\aschers-requiem\docs\INDEX.md`）。

## 第二轮更新（2027-01-02）

- 先以 merge 方式把主线 `790d69a` 并入本 PR 分支：merge commit `3a4dd52`（父提交 `cc1d8f9` + `790d69a`），未 rebase。
- `AschersLink.java` 冲突按约定取主线语义：TCP 状态行使用「TCP 链路：TCP_NODELAY 已启用」，丢弃带“超时保护 120 秒”的旧文案；保留 PR 中准确的 `LegacyNetwork.finishRegistration` 注释。

### 纹理过滤修复

- `ALSplashFix.SplashTexture.uploadBody()` 的 `GL_TEXTURE_MIN_FILTER`、`GL_TEXTURE_MAG_FILTER` 从 `GL_LINEAR` 改为 `GL_NEAREST`，与 Forge 1.7.10.1614 `SplashProgress$Texture` 字节码一致（两处均为常量 9728）。
- 同步修正类头、`loadTexture` 注释中的 `GL_LINEAR` 描述。
- 新增测试 `ALSplashTransformerTest.splashTexturesUseGlNearestFilteringLikeForge()`：从类资源读取 `ALSplashFix$SplashTexture.class`，断言 `uploadBody` 的两次 `glTexParameteri` 使用 9728 且不含 9729。

### 离线验证结果（第二轮）

- `gradlew.bat -p D:/Projects/worktrees/mod-mainline-fixes :platform:legacy:1.7.10-forge:test --rerun-tasks --console=plain`：`BUILD SUCCESSFUL`；测试合计 39 项、失败 0（其中 `ALSplashTransformerTest` 6 项）。
- 说明：首次测试失败项 `LoginTest.quicCompressesAfterTheLoginWriteCompletes` 并非代码回归；原因是本机 `CARGO_TARGET_DIR=D:\Dev\cargo-target` 共享，PR worktree 的 `native/target/release/keel_jni.dll` 仍是旧的 19:07 构建。用 `CARGO_TARGET_DIR=<worktree>/native/target` 重建 native 后全部测试通过。
- `gradlew.bat ... :platform:legacy:1.7.10-forge:build --console=plain`：`BUILD SUCCESSFUL`；构建产物 `ascherslink-0.1.0+1.7.10-forge.jar`：1,937,648 字节，SHA-256 `4C835E216F6AA62490EA95C93C8E194AD26A46A62815FE0247DCB8721B4470E7`。
- `javap -c -p` 检查 `dev.aschers.splash.ALSplashFix$SplashTexture`：接口 `glTexParameteri` 前的过滤常量两处均为 `sipush 9728`（`GL_NEAREST`）。
