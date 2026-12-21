# API 23+ → API 21 改写对照表

目标 `minSdk` 是 **21**（覆盖 Android 5.0 与 5.1；验证设备实为 API 22，见
[`device-facts.md`](device-facts.md)）。下表把 Android 6.0 引入的 API 换成 5.x 上可用的等价写法。

> **使用方式**：改 `minSdk` 到 21 后跑 `./gradlew :app:lintDebug`，`NewApi` 检查会
> 一次性列出所有未做版本判断的调用点。以那份清单为准，逐条查本表。
>
> 本项目已设 `lint { fatal += "NewApi" }`，所以清单是自动的、不会漏。
> lint 会**漏掉** Kotlin 的 reified 扩展（见表末），需另行全局搜索。

---

## 1. Context / 服务获取

| API 23+ 调用 | 引入版本 | API 21 兼容写法 |
|---|---|---|
| `Context.getSystemService(Class)` | 23 | `ContextCompat.getSystemService(ctx, X::class.java)` |
| `ctx.getSystemService<X>()`（Kotlin reified 扩展） | 23 | `ContextCompat.getSystemService<X>(ctx)` |
| `Context.getSystemService(String)` | 1 | ✅ 可直接用 |
| `Context.getColor(int)` | 23 | `ContextCompat.getColor(ctx, id)` |
| `Context.getDrawable(int)` | 21 | ✅ 可直接用 |

## 2. 网络

| API 23+ 调用 | 引入版本 | API 21 兼容写法 |
|---|---|---|
| `ConnectivityManager.getActiveNetwork()` | 23 | `cm.activeNetworkInfo?.isConnected == true`（API 1） |
| `ConnectivityManager.getNetworkCapabilities(Network)` | 21 | ✅ 可直接用 |
| `ConnectivityManager.registerNetworkCallback(...)` | 21 | ✅ 可直接用 |
| `Network` / `NetworkCapabilities` / `LinkProperties` | 21 | ✅ 可直接用 |

## 3. 权限

| API 23+ 调用 | 引入版本 | API 21 兼容写法 |
|---|---|---|
| `Context.checkSelfPermission` | 23 | `ContextCompat.checkSelfPermission(ctx, perm)` |
| `Activity.requestPermissions` | 23 | `ActivityCompat.requestPermissions(activity, perms, code)` |
| `Activity.shouldShowRequestPermissionRationale` | 23 | `ActivityCompat.shouldShowRequestPermissionRationale(activity, perm)` |

## 4. PendingIntent（21/22 特有坑）

| API 23+ 调用 | 引入版本 | API 21 兼容写法 |
|---|---|---|
| `PendingIntent.FLAG_IMMUTABLE` | 23 | `if (SDK_INT >= 23) FLAG_IMMUTABLE else 0`（常量本身解析不到，是 `NoSuchFieldError` 不是方法缺失） |

## 5. 通知 / 前台服务

| API 23+ 调用 | 引入版本 | API 21 兼容写法 |
|---|---|---|
| `Context.startForegroundService()` | 26 | `ContextCompat.startForegroundService()` |
| `Service.startForeground(...)`（带 type 重载） | 29 | `ServiceCompat.startForeground(...)` |
| `NotificationChannel` 全部 API | 26 | 全程 `Build.VERSION.SDK_INT >= 26` 判断 |
| `NotificationManager.getActiveNotifications()` | 23 | 无 API 21 等价 —— 去掉该功能 |

## 6. 媒体 / 会话

| API 23+ 调用 | 引入版本 | API 21 兼容写法 |
|---|---|---|
| `AudioFocusRequest` | 26 | `audioManager.requestAudioFocus(listener, STREAM_MUSIC, GAIN)` 旧接口 |
| `MediaSessionManager.getActiveSessions()` | 23 | 改用 `MediaSessionCompat` |

## 7. View / Window / 设置

| API 23+ 调用 | 引入版本 | API 21 兼容写法 |
|---|---|---|
| `View.getRootWindowInsets()` | 23 | `ViewCompat.getRootWindowInsets(view)` |
| `UiModeManager.getNightMode()` | 23 | `context.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK` |
| `Settings.canWrite()` | 23 | `Settings.System.canWrite(context)`（API 19） |

## 8. ⚠️ Kotlin reified 扩展 —— lint 会漏

Kotlin 标准库的 `Context.getSystemService<T>()` 是 inline reified 扩展，编译后直连
framework 的 API 23 方法。**lint 的 `NewApi` 可能漏报**，必须手动全量搜索：

```powershell
Get-ChildItem app\src -Recurse -Include *.kt,*.java |
  Select-String -Pattern 'getSystemService\s*<|getSystemService\s*\(\s*\w+::class\.java' |
  ForEach-Object { "$($_.Path):$($_.LineNumber): $($_.Line.Trim())" }
```

两种写法都要改，统一收口到 `compat/Services.kt` 的 `systemServiceOrNull<T>(ctx)`
（见 [`compat/Services.kt`](../../app/src/main/java/com/weenas/castbay/compat/Services.kt)）。

## 9. 改写原则

1. **优先用 AndroidX 的 `*Compat` 类** —— 它们内部自带版本判断。
2. **没有 Compat 类的**（如 `UiModeManager.getNightMode`），直接读 `Configuration`。
3. **实在无法降级的**（如 `getActiveNotifications`），**降级为不调用**，留注释说明。
4. **不要全局屏蔽 `NewApi`** —— 确实无法消除的，用 `@SuppressLint("NewApi")` 并在同处注明降级路径。
5. **修一处就要修同类** —— 崩溃栈只暴露第一个炸点，改完重跑 lint 确认全清。
