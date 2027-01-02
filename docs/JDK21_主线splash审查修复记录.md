# JDK21 mainline splash review fix record

- Baseline: `6f257c9` (the fix branch was created from this commit).
- Branch: `fix/mainline-jdk21-review`.
- Scope: only `ALSplashTransformer.java`, `ALSplashFix.java`, wording/comments in `AschersLink.java`, and the new `ALSplashTransformerTest.java`.
- Plan: workspace root `主线splash审查修复计划.md` (Chinese planning note kept outside the repository).

## Changes

### F1/F2: keep the Forge startup gate and fall back to the original bytes

- `SplashProgress.start()` is no longer replaced as a whole: Forge's config reading, the `enabled`/OptiFine decision, the disabled early return and the `miscPack` init prefix stay; only the enabled branch is replaced with `ALSplashFix.onSplashStart(configFile, resourcePackDir)` followed by a return.
- The two `File` slots are located through the `config/splash.properties` / `resources` string constants and `ASTORE`, not through obfuscated field names.
- Old startup code in the replaced region (`SharedDrawable`, `Thread.start`, crash callbacks, hint text) and its exception table entries and StackMap frames are removed; prefix table entries and frames are kept.
- Every structural mismatch, ASM exception or failed injection is logged and returns the original bytes instead of throwing; class matching checks `transformedName`/`name` and only handles the three exact FQCNs.
- `finish()` is rewritten as `getstatic enabled; ifeq end; onSplashFinish(); end: RETURN` and never calls the disk-writing `disableSplash()`.
- `pause()`/`resume()` keep only `RETURN`.

### F3: lifecycle, resources and GL state

- `onSplashStart(File, File)` stores the config and resource paths passed by Forge; `ensureTextures()` reads that config instead of a CWD-relative path.
- Resource lookup order: `assets/<domain>/<path>` or `<path>` in the `resourcePackDir` directory/zip, then `Launch.classLoader`, then this class's loader. Zip entries are read into memory and the file handle is closed.
- `onSplashFinish()` (only while `active`) releases the logo/forge/font textures and clears references, `charWidth`, `texInit` and session counters; failure paths use the same cleanup. `draw()` saves the entry matrix mode, projection/model matrices, viewport and GL attributes and restores them in `finally` (including the entry matrix mode).
- A missing resource (file absent or no ImageIO reader) means this session simply has no such texture; it is not retried and does not disable the whole splash. An I/O, ImageIO or GL failure releases textures uploaded so far, resets session state, sets `active=false` and latches splash off for the rest of the JVM.
- Font colour and Forge's original animation geometry/matrix layout are unchanged.

### F5: AschersLink wording

- The TCP status line drops the obsolete "5000 packets/frame receive budget" text.
- The `onChannelActive` comment now says `LegacyNetwork.finishRegistration` is called by Keel's `NetworkTransformer`.
- No network code changes; `NetworkManager` transformation is not restored.

### F6: static tests

New `platform/legacy/src/launchwrapper/test/dev/aschers/splash/ALSplashTransformerTest.java`:

- ASM-synthesised `SplashProgress` (config `File` slots, gate, old startup code, exception table, StackMap frames, `finish()` `enabled` state and `pause/resume`), `ProgressManager` and `ProgressBar` fixtures; no Forge/LWJGL/Minecraft classes are loaded.
- Asserts that the startup gate is kept, old startup code is removed, the disabled branch returns before the helper, `finish()` shares one trailing `RETURN`, and `pause/resume` keep only `RETURN`.
- Asserts that a missing `pause()` or corrupt bytes return the original bytes without throwing.
- Asserts exactly one `pump()` before every `push/pop/step` return; a partial structure (missing method, overload, or return site) falls back to the original bytes.
- Uses a temporary `splash.properties` to assert `readConfig` fields, and temporary directories/zips to assert `openResource` content and that archive I/O failures are propagated.
- Asserts that texture uploads/draws use `GL_NEAREST` (9728) and that the GL state/failure-handling paths are present in the compiled bytecode.

## Offline verification

- `gradlew.bat -p D:/Projects/worktrees/mod-mainline-fixes :platform:legacy:1.7.10-forge:test --rerun-tasks --console=plain`: `BUILD SUCCESSFUL`; 43 tests in the legacy module, 0 failures (10 in `ALSplashTransformerTest`).
- `gradlew.bat -p D:/Projects/worktrees/mod-mainline-fixes :platform:legacy:1.7.10-forge:build --console=plain`: `BUILD SUCCESSFUL`.
- Real Forge 1.7.10.1614 `SplashProgress.class` (local jar, offline only, not committed) through the transformer: 12015 -> 10092 bytes; disassembly confirms `start()` keeps the `getBool("enabled")`/OptiFine/`putstatic enabled` gate and the disabled early return, the enabled branch only calls `onSplashStart(File,File)` and returns, none of the old startup markers remain, `finish()` is `getstatic enabled; ifeq; onSplashFinish(); return`, and `pause()/resume()` are only `RETURN`. The result passes ASM `CheckClassAdapter`. The temporary runner lives outside the repository and no Forge dependency was added to the project.

## Verification not performed in this PR

- Twelve fresh-JVM cold starts, screenshots, `SharedDrawable` counts and main-thread rendering on a real game instance.
- Angelica `-Dorg.lwjgl.util.Debug=true` Mixin verification on a real instance.
- Java 8 Forge real-instance startup verification (historical; the delivery stack is JDK21 + lwjgl3ify + Netty 4.1.93).
- Texture lifecycle, visible rendering and failure cleanup on a real GL driver.

Those items are covered only by separately approved real-instance acceptance; this record does not claim they passed.

## Status alignment (2027-01-02 01:49, per docs/INDEX.md and mainline 311eb65)

- This branch `fix/mainline-jdk21-review` is at `07e8782` (F1-F6 landed through mainline `6f257c9`; only this review record remained unmerged on this branch).
- Mainline `ascherslink-1.7.10` has advanced to `311eb65` (`6f257c9` JDK21, `0dc16b7` PR #1, `4315e10`/`57e2ed3` upstream `fa00330`, `93c2f70`/`c20674e`/`3bfa390` Netty 4.1.93 and four feats); the splash code is already on mainline and this branch has no unmerged code conflict.

## Round-two update (2027-01-02)

- Merged mainline `790d69a` into this PR branch with a merge (not a rebase): merge commit `3a4dd52` (parents `cc1d8f9` + `790d69a`).
- Resolved the `AschersLink.java` conflict using mainline semantics: the TCP status line says "TCP_NODELAY enabled" and the obsolete "120-second timeout protection" wording was dropped; the accurate `LegacyNetwork.finishRegistration` comment from this PR was kept.

### Texture filtering fix

- `ALSplashFix.SplashTexture.uploadBody()` now uses `GL_NEAREST` for `GL_TEXTURE_MIN_FILTER` and `GL_TEXTURE_MAG_FILTER`, matching the Forge 1.7.10.1614 `SplashProgress$Texture` bytecode (constant 9728 in both places).
- Corrected the `GL_LINEAR` wording in the class header and `loadTexture` comments.
- Added `ALSplashTransformerTest.splashTexturesUseGlNearestFilteringLikeForge()`: reads `ALSplashFix$SplashTexture.class` from class resources and asserts both `glTexParameteri` calls in `uploadBody` use 9728 and never 9729.

### Sourcery follow-up fixes (round two)

- Shared `endSession(boolean)` now handles finish and failure: it clears active/mainThread, saved config/resource files, stats, `lastFrame`, `shotsDir`, textures and `texInit`; a failure latches splash off for the rest of the JVM and later `onSplashStart()` calls are rejected.
- Texture upload and draw now check GL errors; a non-zero error throws, releases this module's textures, resets the session and disables it.
- `draw()` saves the entry matrix mode via `glGetInteger(GL_MATRIX_MODE)`, saves `GL_VIEWPORT_BIT` and `GL_TRANSFORM_BIT` in addition to the previous attribute bits, and restores the entry mode in `finally`. `drawBar()` pairs every matrix push with a `finally` pop, and the bar group in `draw()` is also popped in `finally`.
- `openResource()` now declares `IOException` and propagates directory-open, archive-open and archive-read failures; a genuinely absent resource still returns `null`.
- `injectPump()` validates the exact expected ProgressManager/ProgressBar method descriptors and return sites before rewriting; any missing method, unexpected overload, wrong return type or missing return site rejects the class and `transform()` returns the original bytes.
- This document was translated to English in response to the language convention review.

### Offline verification (round two)

- `gradlew.bat -p D:/Projects/worktrees/mod-mainline-fixes :platform:legacy:1.7.10-forge:test --rerun-tasks --console=plain`: `BUILD SUCCESSFUL`; 43 tests, 0 failures (10 in `ALSplashTransformerTest`).
- The first test failure (`LoginTest.quicCompressesAfterTheLoginWriteCompletes`) was not a code regression: the shared `CARGO_TARGET_DIR=D:\Dev\cargo-target` left the PR worktree with a stale `native/target/release/keel_jni.dll`. Rebuilding with `CARGO_TARGET_DIR=<worktree>/native/target` made all tests pass.
- `gradlew.bat ... :platform:legacy:1.7.10-forge:build --console=plain`: `BUILD SUCCESSFUL`.
- `javap -c -p` on `dev.aschers.splash.ALSplashFix$SplashTexture`: both `glTexParameteri` filter arguments are `sipush 9728` (`GL_NEAREST`).
- `gradlew.bat -p D:/Projects/worktrees/mod-mainline-fixes build --console=plain` (full tree) fails in files not touched by this PR: `:build-logic:test` (`MinecraftApiTest`, `VerifyModJarTest` call `gameFor()` with targets removed from the fork's `games` list) and `:java:netty:compileNetty40Java` (`ForgeStream` references `TcpGameChannel`, which the netty40 source set excludes). Both failures also exist at mainline `790d69a` and are unrelated to the splash changes; `:java:core`, `:java:netty` (default variants) and `:platform:legacy:1.7.10-forge` tests pass.
- One-line summary: 39 legacy tests passed before these follow-ups; 43 legacy tests pass now.