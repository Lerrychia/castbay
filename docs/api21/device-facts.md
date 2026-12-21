# 设备事实表 —— CastBay 目标投影机

> **这是本项目唯一的设备事实来源。** 所有会话、所有 issue、所有代码评审都以本文件为准，
> 不要在对话里重新推断设备的 API 等级。
>
> 复核命令：`powershell -ExecutionPolicy Bypass -File tools/api21/device-probe.ps1`

---

## 1. 连接

| 项 | 值 |
|---|---|
| ADB 地址 | `192.168.100.199:5555` |
| ⚠️ 注意 | **不是** `192.168.0.199` —— 那个地址无响应，不要再试 |
| 连接命令 | `adb connect 192.168.100.199:5555` |
| 型号 | `Konka_Android_9255` |
| 产品名 | `PROJECTOR-V10` |
| SoC / 板型 | MTK `sf6592_wet_l`（MT6592，2014 年） |
| `ro.build.fingerprint` | `alps/full_sf6592_wet_l/sf6592_wet_l:9.0/LMY47I/1766456250:user/test-keys` |

### ⚠️ 网络前提：构建机必须与投影机同网段

投影机在 `192.168.100.x` 网段。**如果构建机的网卡不在这个网段，`adb connect` 会
以 10060 超时失败**，表现为「设备明明开着但连不上」。

2026-12-03 实测：构建机 WLAN 当时在 `192.168.47.216/21`（不覆盖 192.168.100.x），
两个接口都不可达：

```
ping -n 2 192.168.100.199                      -> 100% loss
ping -n 2 -S 192.168.96.1 192.168.100.199      -> Destination host unreachable
adb connect 192.168.100.199:5555               -> 10060 超时
```

**排查方法**：

```powershell
Get-NetIPAddress -AddressFamily IPv4 | Where-Object { $_.IPAddress -notlike '127.*' } |
  Select-Object IPAddress, InterfaceAlias, PrefixLength
```

本机地址必须落在 `192.168.100.0/24`（或至少与投影机同网段）才能直连。

**注意**：Windows 路由按最长前缀匹配。若本机同时有 `192.168.96.0/20` 之类的
虚拟网卡（Hyper-V / WSL 的 `vEthernet (Default Switch)`，地址 192.168.96.1），
它**看起来**能覆盖 192.168.100.x，但那是 NAT 网段，**并不代表能直连** ——
实测会回 "Destination host unreachable"。不要被这条路由误导。

---

## 2. 真实系统版本 —— **Android 5.1 / API 22**

这台机器对外宣称 Android 9.0，那是**厂商改的营销字符串**。框架本身是 API 22。

| 证据 | 内容 |
|---|---|
| `/system/build.prop` | `ro.build.version.sdk=22` 与 `ro.build.version.release=9.0` **并存** —— 只有 release 被改了 |
| fingerprint 里的 `LMY47I` | 这是 **Android 5.1.1** 的 build tag，与 `9.0` 自相矛盾 |
| `Context.getSystemService(Class)` | **API 23 才有的方法**，本机 framework.jar 中不存在 → 运行时 `NoSuchMethodError` |
| `ConnectivityManager.getActiveNetwork()` | **API 23 才有的方法**，同样不存在 |
| SystemUI | `versionCode=22 targetSdk=22`（真 Android 9 应该是 28） |
| 设备 shell | 缺 `grep` / `sort` / `head` / `cmd` |
| MTK 遗留属性 | `ro.mediatek.version.sdk=4`、`ro.mediatek.version.release=K1001P95`（Android 4.4 时代的 MTK 码） |
| `ro.build.version.codename` | `REL` |

**结论**：ROM 里预装的是 Android 9 时代的应用（Mango TV、Gitv Video、webview 独立包等），
但**底层框架是 Android 5.1**，厂商只改了 `release` 字段。

> 本次改造的目标是 `minSdk 21`（Android 5.0），**比这台设备（22）还低一档**，
> 目的是同时覆盖 5.0 和 5.1。设备是 22，只是验证目标之一。

---

## 3. 设备限制

| 项 | 值 | 影响 |
|---|---|---|
| **root** | **无**（`adbd cannot run as root in production builds`，shell uid=2000） | **改不了 `ro.build.version.sdk`**，只能在应用侧解决 |
| **ABI** | **仅 `armeabi-v7a`**（`armeabi-v7a,armeabi`），无 arm64-v8a | arm64-only 的 APK 永远装不上 |
| `/data` 剩余 | 约 3.4 GB | 安装体积受限 |
| 设备 shell | 无 `grep`/`sort`/`head`/`cmd` | 过滤/排序一律在**本地**做，不要 `adb shell "... | grep"` |

---

## 4. 投影机预装的可用投屏 app

| 包名 | 版本 | minSdk | 状态 |
|---|---|---|---|
| `com.dangbei.screencast` | V2.8.3 | **21** | ✅ 已验证可正常运行 |

它是目前**唯一开箱即用**的投屏方案 —— 如果只是要把手机屏幕投上去，不需要等 CastBay 改完。

---

## 5. 本项目的约束

| 约束 | 值 |
|---|---|
| `minSdk` | **21**（原为 23，目标覆盖 Android 5.0） |
| `targetSdk` | 保持 35，**不要降** |
| `compileSdk` | 保持 37（Android 17 "Cinnamon Bun"，SDK 包 `platforms;android-37.0`） |
| ABI | 已含 `armeabi-v7a`（`app` 与 `airplay` 均配 `armeabi-v7a, arm64-v8a`，无需改） |
| 原生模块 | `libcastbay_protocol.so`（`airplay/` 模块，NDK 27 + CMake）—— API 21 兼容性 Phase 5 实测 |
| desugaring | `java.time`/`stream`/`Optional` 用了约 11 处，minSdk < 26 必须开 core library desugaring |

---

## 6. 已确认的崩溃点（2026-12-07 对 `weenas/castbay@main` 全量 grep）

| 位置 | 崩因 |
|---|---|
| `getSystemService(Class)` 15 处 / 11 文件（AirPlayService、AudioFocus、NetworkMonitor、ReceiverSettings、ScreenLauncher、Diagnostics 等） | API 23 方法，21/22 上 `NoSuchMethodError` |
| `service/NetworkCheck.kt:157` — `connectivity.activeNetwork` | API 23 |
| `service/NetworkMonitor.kt:125` — `checkSelfPermission` | API 23 |
| `service/AirPlayService.kt:302` — `PendingIntent.FLAG_IMMUTABLE` | API 23 常量，21/22 上 `NoSuchFieldError`（旧 SOP 漏掉的一处） |

完整清单与兼容写法见 [`compat-table.md`](compat-table.md)。

---

## 7. 排查方法论（避免重复劳动）

1. **先量 API 等级，再看 `release`**。`ro.build.version.release` 不可信。
2. **崩溃栈 + R8 mapping 定位源码行**：崩溃帧形如 `pf.<init>(r8-map-id-xxx:318)`，
   用 mapping 反查混淆名 → 原始类名与行号。原始类名通常有效，行号只作参考。
3. **dex 扫描**：`tools/api21/_dex_probe.py` 列出被引用的 framework 方法与调用类。
   它**分不清**哪些调用带版本判断 —— 以 lint 的 `NewApi` 为准。
4. **`adb logcat` 是唯一权威的失败原因**。`INSTALL_*` 错误码只是摘要，
   真正的 `Caused by` 在 `PackageParser` / `JarVerifier` 的堆栈里。
