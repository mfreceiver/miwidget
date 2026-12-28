# miwidget 架构说明

> 面向维护者与 AI 协作代理的代码结构总览。关键设计裁定见 [DECISIONS.md](DECISIONS.md)，真机与模拟器冒烟清单见 [SMOKE_TESTS.md](SMOKE_TESTS.md)。

## 1. 模块划分与依赖方向

```
:app (Android UI + Glance + Alarm/ForegroundService + DataStore)
  └── implementation project(":core")
         ▲
         │ 纯 JVM（严禁引入 android.* / androidx.*）
         │
       :core (ChelaileClient, QuotaClient, CancellableCall)
```

- **`:core`**（纯 Kotlin/JVM，由 [scripts/check.sh](scripts/check.sh) 强制校验无 Android 依赖）：
  - `com.mar.miwidget.client.chelaile`：`ChelaileClient`、`ChelaileCrypto`、`ChelaileDigest`、`ChelaileModels`、`LineQueries`。负责车来了协议请求构建、MD5 签名、`encryptResult` AES-256-ECB 解密、明文/解密统一结构校验、`ChelaileHttpException`/`ChelaileException` 错误分类及领域分钟计算。
  - `com.mar.miwidget.client.quota`：`QuotaClient`、`QuotaEndpoint`、`QuotaModels`、`QuotaParser`、`QuotaQueries`。负责 gpt-relay `/status/upstream?schema=2` 请求、严格 `upstreams` 校验解析、单在途线程安全追踪与异常隔离日志回调。
  - `com.mar.miwidget.client`：`CancellableCall`，将 OkHttp `Call` 桥接至协程取消。
- **`:app`**（Android 应用与小组件，按严格单向拓扑分层、零跨包循环依赖）：
  - `com.mar.miwidget.app`：`MiwidgetApplication`（进程组合根，初始化 `DebugLog` 并向 `Experience` 注入小组件刷新回调）、`Widgets`（桌面 `1×1`/`2×1` 统一刷新调度队列）。
  - `com.mar.miwidget.config`：`TripConfig` / `TripConfigCodec`、`TripTransfer`（单条 Base64 导出/导入）、`ConfigRepository`（`ConfigLocks` + `DataStoreTripConfigPersistence` + `VersionedTrips`）、`QuotaSettings`、`QuotaDisplaySettings`（含损坏 JSON / 非法顶层容器 `ConfigFormatException` 防覆盖保护）、`BusTrackingSettings`（含带版本指数退避重连 `flowVersioned`）。
  - `com.mar.miwidget.retry`：`RetryBackoff`（指数退避、冷流重订阅与不吞 `CancellationException` 的 `runSuspendCatching`）。
  - `com.mar.miwidget.data`：`BusConfig`（固定广州城市码 `CITY_ID = "040"`，无城市配置）、`UiState` / `UiStateCodec`、`ResourceState` / `StateStore`、`Projection`、`QuotaDisplayResolver`、`DetailContract`、`WaitLabels`、`Mappers`、`Schedule`、`Freshness`、`WakePlan`、`ResetHint`、`Rerender`、`QuotaNaming`、`WindowScale`。
  - `com.mar.miwidget.work`：`BusHttp`（进程共享公交 `OkHttpClient` 连接池与调度器，调用取消独立隔离）、`Experience` / `ExperienceEngine`（单一状态协调器）、`BusTrackingService` / `BusTrackingController` / `BusTrackingStore`（只读状态与权限中止提示视图）/ `BusTrackingNotifications`（纯向下依赖 `data` 契约与通知执行器）、`BusTrackingEngine`（整行程与按车两种关注会话；`TrackedBus` / `evaluateBusRound` 为纯函数，车辆身份取自上游 `busId`）、`TimepointScheduler` / `RerenderScheduler` / `RerenderReceiver` / `BootReceiver`（非精确闹钟与开机重排）。
  - `com.mar.miwidget.ui`：
    - 配置主入口：`MainActivity`、`TripScreens`、`QuotaSettingsScreen`、`QuotaDisplaySection`、`LogScreen`；共享视觉与弹窗推导模型位于 `Theme`、`Palette`、`Dims`、`Fmt`、`QuotaScale`、`Spinner`、`DialogModels`、`DialogText`。
    - 详情弹窗（`ui.dialog`）：`DetailActivity`、`DetailScreen`、`BusDialogContent`、`QuotaDialogContent`、`DialogActions`、`DialogSession`、`DialogSort` 等。
    - 桌面小组件（Glance，WorkManager 仅用于组件会话）：`ui.one.MiWidget1x1`（1×1 按钮）、`ui.half.MiWidget2x1` / `HalfContent`（2×1 条块），共用 `ui.strip`（`Shared`、`StripText`、`QuotaBar`、`WidgetQuota`）。
  - `com.mar.miwidget.debuglog`：`DebugLog`（统一同步锁覆盖内存环形缓冲 + 文件落盘/轮转/清空/快照，按 Unicode 码点与 UTF-8 字节预算截断避免半字符 `\uFFFD`）。

### 层级约束与依赖门禁（已清零循环债务）

- **强制约束**（[scripts/check.sh](scripts/check.sh) `[2/6]` 阻断校验）：
  - `:core` 不依赖任何 `android.*` / `androidx.*`。
  - `data` 不依赖 `work` 或 `ui*`；`config` 不依赖 `ui*`（亦不依赖 `data` / `work`）。
  - `:app` 全源码禁止任何跨包循环依赖（当前 0 环；DAG 拓扑序：`app` → `{ui.dialog, ui.one, ui.half}` → `ui.strip` → `ui` → `work` → `data` → `config` → `{retry, debuglog, com.mar.miwidget}`）。

### `ResourceState.mirror()` 兼容字段清单

`UiState.mirror(periods, now, zone)` 用于在一次事务写回时把现代多槽位状态投影到历史顶层字段，以保持降级与既有序列化兼容：

| 字段 | 镜像来源 | 退化 / `periods == null` 行为 |
|---|---|---|
| `screen` | `Screen.QUOTA` | 保留原 `screen` |
| `loading` / `loadingSince` | 在途 `busEntries`/`quotaEntry.attempt` 按最大 `startedAt` 优先；否则未迁移历史 `loading` | 同左 |
| `bus` | 匹配当前 `busFocus` 与 `tripRevisions` 的 `busEntries` 快照 | 保留原 `bus` |
| `quota` | `quotaEntry?.snapshot` | `quotaEntry == null` 时保留原 `quota` |
| `lastError` | `busEntries` + `quotaEntry` + `legacyBusFailure` + 未迁移 `lastError` 中 `at` 最新者 | 同左 |
| `offHoursUntil` | 固定清空为 `null`（自动切屏已退役） | 保留原 `offHoursUntil` |
| `lastAutoSwitch` | 已完成历史 `autoWork == SlotWork.Completed` 的最大 `slotStart` | 保留原 `lastAutoSwitch` |

## 2. 核心运行链路

1. **进程启动**：`MiwidgetApplication.onCreate()` 初始化 `DebugLog(filesDir)`、清理遗留调度 `RerenderScheduler.cancelLegacy()` 并调用 `Experience.start()` 监听配置与状态流。
2. **数据读写与协调**：`ExperienceEngine` 汇总 `DataStoreTripConfigPersistence`、`QuotaSettings`、`QuotaDisplaySettings` 与 `StateStore`，通过 `RequestCoordinator` 接纳来自弹窗/定时器的刷新请求，调用 `:core` 客户端并将结果写回 `StateStore`，再按退避/新鲜度计划更新 `TimepointScheduler`（联网）与 `RerenderScheduler`（重绘）及小组件 `Widgets.signal()`。
3. **小组件展示与交互**：
   - `1×1` (`MiWidget1x1`) 与 `2×1` (`MiWidget2x1`) 均从 `Experience.inputs(context)` 订阅投影；两者的公交入口按钮均传递 `OpenIntent.OpenOnly` 打开 `DetailActivity` 展示缓存，不主动触发自动拉取，由用户在弹窗内手动刷新。
4. **公交前台关注**：用户可在公交详情弹窗内开启/停止单行程关注，由 `BusTrackingService` 启动前台通知并驱动 `BusTrackingEngine` 按周期轮询 Chelaile，当车次进入预设预计到站分钟区间（`[minMinutes, maxMinutes]`）或连续失败时分别通过「公交到站提醒」（默认长短长震动）和「公交查询失败」渠道发出通知。弹窗车次行另提供行铃铛（**按车关注**，最多 3 辆，见 [DECISIONS.md](DECISIONS.md) ADR-10）：只查询标记车所在线路（标记车须在当前行程线路上，否则拒绝标记），任一标记车分钟数 `≤ maxMinutes` 即响铃并结束；标记车全部过站 / 失联时静默结束并补一条静默通知（id `2004`）。常驻通知与弹窗关注栏的文案按变化频率分层呈现（实时状态 > 身份与新鲜度 > 参数）：折叠态只放身份与各车位置（过站 / 暂未查到 / 查询失败），参数行只在通知展开态出现，查询时刻交给系统时间戳（`setWhen(polledAt)`）与关注栏的「HH:mm 更新」。关注栏左侧显示身份与车况，右侧显示更新时间及参数，空间不足时改为上下排列；按车期间被标记的行置顶，点行程铃铛把会话升级为整行程（见 ADR-10「呈现分层」）。

## 3. 安全与构建配置

- **敏感配置**：`local.properties` 保存 `sdk.dir` 与 `miwidget.chelaileSalt` / `miwidget.chelaileSaltKey`（编译期注入 `BuildConfig`），模板见 [local.properties.example](local.properties.example)。gpt-relay observer token 由用户在 App 内录入，存于本地 DataStore，**仓库与日志均不得包含明文凭据**。
- **质量闸门**：执行 `bash scripts/check.sh`，串联 Secrets/依赖卫生校验（含 `:app` 0 跨包循环）、`:core:verifyPureJvm`、`:core:test`、`:app:testDebugUnitTest`、`:app:lintDebug`（SARIF 基线比对 [scripts/lint-baseline.json](scripts/lint-baseline.json)）、`:app:assembleDebug` 与 APK 产物检查。另提供按需非门禁变异测试试点任务：`./gradlew :core:pitest`（报告输出至 `core/build/reports/pitest/`）。
