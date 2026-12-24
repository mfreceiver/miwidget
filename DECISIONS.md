# miwidget 架构与业务决策记录（ADR）

> 记录已拍板的业务边界与技术取舍，避免后续会话或重构重复推翻既定事实。

## ADR-01：个人侧载路线与 Glance AppWidget

- **决策**：采用原生 Android `AppWidget` + Jetpack Glance，仅个人侧载分发，不上架应用商店，不接入小米官方企业 Widget 体系。
- **状态**：已落地并长期有效。

## ADR-02：明确仅支持广州公交（CITY_ID = "040"）

- **决策**：`BusConfig.CITY_ID` 固定为 `"040"`（广州），**不做**多城市选择或城市配置能力。
- **状态**：已拍板并清理遗留非广州痕迹（见 `8dbf3c6`）。

## ADR-03：彻底移除天气功能残留

- **决策**：应用范围收敛为「公交到站 + 订阅额度 + 到站关注」，**不保留**天气查询、天气状态或相关死代码。
- **状态**：已拍板并清理完毕（见 `8dbf3c6`）。

## ADR-04：保留系统备份能力

- **决策**：`AndroidManifest.xml` 保留默认系统备份行为（未关闭 `allowBackup`），便于用户换机恢复本地 DataStore 配置；同时继续保留 `TripTransfer` 单条导出/导入机制作为人工兜底。
- **状态**：已拍板。

## ADR-05：随缘非精确闹钟调度与 Glance WorkManager 保留

- **决策**：
  - 业务层联网闹钟（`TimepointScheduler`）与重绘闹钟（`RerenderScheduler`）仅使用 `AlarmManager` 非精确闹钟，不申请 `SCHEDULE_EXACT_ALARM`。
  - `androidx.work:work-runtime-ktx` 保留在 `:app` 依赖中（`app/build.gradle.kts`），仅用于维护 Glance widget session 及其既有数据库兼容，业务定时任务不得新建 Worker。
- **状态**：已落地。

## ADR-06：下线 2×2 小组件与时窗自动切换（0.12.0+）

- **决策**：移除 `2×2` 方块小组件及相关文案/设计路径；保留 `1×1`（公交按钮）与 `2×1`（左公交 + 右 2 条额度）。`TripConfig` 中的 `hour` / `minute` 仅作列表标注与排序依据，`autoFetch` / `autoSwitch` / `windowMin` 等旧字段由 `TripConfigCodec`（`ignoreUnknownKeys = true`）读取时静默忽略，到站监控由 `BusTrackingService` 前台服务承担。
- **状态**：已落地。

## ADR-07：配置防覆盖保护与额度 `upstreams` 解析策略

- **决策与当前现状（按存储区分）**：
  - `DataStoreTripConfigPersistence`（`ConfigRepository`）：遇到整串畸形 JSON 时抛出 `ConfigFormatException` 并拒绝写回默认值覆盖，同时将上一次有效 JSON 备份在 `trips_backup` 键。
  - `QuotaSettings`：
    - **读取**：`readVersioned` 在 `UrlKey` 或 `TokenKey` 缺失/空白时返回 `EndpointRead.Missing`，底层 `IOException` 返回 `EndpointRead.ReadFailed`（不覆盖已存储凭据）；`changes` 映射 DataStore `data` 流并向上传递 `IOException`，由生产订阅端（`Experience` 通过 `retryReads()`）重试。
    - **写入**：`saveBoth(context, url, token)` 先通过 `QuotaEndpoint.normalizeUrl` / `normalizeToken` 校验规范化（非法输入直接抛出 `QuotaConfigException`，不触碰 DataStore），实际落盘保留 `url.trim()` / `token.trim()`；`clear(context)` 传入 `null` 跳过校验，直接移除键值并递增 `RevisionKey`。两者均返回 `WriteResult(actual, status)`，成功状态为 `WriteStatus.Applied`，遇 `IOException` 按是否已完成落盘区分 `WriteStatus.NotWritten`（尚未写盘）与 `WriteStatus.ReconcilePending`（凭据已保存或清空，仅后续状态对账待完成；若回读亦失败则 `actual` 为 `ReadFailed`）。
  - `BusTrackingSettings`：使用独立整型/长整型偏好键（`min_minutes`、`max_minutes`、`interval_minutes`、`prefs_version`），读失败时仅在内存回落默认值、不写回覆盖。
  - `QuotaDisplaySettings`（已落地防覆盖保护）：经 `:core` 共享 `StrictJson` 严格 RFC 8259 词法校验后解码，合法数组/对象内仍对有效 JSON 的非字符串成员局部容错；若 `KEY_ORDER`/`KEY_DISABLED`/`KEY_ALIASES` 存储损坏 JSON、未加引号裸字面量（如 `["a",broken]`）或顶层容器类型错误（如数组键存 `{}`、对象键存 `[]`），`decodeConfig` 抛出 `ConfigFormatException`，`readConfigOrNull` 返回 `null` 保留上次发布配置，`configFlow` 对 `IOException` 与 `ConfigFormatException` 均按指数退避重订阅（避免应用启动/后台收集未捕获崩溃），`edit` / `setOrder` 中止写盘事务且绝不覆盖原值。
  - **阶段三严格校验行为（已落地）**：当 gpt-relay 响应缺失、非对象或非空但全畸形 `upstreams`（0 有效项）时抛出 `QuotaSchemaException(invalidUpstreams = true)`，`:app` 保留上次有效额度快照并上报 `API_CODE`；仅明确返回 `"upstreams": {}` 或合法空窗口节点时映射为空快照。
- **状态**：行程、`QuotaDisplaySettings` 与 `upstreams` 严格保护已全部落地。

## ADR-08：公交关注边界与 `ResourceState.mirror()` 策略

- **决策（已拍板）**：
  - 调小关注阈值范围取消了原本已命中的路线提醒后，该路线仍视为已成功刷新并清除错误状态，服务按下一轮间隔继续或等待下次命中。
  - 从 0.14.2 起，到站提醒使用独立渠道，首次创建时继承旧共享渠道的重要性（含关闭）、铃声与震动开关。开启震动时默认长短长，后续遵循系统设置。原渠道保留给连续查询失败，常驻渠道保持静默。
  - 在途轮询投递提醒时遇到系统通知权限被收回或对应通知渠道已关闭时，主动停止跟踪服务并在详情弹窗内说明原因、提供跳转系统设置的入口（禁止绕过系统权限）；权限正常仅临时投递失败时保留会话按原间隔重试。
  - `ResourceState.mirror()` 与 legacy `UiState` 降级镜像逻辑保留（覆盖 `screen`、`loading`/`loadingSince`、`bus`、`quota`、`lastError`、`offHoursUntil`、`lastAutoSwitch` 八个顶层兼容字段，清单见 [ARCHITECTURE.md](ARCHITECTURE.md)），并已通过单测固化全部字段行为。
- **状态**：已落地。

## ADR-09：工程质量门禁

- **决策**：`:core` 与 `:app` 开启 Kotlin `allWarningsAsErrors`，所有本地验证统一通过 `bash scripts/check.sh` 执行（含 `:app` 零跨包循环阻断校验），新增 lint 告警直接阻断，已修复的确定性告警必须同步更新 [scripts/lint-baseline.json](scripts/lint-baseline.json)（阶段四已清理 16 项确定性告警，基线降至 27 项）；`:core:pitest` 仅作非门禁按需变异测试试点，不进日常阻断门禁。
- **门禁职责边界**：`check.sh` 定位为防误提交凭据、构建产物与模块依赖越界（含包级 DAG 无环校验）的轻量本地门禁（UTF-8 工作树与暂存区文本/symlink/Properties 解析 + `:core` 纯 JVM 编译与归档类路径检查 + 源码词法层边界检查）；不做普通二进制资源反演/隐写检测，也不做跨反射/字符串拼接的完整编译器类型求解，且不扫描 Git 历史对象或已 `.gitignore` 的本地文件。
- **状态**：已落地。

## ADR-10：公交「按车关注」与上游过站判定

- **决策（已拍板）**：
  - **两种关注粒度**：点行程铃铛 = 整行程关注（行为不变）；在弹窗车次行点行铃铛标记 1–3 辆车 = 按车关注，只查询这些车所在的线路。任一标记车分钟数 `≤ maxMinutes` 即响铃一次并结束关注（与整行程「命中即结束」一致），其余标记作废。按车会话不看下限：已在区间内（`≤ max`）、已到站、已过期的车其行铃铛直接置灰不可标记，所以只有「列表刷新与点击之间的竞态」才会让区间内的车被标记，此时首轮即响铃并结束，不弹二次确认。
  - **车辆身份**：以上游 `buses[].busId`（32 位 hex）为唯一车辆标识，经 `BusEta` → `WaitEntry` → `BusRow` 透传；不写入 `TripConfig`（行程配置解码保持脆弱即拒收，不新增字段）。
  - **过站判定**：`order`（车辆即将到达的下一站序）`> targetOrder` 且 `distanceToWaitStn == -1` 即视为已驶过候车站，由 `:core` 映射进 `LineRealtime.passedBuses`，**不进入** `etas`（`etas` 仍只含 `travelTime ≥ 0` 的车，旧调用方语义不变；两张表互斥）。`distanceToWaitStn` 为其它取值（含非 `-1` 的负值）、`order` 或 `targetOrder` 缺失时不判过站。站数 = `targetOrder - order`（`order`、`targetOrder` 均须 `> 0`，否则为 null）；摘要与到站通知里站数 `> 0` 写「还有N站」，`0` 不写站数。`busId` / `order` / `distanceToWaitStn` 三个字段按 `JsonElement` 容错提取：上游类型不符时只让该字段缺失，不让整条线路查询失败（改动前这些字段被 `ignoreUnknownKeys` 忽略）。
  - **降级策略**：已过站或连续 2 轮查不到（失联）的标记车不响铃，只在关注栏标注；全部标记车都如此时关注静默结束，并补发一条**静默**通知说明原因。已进入目标区间（`< min` 到 `= max`）的车其行铃铛直接置灰（不可标记），文案区分「已在目标区间内」与「已低于提醒下限」。标记车所在线路查询失败时该车摘要写「查询失败」，不拿上一轮的位置冒充本轮结果。
  - **静默收尾通知的投递时机**：这条静默通知在会话**结束之前**由会话协程直接等待投递，而不是在会话结束之后由服务层补发——结束后的副作用会与前台服务的自毁清理赛跑（停服信号一发，主线程就可能销毁服务实例并取消在途协程）。等待上限 2 秒：超过 2 秒仍未开始投递则放弃，投递抛错同样照常结束会话；投递是通知执行器上的阻塞调用，执行器卡住时结束会随之推迟，不保证 2 秒内返回。投递走本进程唯一的单线程通知执行器，与常驻通知的投递 / 撤除严格串行；投递前在执行器线程校验「本服务实例仍是当前实例、期间没有被更新的关注会话取代」。每条实际投出的会话通知（2001 / 2004）都记下所属会话：同一场会话内迟到的常驻通知不动静默收尾通知；换到新会话时，新会话的首条常驻通知**实际投出之后**才撤除它（不留两者都不在的空档）。
  - **失配防线**：标记车必须落在行程的一条线路上（带 `lineIndex` 时该下标的线路名须一致，否则按线路名取第一条同名线路）。不在行程线路上的标记车在入口即被拒绝（服务记 `Rejected`，会话不变）；即使漏进会话，也按「查不到」计轮，两轮后静默结束，不会零请求空转到 30 分钟上限。取消已标记的车（含取消最后一辆即停止关注）不经过通知权限门控，与行程铃铛的「停止」一致。
  - **指令串行化**：标记的增 / 删以单条指令经前台服务串行下发，每次操作立即重查一轮并把 30 分钟上限从最后一次操作重新起算；行程被改或被删仍按现有规则停止。
  - **呈现分层（2026-12-16 拍板）**：关注中的文案按变化频率分三层——实时状态（每轮轮询都变）> 身份与新鲜度（开始 / 每轮变）> 参数（用户设置才变），高频的放显眼处、低频的收起来。
    - 常驻通知折叠态只放前两层：按车 N=1 且已有本轮结果时标题直接上车况（含「X路 查询失败」/「X路 暂未查到」这类失败状态，正文仍放身份）；其余标题放身份（按车「标记 N 辆 · 行程」/ 整行程「关注整个行程 · 行程」）、正文放各车位置（没有车况时回落身份，不出现空正文；首轮尚未回来才写「查询中…」）。参数行（按车「N 分内提醒 · 每 X 分查询」/ 整行程「N–M 分提醒 · 每 X 分查询」）只在展开态 `BigTextStyle.bigText` 出现。查询时刻不写进正文，改用 `setWhen(polledAt).setShowWhen(true)` 让系统时间戳取 `polledAt`（整行程每轮完成后推进、含失败轮；按车只在非全线失败的轮次推进，与关注栏「HH:mm 更新」同步）；尚无有效轮询（首轮未回来 / 按车会话首轮起就全线失败）时 `setShowWhen(false)` 不显示时间戳——否则每次重建都换成「现在」，看起来像刚查过。异常态标题「关注异常 · 行程」、正文「连续 N 次查询失败…」且不带参数行。
    - 弹窗关注栏左侧放身份和实时状态，右侧紧凑显示更新时间、提醒范围与查询频率，窄屏或大字号时参数移到下方。整栏含铃铛打开关注设置，移除重复齿轮。异常态不显示「更新」时刻，权限中止时显示原因与独立的恢复通知按钮、不显示参数；行程区与车次区按 `weight` 分正文里剩下的高度（行程区 0.45 / 车次区 0.55，无关注栏时 0.55 / 0.45），剩余高度由布局在同一次测量里算出「正文上限 − 关注栏实际高度 − 间距 − 状态行」，所以关注栏换行、权限中止、放大字号都不需要额外测量，也没有「先按关注栏高度为 0 量一帧」的跳动。窗口高度 < 700dp（横屏、分屏）或字号 ≥ 1.3 倍时切到**紧凑正文**：关注栏、行程区、车次区合成一个纵向滚动区（各自不再滚动），底部状态行留在滚动区外固定可见 —— 只按窗口配置判断，不看测量结果，因此极矮正文下也不会出现零高度、无法滚动到达的区域，首帧同样不依赖下一帧回填。正常空间下两者按份额一起压缩，状态行仍可见。时间说「更新」（关注数据面 `polledAt`），底部状态行仍说「查询」（弹窗数据面），两面独立不合并。
    - 车次表把被标记的行置顶（稳定分区，只看当前行程的按车会话；非按车 / 未关注原样返回），置顶行行首一侧（跟随布局方向）画 3dp 主色圆角竖条，竖条画在线路列自己让出的内边距里，剩余 / 到达 / 铃铛列宽度不变。
  - **按车期间的行程铃铛 = 升级**：行程 chip 的铃铛只在整行程关注中显示实心；按车关注中（本行程或别的行程）保持空心、不加角标。按车期间点本行程的行程铃铛不是停止，而是把会话**升级**为整行程（`ACTION_START` 直接替换，不停服；通知权限门控与「开始关注」一致，`BusTrackingEngine.toggle` 对按车会话不再走停止分支），只有整行程关注中再点才是停止；停止按车关注仍 = 取消最后一辆标记。无障碍文案相应分三种动作：停止关注 / 改为关注整个 / 关注，按车中的状态描述为「已标记 N 辆车」。
  - **兼容边界**：`BusRow` 新增字段均带默认值（`encodeDefaults = false`），旧版 `UiState` JSON 可直接解码；常驻通知的系统时间戳与关注栏的「HH:mm 更新」取独立字段 `polledAt`（本轮起查的墙钟时刻），**不改变** `lastCheckedAt` 的既有语义。
- **状态**：已落地。
