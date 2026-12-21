# CastBay Android 5.0 (API 21) 兼容改造方案（arena 合成版）

> 本文取代 2026-12-07 的 `refactor-api21.md`（那份的清单数字与依赖结论已被对抗审查证伪）。
> 本文由 2026-12-09 的 arena 赛马合成：base = haiku 方案（35 分），
> 嫁接 sonnet 的符号集证明门 + 依赖天花板注释，嫁接 opus 的 `ContextCompat` 服务委托。
> 凡标「实测」处，均有真实命令输出为据，见 `.audit/arena-api21/grounding.md` 与三份候选方案。

**Goal:** 把 `com.weenas.castbay` 的 `minSdk` 从 23 降到 21，在 Android 5.0（API 21）及以上安装运行，
清零所有未做版本判断的 API 23+ 调用。目标投影机实为 API 22（覆盖）。
**Scope:** 只做 `weenas/castbay` 的 Android 部分（`:app`、`:airplay`、`third_party/`）。desktop/web 不参与。

---

## 1. 已核实的事实与三处更正

### 1.1 仓库与主机

- 两个 Android 模块：`:app`（143 个 .kt）、`:airplay`（原生 JNI + CMake，1 个 Kotlin 文件）。
- AGP 9.4.1，Kotlin 2.4.21，Gradle wrapper 9.8.2（services.gradle.org 本机不通，但腾讯镜像可预置，实测 `./gradlew --version` 可跑通）。
- 两模块 minSdk 23、compileSdk 37；app targetSdk 35。app 有 `lint { fatal += "NewApi" }`，airplay 没有。
- Windows 主机无 make、无 CMake、`bash` 解析到 WSL 桩、`uname -s`=MINGW64。github.com 的 git 端口不通，但 `gh`（API）、`codeload`（tarball）、`dl.google.com`、`gitee.com`、腾讯镜像可达。
- 本机 WLAN 在 192.168.31.23，投影机 192.168.100.199 不可达，P5 需换同网段机器。

### 1.2 依赖（实测 minSdk，直接下 AAR 读 manifest）

- minSdk 23（9 个，须降级）：core-ktx/core 1.19.1、compose ui/foundation 1.12.1、media3 五个 1.11.1。
- minSdk 21（不动）：material3 1.4.0、activity-compose 1.9.0、lifecycle-viewmodel-compose 2.8.2。
- **天花板**：material3 1.5.0 = minSdk 24（不能升到它）；core 1.18.0、compose 1.10.0、media3 1.9.0 起 = 23。

### 1.3 API 23+ 调用清单（以 lint 为唯一完整源，实测 58 处 NewApi）

grounding 的「18 处」严重低估。minSdk=21 时 lint 报 **58 处 NewApi**，覆盖：

- `getSystemService(Class)`：17 处 / 11 文件，其中 3 处已守卫（AirPlayService:267、ScreenLauncher:59、Diagnostics:96）不必迁，**14 处未守卫**。
- `AudioTrack.Builder`（3 站点）+ `AudioTrack.write(byte[],int,int,int)`（1）。
- `MediaCodec.setCallback(cb,handler)`（3）+ `MediaCodec.setOutputSurface`（1）。
- `Display.getSupportedModes()`/`Display.getMode()`/`Display.Mode` getter（AirPlayManager:164/180/181，投屏路径，必崩点）。
- `KeyGenParameterSpec.Builder`（LinkIdentity，CastBay Link 依赖）。
- `Surface.lockHardwareCanvas`（仅 debug 源集）。
- `connectivity.activeNetwork`（1）、`checkSelfPermission`（1）、`PendingIntent.FLAG_IMMUTABLE`（1）。

### 1.4 三处对 grounding 的更正（均实测）

- **C1**：`UiModeManager.getCurrentModeType()` 是 **API 1**，不是 23。`api-versions.xml:9163` 无 `since` 属性，lint 也不报。`DeviceType.kt:20` 不需要改。
- **C2**：`PendingIntent.FLAG_IMMUTABLE` 是编译期常量，kotlinc 内联进字节码（`ldc_w #595 // int 67108864`），**不是** NoSuchFieldError。非崩溃点，按整洁性改、不按崩溃改。
- **C3**：`:app:lintDebug` 在今天的 main 上就已经失败（media3 `UnsafeOptInUsageError` 等），门禁必须用 `:app:lintVitalRelease`（CI 同款），不是 `lintDebug`。
- java.time/stream/Optional 全仓库 0 处，降级后的依赖也不引入（实测 release dex 0 个 java/time）→ **不开 core library desugaring**。

---

## 2. 依赖策略

| artifact | 现 | 目标 | 目标 minSdk |
|---|---|---|---|
| androidx.core:core-ktx / core | 1.19.1 | **1.17.0** | 21（1.18.0=23） |
| compose-bom | 2026.09.00 | **2025.11.01**（ui/foundation/runtime 1.9.5） | 21（1.10.0=23） |
| media3 ×5 | 1.11.1 | **1.8.1** | 21（1.9.0=23） |
| material3 / activity-compose / lifecycle | 1.4.0 / 1.9.0 / 2.8.2 | 不动 | 21 |

- 每个 pin 处加注释说明天花板，防止 Dependabot 升回去破坏 merger。
- 不用 `tools:overrideLibrary`（骗过 merger，运行时必崩）。
- `airplay/build.gradle.kts` 的 minSdk 也必须降到 21（否则 merger 先拦它）。

---

## 3. 原生策略

**权威构建在 Linux（CI）**：Windows 无 make、无 CMake、bash 是 WSL 桩、uname=MINGW64，且 github git 端口不通。
CI 的 `android.yml` 今天就是绿的（2026-12-08 成功），已有正确的子模块命令与 NDK+CMake。

- **子模块填充**：
  - alac：本地对象已就绪，离线恢复 `git -C third_party/alac checkout --force c38887c5…`（不改 gitlink）。
  - openssl：CI 用 `git submodule update --init -- third_party/openssl`；Windows 若需源码，用 codeload 固定 SHA tarball 或 `gitee.com/mirrors/openssl.git` 的 `openssl-3.5.10` tag（commit 与 gitlink 相等，P2 校验）。
- **`__ANDROID_API__` 落到 21**：`tools/build-openssl.sh` 第 18 行 `API=23` 改为**从 `airplay/build.gradle.kts` 的 minSdk 推导**（单一事实源，stamp 已含 `api $API`，改动自动失效缓存）。
- **Windows 不跑 OpenSSL**：`airplay/build.gradle.kts` 的 `buildOpenSsl` 加 `onlyIf { !isWindows }`，另加 `checkOpenSsl` 校验预编译 `libcrypto.a` 存在（可诊断报错）。
- **符号集证明门（sonnet 嫁接）**：新增 `tools/ci/check-libcrypto-api.sh`，用 `llvm-nm --format=posix` 做未定义 vs 已定义符号集差，
  证 libcrypto 不引用任何 API 21 缺失的 libc 符号（23→21 差 93 个符号，如 `__cxa_thread_atexit_impl`）。辅以 `llvm-readelf --notes` 校验 `.note.android.ident` 首字 = `15 00 00 00`（=21，基线 `17 00 00 00`=23）。

---

## 4. 兼容层

新增单包 `app/src/main/java/com/weenas/castbay/compat/`，**所有新的 `Build.VERSION.SDK_INT` 分支只允许出现在这个包**。
**硬规则**：分支必须写字面量 `Build.VERSION.SDK_INT >= 23`，不能写 `Compat.atLeast(23)` helper（实测 helper 会让 lint 丢失流分析、仍报 NewApi）。

文件与覆盖：

- `Services.kt`（opus 嫁接：用 `ContextCompat` 委托，不手写 Class→name 映射）：
  ```kotlin
  fun <T> Context.systemServiceOrNull(clazz: Class<T>): T? = ContextCompat.getSystemService(this, clazz)
  fun <T> Context.systemService(clazz: Class<T>): T =
      systemServiceOrNull(clazz) ?: error("${clazz.simpleName} is not available")
  ```
  调用点仍传 `Foo::class.java`；原 `?: return`/`?.` 处用 `systemServiceOrNull`，原非空直用处用 `systemService`。
- `Network.kt`：`hasPermission`（23 用 `checkSelfPermission`，否则 `checkPermission`）、`hasActiveNetwork`（23 `activeNetwork`，否则 `activeNetworkInfo`）。
- `Displays.kt`：`panelSize()`/`modeDescriptions()`（23 用 `supportedModes`，否则 `getSize(Point)`）。
- `Audio.kt`：`pcm16Track()`（23 用 `AudioTrack.Builder`，否则旧构造器）、`writePcm16()`（23 四参非阻塞，否则三参阻塞——写进 ADR）。
- `Codecs.kt`：`setCallback(cb,handler)`（23 两参，否则一参）、`setOutputSurface`（<23 返回 false，调用方重建 decoder）。**不能用 try/catch 兜底**：`NoSuchMethodError` 是 Error 不是 Exception。
- `LinkKeys.kt`：`KeyGenParameterSpec.Builder` 相关，<23 抛 `UnsupportedOperationException`（CastBay Link 在 5.x 不可用，被既有 `catch(Throwable)` 兜住，AirPlay/DLNA 不受影响）。
- `Surfaces.kt`（debug 源集）：`lockCanvas()`（23 `lockHardwareCanvas`，否则 `lockCanvas(null)`）。

不改：`DeviceType.kt:20`（getter API 1）、`AirPlayService:302` FLAG_IMMUTABLE（内联，可选整洁化）、3 处已守卫的 getSystemService(Class)、`getSystemService(String)` 6 处（API 1）。

---

## 5. 分阶段执行（每 Phase 一条可跑 verify，标注主机）

主机：**WIN**=Windows 构建机、**CI**=GitHub Actions ubuntu-latest、**DEV**=投影机。

- **P0 主机准备（WIN）**：腾讯镜像预置 Gradle 9.8.2 到 wrapper 缓存 + 导出 JAVA_HOME/ANDROID_HOME/GRADLE_USER_HOME + `sdk install cmake/3.22.1`。
  verify：`./gradlew --version` 打印 Gradle 9.8.2。
- **P1 依赖层（WIN）**：minSdk 21 + 降级（§2）。
  verify：`./gradlew :app:processDebugMainManifest -x :airplay:buildOpenSsl -x :airplay:applyUxPlayPatches` → BUILD SUCCESSFUL（merger 是闸门）。
- **P2 原生层（CI/Linux）**：子模块填充 + `API` 推导 + `check-libcrypto-api.sh`。
  verify：`bash tools/ci/check-libcrypto-api.sh 21` → 两 ABI「API 21 clean」；`llvm-readelf -n libcrypto.a` note 首字 `15 00 00 00`。
- **P3 兼容层（WIN）**：§4 落地。
  verify：`./gradlew :app:lintVitalRelease -x :airplay:buildOpenSsl -x :airplay:applyUxPlayPatches` → BUILD SUCCESSFUL 且 NewApi=0；边界 grep（compat/ 之外无 `VERSION_CODES.M|SDK_INT >= 23`）。
- **P4 全量构建（CI）**：`./gradlew assembleDebug :app:testDebugUnitTest :app:lintVitalRelease --stacktrace` → 全绿；`aapt2 dump badging` 显示 `sdkVersion:'21'`、`versionCode:'137'`（AGENTS.md 防漂）。
- **P5 设备冒烟（DEV，须 192.168.100.x 网段）**：`adb connect` → `install-and-smoke.ps1` → 无 FATAL EXCEPTION；再人工过投屏（重点投屏路径，因为 Display/MediaCodec 就在这条路径上）。APK 从 CI 用 `gh run download` 取（实测可用）。
- **P6 CI + ADR（CI/文档）**：`android.yml` 加 `:airplay:lintDebug` 与 `check-api21.sh` 步骤、OpenSSL cache key 加 `-api21`；写 ADR（结论由人拍板）；分两 PR（airplay/原生 + app/兼容）。

---

## 6. 风险登记（要点）

- media3 1.11→1.8 / compose 1.12→1.9 行为差异：编译过但真机未验，P5 必测投视频+音乐。
- 5.x 上 AudioTrack 老构造器/阻塞写：兼容层转换异常，ADR 记录。
- CastBay Link 在 21/22 不可用：显式抛异常，ADR 记录。
- 本机不在投影机网段：P5 换机器。
- Dependabot 升依赖破坏 merger：pin 注释 + CI 的 manifest 断言。
- libcrypto 引用 21 缺失符号：`check-libcrypto-api.sh` 符号集证明（而非仅 stamp）。

---

## 7. CI / 设备冒烟 / ADR

- CI：`android.yml` 现有命令已够，加 `:airplay:lintDebug`、`check-api21.sh`（native ELF note=21 + merged manifest sdkVersion=21 + stamp api 21）、OpenSSL cache key `-api21`。API 21/22 不进 CI 模拟器矩阵（APK 仅 arm ABI，x86 镜像装不上），由真机覆盖。
- 设备冒烟：投影机 API 22 是唯一运行时证明；`install-and-smoke.ps1` + 真投屏；host 侧过滤 `NoSuchMethodError|NoSuchFieldError|UnsatisfiedLinkError|FATAL EXCEPTION`（设备无 grep，过滤在本地）。
- ADR：`docs/api21/adr-0001-min-sdk-21.md`，记录 minSdk 21 决策、依赖降级天花板、compat 单包边界、CastBay Link 与 AudioTrack 阻塞写的已知缺口、原生构建主机归属、回滚方式。

---

## ALTERNATIVES CONSIDERED AND REJECTED

- `tools:overrideLibrary` 强压：骗过 merger，运行时必崩。
- 目标 22 而非 21：工作量相同、覆盖更少，且无依赖停在 22。
- 开 core library desugaring：全仓库 0 处 java.time/stream/Optional，白加 1.5MB。
- 手写 Class→name 服务映射：ContextCompat 已维护同表，自写会漂（本方案已用 ContextCompat 委托）。
- 在 Windows 装 make 移植 OpenSSL 构建：可行性未证且 github 不通，收益低；Windows 改为消费 CI 预编译产物。
- 用 `try/catch(Throwable)` 兜 NoSuchMethodError：Error 不是 Exception，且无法表达「改用旧 API」；显式判版本才对。
- 用 `Compat.atLeast(N)` helper：lint 流分析失效，实测仍报 NewApi。
- 把 minSdk 提到 24/26 保新依赖：与目标相反，砍掉 API 22 投影机。
- 用旧 prefab OpenSSL 1.1.1k：许可证与 GPL-3.0 不兼容且 EOL。
