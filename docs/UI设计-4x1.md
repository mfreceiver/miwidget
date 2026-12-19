# miwidget 4×1 单行 Glance 小组件 UI 设计

> 适用：Jetpack Glance 1.1.1，minSdk 34（HyperOS 个人设备）。本文归档已移除的 4×1 组件设计。下文「4x2 §N」为当时设计稿的历史编号。当前版式与行为见 [2×2 设计](UI设计-2x2.md) 和 [体验重构决策](体验重构-问题清单与决策.md)。
> 设计：UI 设计席位（2026-11-07），依据用户确认方案；只产出文档，不改代码。

---

## 0. 概述与硬性约束

### 0.1 一句话

4×1 是一条全宽、约 64dp 高的横条，**左右两块常驻"背景板"**：左半 = 公交（下一班摘要），右半 = 额度（3 行压成 1 行：色点 + 百分比）。点左半 = 拉公交，点右半 = 拉额度；加载只在被点的半区内显示，另一半照常显示；**没有模式切换**。

### 0.2 硬性约束（用户明确要求）

> **4×1 与 4×2 零功能差异，只有前端呈现差异。**

1. **必须复用同一套**：`UiState` / `StateStore`（全局单份 DataStore `miwidget_ui_state`）/ `ClickPolicy.decide` / `IconClick` / `Fetcher` / `RerenderReceiver` + `RerenderScheduler` / `TimepointScheduler` / `BootReceiver` / `Mode.kt`（`effectiveMode`、`isFresh`、`activeLoading`、`effectiveError`、`busViewSlot`）/ `Schedule`（`UiSchedule`）/ `Freshness` / `BusConfig` / `Mappers`。
2. **4×1 只允许新增**：Glance Composable 布局、独立的 `GlanceAppWidget` + `GlanceAppWidgetReceiver`（含 provider XML、previewLayout、`targetCellHeight=1`）、4×1 专用尺寸档（`StripDims`：`SLIM` / `TINY` / `TINY_WIDE`）与纯展示用的文本压缩函数。
3. **明确禁止**：第二套状态机、第二份持久化状态（包括按 glanceId 分存）、第二套点击策略（4×1 自带的 `decide` 变体、在渲染层烘焙"该拉什么"的分支）、第二套拉取 / 排程逻辑（4×1 自己的 Fetcher、Worker、闹钟）。
4. **语义不够用时**：扩展点加在**共享代码**里（`ClickPolicy` / `IconClick` / `ViewState` / `Widgets` / `Rerender`），4×2 与 4×1 走同一条路径；本文 §4 列出全部扩展点（必须：E1 `ClickSource`、E2 `derivePane`、E3 `Widgets.updateAll`、E5 额度刷新 bug 修复；可选：E4），每一处都说明为什么 4×2 行为不变（或同等改变）。其中 E5 同时修复 4×2 现有实现相对 4x2 §8.5 的 bug。
5. 复用清单 vs 新增清单见 §5，评审时逐条对照。

### 0.3 结论速览

| 决策 | 结论 | 理由 |
|---|---|---|
| 布局 | 根底板（95% 不透明，同 4x2）内左右两块等宽背景板，板间 4dp，根内边距 4dp | 热区最大化：可点面积 ≈ 整个 widget 减 12dp 缝；根仍有实底板，满足小米"根布局不能全透明"（4x2 §5.1） |
| 有无模式 | **无模式**：两半永远各显各的，不读 `screen` 决定显示什么 | 用户方案；`screen` 仍由共享点击路径照常写入（供 4×2 和额度常驻刷新使用），4×1 渲染只是不看它 |
| 点击语义 | 两块板都挂**同一个** `IconClick`，参数多带 `source=PANE`；`ClickPolicy.decide` 新增 `ClickSource.PANE` 分支 = "目标永远在屏 → 刷新" | 4×2 的"点别的模式 = 切换（快照新鲜时不拉）"在常驻布局下会表现为"点了没反应"，必须在共享策略里显式表达（§4.2） |
| 时段外左半 | 显示**下一时段的绝对时刻**（`上班 07:20`，跨天带星期），副行「点按立即查询」；点击 = `FetchPeriod(下一时段)` | 倒计时在 RemoteViews 下会过期（静态快照，需每分钟重渲染才准）；绝对时刻永不过期。点击走 4x2 已有的 `FetchPeriod` 管线（§3.4、§4.2） |
| 加载显示 | 被点半区：左侧小图标换转圈 + 旧内容灰显（或"查询中…"）；另一半区：内容**原样不灰、不清**，仅暂时不可点（≤20s） | 全局只有一个 `loading` 字段，`decide` 在加载中一律 `Ignore`（4x2 §6.5 c），4×1 不另开并行加载（否则就是第二套状态机） |
| 字号 | 主数字 12sp Bold；行内文字 11sp；副行 10sp；均经共享 `fs()` 夹紧 | 64dp 高只放得下"主行 + 副行"两行（§1.3） |
| 额度一行 | 3 个 `●NN%`：色点 = 服务商身份色（GLM 紫 / gpt-mfr 青绿 / Claude 陶土），百分比文字沿用 4x2 §5.3 阈值着色 | 色点给身份、文字颜色给状态，两套信息不打架；阈值规则 `quotaTone()` 原样复用 |

---

## 1. 尺寸与系统 cell 换算

### 1.1 实际尺寸（估算，以真机实测为准）

| 桌面网格 | 4×1 宽 | 4×1 高 | 说明 |
|---|---|---|---|
| HyperOS 4×6（默认） | ≈330–370dp | ≈60–80dp | 与 4x2 同宽；单行 cell 高 ≈ 4x2 高（150–190dp）的一半减格间距 |
| HyperOS 5×6 | ≈280–310dp | ≈56–72dp | 宽度落 `TINY`，高度仍够两行 |
| 负一屏 / 带搜索框 / 部分 MIUI 旧桌面 | 同上 | **可能被压到 ≈40–52dp** | MIUI 对 1 行高 widget 常按 `70n−30 = 40dp` 下限给尺寸，且 options 回报值可能比实际小 8–16dp（与 4x2 §1-1 同类偏差）→ 设 `SLIM` 兜底档，只留主行 |

工作假设：**主力 ≈ 全宽 × 64dp**，设计最小舒适高 52dp，低于 52dp 自动退化为单行（`SLIM`）。

### 1.2 Responsive 尺寸档

4×1 用独立的 `SizeMode.Responsive`，不与 4×2 的 COMPACT/NORMAL/WIDE/TALL 混用：

```kotlin
object StripSizes {
    val SLIM      = DpSize(250.dp, 40.dp)   // 低于 52dp：只显示主行
    val TINY      = DpSize(250.dp, 52.dp)   // 窄（5×6 网格或 <320dp）：主行 + 副行，窄预算
    val TINY_WIDE = DpSize(320.dp, 52.dp)   // 主力：主行 + 副行，宽预算
    val sizeMode  = SizeMode.Responsive(setOf(SLIM, TINY, TINY_WIDE))
}
fun stripDimsFor(size: DpSize): StripDims = when {
    size.height < TINY.height -> StripDims.SLIM
    size.width >= TINY_WIDE.width -> StripDims.TINY_WIDE
    else -> StripDims.TINY
}
```

与 4x2 §2.2 相同，`LocalSize.current` 拿到的是**档位尺寸**，所有预算按档位下限算。

### 1.3 StripDims（4×1 专用尺寸档，新增）

| 字段 | SLIM | TINY | TINY_WIDE | 说明 |
|---|---|---|---|---|
| 根内边距 `padding` | 3dp | 4dp | 4dp | 越小热区越大；圆角处不可点的边角可忽略 |
| 板间距 `paneGap` | 4dp | 4dp | 4dp | 视觉上分出两块，防误触 |
| 板内边距 `panePadH / panePadV` | 8 / 2dp | 8 / 4dp | 10 / 4dp | |
| 板内图标 `glyph` | 14dp | 14dp | 16dp | 公交 `ic_bus` / 额度 `ic_quota`（复用 4x2 资源），加载时换转圈 |
| 图标与文字间距 `glyphGap` | 4dp | 6dp | 6dp | |
| 显示副行 `twoLines` | ✘ | ✔ | ✔ | |
| 主行字号 `fsMain` | 12sp Bold | 12sp Bold | 12sp Bold | 候车分钟、额度百分比 |
| 主行文字 `fsLine` | 11sp | 11sp | 11sp | 线路名、无车短语、下一时段 |
| 副行 `fsAux` | — | 10sp | 10sp | 查询时间、失败提示、"点按…" |
| 额度显示 `%` 号 `pctSign` | ✘ | ✘ | ✔ | 窄档去掉 `%` 才放得下 3 项（§3.3） |
| 主行预算 `mainBudget`（`Fmt.width` 单位） | 6 | 6 | 8 | |
| 副行预算 `auxBudget` | — | 7 | 10 | |

所有字号字段是 sp 基数，渲染时经**共享的** `fs()`（4x2 §2.3，fontScale 夹紧 1.15×）。

**半区可用文字宽**（按档位下限）：`(W − 2·padding − paneGap)/2 − 2·panePadH − glyph − glyphGap`
- TINY（W=250）：(250−12)/2 − 16 − 14 − 6 ≈ **83dp**
- TINY_WIDE（W=320）：(320−12)/2 − 20 − 16 − 6 ≈ **112dp**（真机 340dp 时 ≈122dp）

预算换算：12sp Bold 在 fontScale 1.15 下 1 个 CJK 单位 ≈ 13.8dp → TINY ≈ 6 单位、TINY_WIDE ≈ 8 单位；10sp ≈ 11.5dp/单位 → 7 / 10 单位。

**高度核算**（MiSans 行高 ≈1.35×，4x2 §2.3）：主行 12sp ≈ 16dp + 副行 10sp ≈ 14dp + 行距 2dp = **32dp**；TINY 可用高 = 52 − 2·4 − 2·4 = **36dp**，放得下；64dp 真机余 ~28dp，由垂直居中吸收。SLIM 可用高 40 − 6 − 4 = 30dp，只放主行（16dp）。

---

## 2. 布局树与背景板视觉规格

### 2.1 布局树

```
MiWidget4x1.provideGlance(context, id)
└─ provideContent
   └─ CompositionLocalProvider(LocalStripDims provides stripDimsFor(LocalSize.current))
      └─ StripRoot  Box                                                        ① 
         modifier: fillMaxSize · appWidgetBackground() · background(Palette.bg)
                   · cornerRadius(android.R.dimen.system_app_widget_background_radius)
                   · padding(d.padding)
         └─ Row  fillMaxSize · verticalAlignment = CenterVertically            ②
            ├─ Pane(BUS)    Box  defaultWeight · fillMaxHeight                 ③
            │    · cornerRadius(android.R.dimen.system_app_widget_inner_radius)
            │    · background(plate(look)) · clickable(IconClick(BUS, source=PANE))?
            │    contentAlignment = CenterStart
            │  └─ Row  fillMaxWidth · padding(h, v) · CenterVertically          ④
            │     ├─ Glyph   Image(ic_bus, tint) | CircularProgressIndicator   size(d.glyph)
            │     ├─ Spacer  width(d.glyphGap)
            │     └─ Column  defaultWeight                                     ⑤
            │        ├─ MainLine  Row CenterVertically                         ⑥ → Text/Box ⑦
            │        └─ [AuxLine] Text maxLines 1                              （twoLines 档）
            ├─ Spacer width(d.paneGap)
            └─ Pane(QUOTA)  同上（Glyph = ic_quota；MainLine = 3 个 ●NN%）
```

- **嵌套 7 层**（①–⑦），低于 4x2 §3 的 8 层上限；任何 Box/Row/Column 子节点 ≤ 8（额度主行：3 点 + 3 文本 + 2 Spacer = 8），满足 4x2 §9-3 的 10 子节点限制。
- 两块板**等宽**（都 `defaultWeight`），不随内容伸缩：左右热区稳定，肌肉记忆可靠。
- 颜色全部来自 `Palette`（4x2 §5.1）与本节新增的 4 个 token，均为 `ColorProvider(day, night)`。

### 2.2 背景板（Pane）视觉规格

| 属性 | 规格 | 备注 |
|---|---|---|
| 根底板 | `Palette.bg`（95%，同 4x2） | 不透明根底板保证壁纸无关的对比度 |
| 板圆角 | `android.R.dimen.system_app_widget_inner_radius`（API 31+ 系统值，HyperOS 约 12–16dp） | 与根圆角近似同心；若真机明显不同心，改固定 `14.dp`（§8 待定） |
| 热区 | **整块板**（Box 本身 clickable），子节点不挂 clickable | 同 4x2 §6.4 坑 3：clickable 挂整格，不挂在图标或文字上 |
| 按下反馈 | 系统水波纹（API 31+ clickable 自带），被板圆角裁剪 | 不做自定义按下态 |

**板的视觉态 `PaneLook`**（由 `iconLook` 同源推导，见 §4.3）：

| PaneLook | 何时 | 板底色 token | 图标 | 可点 |
|---|---|---|---|---|
| `Idle` | 常态 | `paneBg` | 图标，tint `textSec` | ✔ |
| `Busy`（亮态） | 本半区正在加载 | `paneBgOn` | `CircularProgressIndicator`，color `btnTextOn` | ✘ |
| `Blocked` | 另一半区正在加载 | `paneBg`（不变） | 图标，tint `textSec`（不变） | ✘（≤20s 自愈） |

- **4×1 没有"选中模式"的亮态**；唯一亮态 = 加载中（`Busy`），让"刚点的那块正在干活"一眼可辨。
- `Blocked` 刻意与 `Idle` 同形：用户要求"不清另一侧"，所以另一半的内容和板都不变灰，只是暂时去掉 clickable（共享 `decide` 在加载中本就 `Ignore`，见 4x2 §6.5 c）。

**新增调色板 token**（加进共享 `ui/Palette.kt`，纯增量，4×2 不引用）：

| Token | 浅色 day | 深色 night | 用途 |
|---|---|---|---|
| `paneBg` | `#0F000000`（黑 6%） | `#14FFFFFF`（白 8%） | 背景板常态：在 95% 根底板上叠一层浅色，分出两块热区 |
| `paneBgOn` | `#261A73E8`（蓝 15%） | `#338AB4F8`（浅蓝 20%） | 背景板加载亮态（与 4x2 `btnBgOn` 同色相，叠在底板上更轻） |
| `dotGlm` | `#FF7E57C2` | `#FFB39DDB` | GLM 身份色点（紫） |
| `dotGpt` | `#FF0F9D8A` | `#FF4DD0B8` | gpt-mfr 身份色点（青绿） |
| `dotClaude` | `#FFC96442` | `#FFE6957A` | Claude 身份色点（陶土） |

- 身份色刻意避开 4x2 语义色的色相：red `#D93025`、amber `#B45309`、blue `#1A73E8`。陶土色与 amber 有一定相近，但它只出现在 6dp 圆点上，状态信息由百分比文字承担；若真机看着像"警告"，改 `#8E6E5A`（暖灰褐）——列入 §8 待定。
- 半透明 token 在 Glance 1.1 里直接写进 `Color(0x…)` 的 alpha 通道即可，`background(ColorProvider)` 原生支持；**不要**用 Bitmap 合成半透明（4x2 §6.4 坑 2）。

### 2.3 ASCII 线框（TINY_WIDE，约 340×64dp）

图例：`[车]`/`[◎]` = 板内小图标；`[…]` = 转圈；`·` 区 = `paneBg` 板；`▓` 区 = `paneBgOn` 亮态；`●紫`/`●青`/`●陶` = 身份色点；`{红}{蓝}{橙}{灰}` = 文字色。

**常态（时段内，额度正常）**

```
┌──────────────────────────────────────────────────────────┐
│ ╭·························╮ ╭··························╮ │
│ │ [车] B8 2分{红}  183 9分 │ │ [◎] ●紫42% ●青78%{橙} ●陶91%{红} │
│ │      上班 · 07:20 查询{灰}│ │      09:05 更新{灰}        │ │
│ ╰·························╯ ╰··························╯ │
└──────────────────────────────────────────────────────────┘
```

**公交半区加载中（亮态），额度半区原样**

```
┌──────────────────────────────────────────────────────────┐
│ ╭▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓╮ ╭··························╮ │
│ │ [… ] B8 2分  183 9分{灰}  │ │ [◎] ●紫42% ●青78%{橙} ●陶91%{红} │
│ │      查询中…{灰}          │ │      09:05 更新{灰}        │ │
│ ╰▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓▓╯ ╰··························╯ │
└──────────────────────────────────────────────────────────┘
```

**时段外（无手动关注时段）**

```
┌──────────────────────────────────────────────────────────┐
│ ╭·························╮ ╭··························╮ │
│ │ [车] 周一 上班 07:20     │ │ [◎] ●紫12% ●青40% ●陶55%  │ │
│ │      点按立即查询{灰}    │ │      18:42 更新{灰}        │ │
│ ╰·························╯ ╰··························╯ │
└──────────────────────────────────────────────────────────┘
```

**TINY（250dp）：额度去 `%`，公交只放 1 班 + `+N`**

```
┌────────────────────────────────────────────┐
│ ╭··················╮ ╭···················╮ │
│ │ [车] B8 2分{红} +1│ │ [◎] ●42 ●78{橙} ●91{红}│
│ │      07:20 查询{灰}│ │      09:05 更新{灰} │ │
│ ╰··················╯ ╰···················╯ │
└────────────────────────────────────────────┘
```

**SLIM（<52dp）**：只保留主行，副行全部省略（加载提示仅靠转圈 + 灰显）。

---

## 3. 左右内容渲染规则

### 3.1 半区视图状态：共享推导 `derivePane`

每个半区的内容由**共享**纯函数 `ViewState.derivePane(s, t, now, zone): ViewState?` 给出（§4.4 扩展点 E2），这是当时设计中的按目标派生状态规则。现行实现见 [Projection.kt](../app/src/main/kotlin/com/mar/miwidget/data/Projection.kt)。

| `derivePane(s, t)` 结果 | 条件 | 4×1 半区画面 |
|---|---|---|
| `Loading(t, prev)` | `activeLoading(s) == t` | Busy 亮态；有 prev → prev 灰显 + 副行「查询中…」；无 prev → 主行「查询中…」{灰} |
| `Error(t, kind, at, prev)` | 有效错误属于 t 且晚于 t 的快照（4x2 `errorApplies`） | 有 prev → prev 灰显 + 副行 `查询失败（超时）· HH:mm`{橙}；无 prev → 主行 `kind.short`{红} + 副行「点按重试」 |
| `BusTable` / `BusAllEmpty` | t = BUS，`busViewSlot` 非空且有该时段快照 | §3.2 |
| `Quota(snap)` | t = QUOTA 且有快照 | §3.3 |
| `null` | 该目标无可显示内容 | BUS → §3.4 空闲态；QUOTA → 主行「暂无额度」{灰} + 副行「点按查询」 |

- **不读 `screen`、不看 `effectiveMode`**：这是"无模式"在代码上的唯一体现。`screen = OFF_HOURS`（例如从 4×2 点出来的 10 秒固定画面）对 4×1 完全不可见。
- 另一目标在加载时，本目标的 `derivePane` 照常返回内容（不灰显）→ 满足"不清另一侧"。
- 当时的单一加载提示规则在半区内同样成立：有 prev 时只在副行提示，无 prev 时只在主行提示。

### 3.2 公交半区压缩规则（`BusTable` / `BusAllEmpty`）

**主行**（`fsMain` 数字 + `fsLine` 线路名）：

1. 班次按 `travelTimeSec` 升序（与 4x2 一致，防御性再排一次）。
2. 每班一个条目 `线路 N分`：线路名取 `BusRow.line` 并**去掉末尾"路"**（`183路` → `183`，4×1 专属省宽规则）；候车 `Fmt.waitMinutes` + `Fmt.waitLabel`（0 → `进站`），颜色 **`waitTone()` 原样复用**（<3 红、>15 蓝，4x2 §5.2）；线路名 `textPri` 不着色。
3. 依次放入条目（条目间 6dp ≈ 0.5 单位），直到下一条目会超出 `mainBudget`；剩余 K 班折成尾标 `+K`（`textSec`，1.1 单位，预留）。至少放 1 班。
   - 例：TINY（6 单位）：`B8 2分`（3.2）+ `183 9分`（3.75）> 6 → `B8 2分 +1`；TINY_WIDE（8 单位）两班都放得下。
4. **全部无车**（`BusAllEmpty`）：主行 `20分钟内无车`（`textSec` 11sp；分钟数取 `period.windowMin`）。不列线路名——4×1 放不下，线路名在 4×2 里看。
5. **部分无车**：主行只列有车班次；无车线路不显示（宽度不够；与"主行只回答'下一班多久'"一致）。

**副行**（10sp，按优先级取第一条能放下的，超预算用 `Fmt.fit` 截断）：

| 优先级 | 条件 | 文案 | 颜色 |
|---|---|---|---|
| 1 | Loading 有 prev | `查询中…` | textSec |
| 2 | Error 有 prev | `查询失败（超时）· HH:mm`（`ErrorKind.short`；TINY 退化 `超时 · HH:mm`） | amber |
| 3 | 有失败线路 | `HH:mm 查询` + Text `· 1路失败`（amber，单独 Text） | sec + amber |
| 4 | 常态 | TINY_WIDE：`上班 · 07:20 查询`；TINY：`07:20 查询` | textSec |

- **不显示天气**（4×2 才有天气行），**不显示到站绝对时刻**——候车分钟会随时间过期，副行的查询时刻就是新鲜度依据（与 4x2 §8.5 "页脚查询时刻是新鲜度依据"同理）。
- 手动关注时段（`busFocus`，时段外点出来的结果）显示方式与时段内相同，副行的时段名即手动时段名（如 `下班 · 20:03 查询`），不额外标"手动"。

### 3.3 额度半区压缩规则（3 行压一行）

**主行**：固定 3 个条目，顺序 GLM → gpt-mfr → Claude（`QuotaProvider.entries`，同 4x2 §7.5），条目间 Spacer 6dp：

```
[● 6dp 身份色圆点][2dp][NN% 12sp Bold，quotaTone 着色]
```

| 行状态 | 条目文字 | 颜色 |
|---|---|---|
| 正常 | TINY_WIDE `42%`；TINY/SLIM `42`（去 `%`）；≥100 显示 `满` | **`quotaTone(used, elapsed)` 原样复用**（≥90 红 / ≥75 橙 / 超速橙） |
| 单行失败（超时 / 认证过期 / 失败） | `!` | red |
| 节点缺席（`ABSENT`）或无该行 | `–` | textSec |

- 不显示窗口标签（5h / 1W）、`/已过%`、重置时刻：4×1 只回答"还剩多少"，细节看 4×2。
- 色点用 `Box(size 6dp, cornerRadius 3dp, background(dotXxx))`；若 HyperOS 上小圆角不裁剪（显示成方块），退化为 Text `●`（9sp，同色），见 §7-8。
- 宽度核算：TINY 每条目 = 6 + 2 + 两位数 ≈ 15dp → 3×23 + 2×6 = 81dp ≤ 83dp ✔；TINY_WIDE 带 `%` ≈ 3×31 + 12 = 105dp ≤ 112dp ✔。

**副行**（10sp）：

| 优先级 | 条件 | 文案 | 颜色 |
|---|---|---|---|
| 1 | Loading 有 prev | `查询中…` | textSec |
| 2 | Error 有 prev | `查询失败（超时）· HH:mm`（TINY：`超时 · HH:mm`） | amber |
| 3 | 恰 1 行失败 | `Claude 认证过期`（`provider.label + error.phrase`，`Fmt.fit`） | amber |
| 4 | ≥2 行失败 | `2项失败`（`quotaFailures()` 原样复用） | amber |
| 5 | 常态 | `09:05 更新`（`queriedAt` 的 HH:mm；跨天 `MM-dd`） | textSec |

### 3.4 时段外的左半（OFF_HOURS 方案）

**问题**：4×2 时段外点公交会出 10 秒的"4 个乘车动作"固定画面（4x2 §7.7），4×1 一行放不下 4 个动作，而且 4×1 没有模式、不该有"临时画面"。

**方案：左半常驻显示"下一时段"，点一下就查它。**

| 条件（按序） | 主行 | 副行 | 点击 |
|---|---|---|---|
| 有手动关注时段快照（`busFocus` 且 `derivePane` 返回公交内容） | 按 §3.2 显示该手动时段结果 | `下班 · 20:03 查询` | 刷新该手动时段（4x2 已有 `busFocus → FetchPeriod` 分支） |
| 否则（`busViewSlot == null`，`derivePane(BUS) == null`） | `上班 07:20`；下一时段不在今天时前缀星期 `周一 上班 07:20`；TINY 超预算时去时段名 `周一 07:20` | `点按立即查询`{灰} | `FetchPeriod(UiSchedule.nextPeriod(now).period)`（§4.2 E1） |
| 时段内但没有快照（闹钟漏发等罕见情况） | `上班时段`（textPri 11sp） | `点按查询`{灰} | 正常 `Fetch(BUS)` |

- 下一时段由**共享** `UiSchedule.nextPeriod(now)` 纯计算（已跨午夜、跨周末），不持久化；星期用 `Fmt.weekday`，时刻用 `Fmt.hhmm`。
- **为什么不用倒计时**：RemoteViews 是静态快照（4x2 §4.3），`还有 2时15分` 若要准确就得每分钟重渲染（AlarmManager 唤醒 + 全量组合 3 档 × 2 种 widget），耗电且违背"只在事件点重渲染"；Glance 1.1 也没有 `Chronometer` 组件（只能走 `AndroidRemoteViews` 嵌原生布局，复杂度不值）。绝对时刻永不过期；过午夜后"周五 07:20"在周五当天看仍然正确，只是多了星期前缀。
- 画面何时变：时段开始时刻本就在 `nextRerenderAt` 候选里（共享 `data/Rerender.kt`），时点闹钟进入时段 → 强切公交 + 拉取 → 左半自然变成 Loading → 结果。**4×1 不需要新增任何排程。**

### 3.5 空态与错误态汇总

| 场景 | 左半（公交） | 右半（额度） |
|---|---|---|
| 刚添加、无任何数据、时段外 | §3.4 下一时段 | `暂无额度` / `点按查询` |
| 刚添加、无任何数据、时段内 | `上班时段` / `点按查询` | 同上 |
| 加载中、无 prev | 转圈 + `查询中…` | 不受影响 |
| 失败、无 prev | `超时`{红} / `点按重试` | 不受影响 |
| 失败、有 prev | prev 灰显 + `查询失败（超时）· HH:mm`{橙} | 不受影响 |
| 加载过期（>20s，进程被杀） | 共享 `effectiveError` 合成 `TIMEOUT`，按"失败"渲染、恢复可点 | 同 |

所有上屏文本经 `Fmt.safe`（禁 `::`），时间只出 `HH:mm`（4x2 §1-6）。

---

## 4. 点击语义：ClickPolicy 复用与最小扩展

### 4.1 现有语义为什么不够

现有 `decide(state, target, now, zone, periodOverride)`（`action/ClickPolicy.kt`）的 a/b 分支以"当前模式"为前提：

| 4×1 场景 | 现有 `decide` 结果 | 4×1 实际效果 | 问题 |
|---|---|---|---|
| 公交模式下点右半（额度快照 ≤30min） | `Show(QUOTA)` | 只写 `screen`，**不拉取**，右半画面毫无变化 | 用户点了"拉额度"却什么都没发生 |
| 时段内、额度模式下点左半（公交快照同时段且 ≤60s） | `Show(BUS)` | 同上，不拉取 | 同上 |
| 时段外点左半（无 `busFocus`） | `ShowOffHours(now+10s)` | 写 `screen=OFF_HOURS`，4×1 不显示固定画面 → **无反应** | 用户方案要求"时段外走 FetchPeriod" |

根因：4×2 的"切换"分支假设"点的目标此刻不在屏上"；4×1 两个目标永远都在屏上。这是**点击来源的属性**，不是 4×1 的私有逻辑，所以在共享策略里加一个维度描述它。

### 4.2 扩展点 E1（必须）：`ClickSource`

**共享代码改动**（`action/ClickPolicy.kt`，约 8 行）：

```kotlin
/** 点击来源（UI设计-4x1 §4.2）：决定"目标此刻是否在屏"。 */
enum class ClickSource {
    /** 4×2 侧栏图标：一次只显示一个模式，目标可能不在屏 → 切换/刷新两分支。 */
    RAIL,
    /** 常驻面板（4×1 左右半区）：目标永远在屏 → 一律视作"刷新"。 */
    PANE,
}

fun decide(
    state: UiState,
    target: Target,
    now: Long,
    zone: ZoneId = ZoneId.systemDefault(),
    periodOverride: Period? = null,
    source: ClickSource = ClickSource.RAIL,          // 新增，默认值保证 4×2 调用点零改动
): Decision {
    if (state.isLoading(now)) return Decision.Ignore                                 // c) 不变
    if (target == Target.BUS) {
        if (periodOverride != null) return Decision.FetchPeriod(periodOverride)     // 前置1 不变
        if (UiSchedule.periodAt(now, zone) == null) {
            state.busFocus?.let { return Decision.FetchPeriod(it.period) }          // 不变
            return when (source) {
                ClickSource.RAIL -> Decision.ShowOffHours(now + Freshness.OFF_HOURS_MS) // 不变
                ClickSource.PANE -> Decision.FetchPeriod(UiSchedule.nextPeriod(now, zone).period) // 新增
            }
        }
    }
    val onScreen = source == ClickSource.PANE || effectiveMode(state, now, zone) == target
    return when {
        onScreen -> Decision.Fetch(target)                                           // b) 刷新
        isFresh(state, target, now, zone) -> Decision.Show(target)                   // a) 切换
        else -> Decision.Fetch(target)
    }
}
```

- **4×2 行为不变**：`source` 默认 `RAIL`，所有既有分支与顺序原样；既有单测不改即应全绿。
- **4×1 得到的语义**：加载中 → 忽略；点左半时段内 → `Fetch(BUS)`；点左半时段外 → 有手动关注时段则刷新它，否则 `FetchPeriod(下一时段)`；点右半 → `Fetch(QUOTA)`。全部走 4×2 已有的 `Fetch` / `FetchPeriod` 落盘与 `Fetcher` 管线，**没有新的 Decision 类型**。
- **决策仍在点击时判定**（4x2 §6.5 "为什么判定放在点击时"）：下一时段是在回调里按点击时刻算的，不在渲染时烘焙进 PendingIntent，过期画面不会发出错误时段。

**参数传递**（共享 `ui/IconRail.kt` + `action/IconClick.kt`，约 6 行）：

```kotlin
// ui/IconRail.kt
val SourceKey: ActionParameters.Key<String> = ActionParameters.Key("source")
fun iconClickParams(target: Target, period: Period? = null, source: ClickSource = ClickSource.RAIL): ActionParameters
// 仅当 source != RAIL 时多放一个 SourceKey；4×2 生成的参数与现在逐字节相同

// action/IconClick.kt（onAction 开头）
val source = parameters[SourceKey]?.let { runCatching { ClickSource.valueOf(it) }.getOrNull() } ?: ClickSource.RAIL
... decide(s, target, now, zone, periodOverride, source)
```

`IconClick` 其余部分（`Fetch` / `FetchPeriod` 的状态写入、`Fetcher` 调用）**一行不改**。注意它会照常写 `screen = target` / `busFocus`：4×1 渲染不看 `screen`，但若 4×1 与 4×2 同时摆放，点 4×1 右半会让 4×2 也切到额度——这正是"单一状态、零功能差异"的应有表现（4x2 §13.6 单实例假设），不是缺陷。

### 4.3 扩展点 E1 的视觉配套：板的可点性同源

`PaneLook` 不另写判定，直接复用共享 `iconLook`：

```kotlin
fun paneLook(vs: ViewState?, t: Target, s: UiState, now: Long): PaneLook = when {
    activeLoading(s, now) == t -> PaneLook.Busy
    activeLoading(s, now) != null -> PaneLook.Blocked
    else -> PaneLook.Idle
}
```

即：可点 ⇔ `!s.isLoading(now)` ⇔ `decide` 不会返回 `Ignore`。渲染层与策略层用的是同一个 `activeLoading`（`data/Mode.kt`），保证"看起来能点"与"点了有效"一致。

### 4.4 扩展点 E2（必须）：`ViewState.derivePane`

放在共享 `ui/ViewState.kt`（因为要用该文件里 `private` 的 `contentFor` / `errorApplies`，4×1 不得复制这两段规则）：

```kotlin
/** 指定目标 [t] 的视图（无模式布局用，UI设计-4x1 §3.1）；无内容 → null。不读 screen。 */
fun derivePane(s: UiState, t: Target, now: Long, zone: ZoneId = ZoneId.systemDefault()): ViewState? {
    if (activeLoading(s, now) == t) return ViewState.Loading(t, contentFor(s, t, now, zone))
    val content = contentFor(s, t, now, zone)
    val err = effectiveError(s, now)?.takeIf { errorApplies(it, s, t, now, zone) }
    return if (err != null) ViewState.Error(err.target, err.kind, err.at, content) else content
}
```

并把 4×2 的 `derive` 改写为调用它（行为等价，消除两份"内容 + 错误叠加"实现）：

```kotlin
fun derive(s, now, zone): ViewState {
    activeLoading(s, now)?.let { return derivePane(s, it, now, zone)!! }
    if (s.screen == OFF_HOURS && until 未过期) return OffHours(until)
    val mode = effectiveMode(s, now, zone) ?: return Empty
    return derivePane(s, mode, now, zone) ?: if (mode == QUOTA) Quota(null) else Empty
}
```

验收：`ViewState` 既有 JVM 单测不改即全绿（等价重构）；新增 `derivePane` 单测（§6.2）。

### 4.5 扩展点 E3（必须）：两种 widget 一起刷新

现状：`IconClick`、`Fetcher.fetchQuota`、`Fetcher.fetchBus`、`RerenderReceiver`、`BootReceiver` 共 5 处直接调 `MiWidget().updateAll(ctx)`——**只刷新 4×2 实例**，4×1 会永远停在旧画面。

共享改动：新增 `ui/Widgets.kt`

```kotlin
object Widgets {
    /** 全部 widget 种类一起刷新（4×2 + 4×1）；某种类没有实例时 updateAll 是空操作。 */
    suspend fun updateAll(context: Context) {
        MiWidget().updateAll(context)
        MiWidget4x1().updateAll(context)
    }

    /** 每次 provideGlance 前的共享副作用（原 MiWidget.provideGlance 内联代码搬出）。 */
    suspend fun prepareRender(context: Context): UiState {
        val state = StateStore.read(context)
        nextRerenderAt(state, System.currentTimeMillis())?.let { RerenderScheduler.schedule(context, it) }
        TimepointScheduler.scheduleNext(context)
        return state
    }
}
```

- 5 处 `MiWidget().updateAll(ctx)` 全部替换为 `Widgets.updateAll(ctx)`（机械替换）；`MiWidget.provideGlance` 与 `MiWidget4x1.provideGlance` 都调 `Widgets.prepareRender`。
- 两个 provideGlance 重复排同一个闹钟是幂等的（同 request code + `FLAG_UPDATE_CURRENT`，后排覆盖先排）。
- 依赖方向：`work → ui(Widgets)` 与现在 `work → ui(MiWidget)` 相同，不新增方向（4x2 §13.1）。

### 4.6 扩展点 E5（必须，已确认）：额度常驻刷新不看持久化 `screen`——同时修复 4×2 的实现 bug

> 编排者确认（2026-11-07）：这是共享代码相对 4x2 §8.5 的实现 bug，按共享修复处理，4×2 与 4×1 同时受益。

- **现状（bug）**：`data/Rerender.kt` 的 `quotaRefreshDue(s, now)` 首行 `if (s.screen != Screen.QUOTA) return false`，`nextRerenderAt` 的额度候选也包在 `if (s.screen == Screen.QUOTA)` 里。时段闹钟（`RerenderReceiver.autoSwitchAndFetch`）把 `screen` 持久化写成 `BUS`；时段结束后 `effectiveMode` 已回落 `QUOTA`、4×2 画面显示额度，但持久化 `screen` 仍是 `BUS` → **额度 30 分钟常驻刷新永不再触发**，直到用户手点额度图标。违背 4x2 §8.5"回落时若额度快照超 30 分钟，先显示旧额度，同时触发刷新"。4×1 右半常驻显示额度，问题更显眼。
- **修复（共享 `data/Rerender.kt`）**：

```kotlin
/** 额度常驻刷新条件：有额度快照且已过期（>30min）。不看持久化 screen（UI设计-4x1 §4.6 E5）。 */
fun quotaRefreshDue(s: UiState, now: Long): Boolean {
    val q = s.quota ?: return false
    return now - q.queriedAt > Freshness.QUOTA_FRESH_MS
}

// nextRerenderAt：额度候选去掉 `if (s.screen == Screen.QUOTA)` 外层条件，其余不变
s.quota?.let { q ->
    candidates += if (quotaRefreshDue(s, now)) maxOf(q.queriedAt + Freshness.QUOTA_FRESH_MS, now + 1)
                  else q.queriedAt + Freshness.QUOTA_FRESH_MS
}
```

- **为什么选"快照过期即刷新"而不是 `effectiveMode(s, now) == QUOTA`**：后者能修好 4×2 的回落场景，但在公交模式（时段内 ≤40min，或手动关注时段 `busFocus` 期间可持续很久）仍不刷新，而 4×1 右半此时一直在显示额度。"过期即刷新"对两种布局都对：4×2 在公交模式下后台刷新额度，切回额度时直接是新数据。
- **对 4×2 的影响**：公交模式下也会在额度过期时后台拉一次额度。`maybeRefreshQuota` → `Fetcher.fetchQuota` 只写 `quota` / `lastError`，不改 `screen`、不置 `loading`，图标不会转圈、画面不切换，无可见副作用。`maybeRefreshQuota` 已有"加载中不抢跑"判断，保持。
- **注意 `lastError` 交互**：后台额度拉取失败会写 `lastError(QUOTA)`；4×2 公交模式下 `errorApplies` 只修饰当前模式，不显示；成功则 `lastError = null` 可能清掉公交错误——见 E4，建议一并采纳。
- **回归单测**：`screen = BUS`、额度快照 31 分钟前 → `quotaRefreshDue == true`、`nextRerenderAt ≤ now + 1s`；`screen = BUS`、快照 10 分钟前 → 候选 = `queriedAt + 30min`；`quota == null` → false 且无额度候选。
- **验收**（4×2 与 4×1 都测）：上班时段结束后不点任何东西，30 分钟内额度自动刷新一次（日志 `quota snapshot stale, refreshing`），4×2 画面在额度模式、4×1 右半副行时刻更新。

### 4.7 建议扩展 E4（可选，需确认；对 4×2 同等生效）

| 编号 | 问题 | 建议的共享改动 | 对 4×2 的影响 |
|---|---|---|---|
| **E4** | `lastError` 是单字段，`IconClick`（Fetch/FetchPeriod）与 `Fetcher` 成功时无条件 `lastError = null` → 右半显示"认证过期"时点左半，右半的错误标记被顺手清掉；E5 的后台额度拉取成功也会清掉公交错误 | 只在 `lastError?.target == 本 target` 时清除 | 4×2 切回该模式时仍看到上次该目标的失败（更准确）；其余不变 |

E4 不做，4×1 仍可工作（错误标记偶尔提前消失），所以列为建议。

---

## 5. 复用清单 vs 新增清单

| 复用（不得复制、不得在 4×1 侧另写） | 新增（4×1 专属，仅前端呈现） |
|---|---|
| `data/UiState.kt`（UiState / Screen / Target / Period / 快照类型 / Codec） | `ui/strip/MiWidget4x1.kt`：`class MiWidget4x1 : GlanceAppWidget`（`sizeMode = StripSizes.sizeMode`，provideGlance = `Widgets.prepareRender` + `provideContent { StripContent(state, now) }`）+ `class MiWidget4x1Receiver : GlanceAppWidgetReceiver` |
| `data/StateStore.kt`（全局单份 `miwidget_ui_state`） | `ui/strip/StripDims.kt`：`StripSizes`、`StripDims`（SLIM / TINY / TINY_WIDE）、`stripDimsFor`、`LocalStripDims` |
| `data/Mode.kt`（`activeLoading` / `isLoading` / `effectiveError` / `effectiveMode` / `isFresh` / `busViewSlot` / `currentBus`） | `ui/strip/StripContent.kt`：`StripContent` / `StripRoot` / `Pane`（布局树 §2.1） |
| `data/Schedule.kt`（`UiSchedule.periodAt` / `nextPeriod` / `slotOn`）、`data/Freshness.kt`、`data/Rerender.kt`（+E5 修复：额度过期即刷新，不看 `screen`） | `ui/strip/BusPane.kt` / `QuotaPane.kt`：半区主行 + 副行 Composable |
| `action/ClickPolicy.kt`（`decide`，+E1 `ClickSource`）、`action/IconClick.kt`（+E1 读 `SourceKey`） | `ui/strip/StripText.kt`：纯函数——`busItems(snap, budget)`（排序 / 去"路" / `+K` 折叠）、`quotaItemText(row, pctSign)`、`busAux` / `quotaAux` / `offHoursMain(now, zone, budget)`（JVM 可测） |
| `work/Fetcher.kt`、`work/RerenderReceiver.kt`（RerenderScheduler）、`work/TimepointScheduler.kt`、`work/BootReceiver.kt` | `res/xml/miwidget_4x1_info.xml`（§6.1） |
| `ui/ViewState.kt`（`derive` / `iconLook`，+E2 `derivePane`） | `res/layout/widget_preview_4x1.xml`（previewLayout，§6.1）；可选 `drawable/widget_preview_4x1.png` |
| `ui/Palette.kt`（+5 个 token：`paneBg` / `paneBgOn` / `dotGlm` / `dotGpt` / `dotClaude`）、`Tone` | `values/strings.xml`：`widget_label_4x1`（如"通勤额度条"）、`widget_desc_4x1` |
| `ui/Dims.kt` 中的 `fs()`（字号夹紧）；`ui/Fmt.kt`（hhmm / weekday / waitMinutes / waitLabel / pct / width / fit / safe） | `AndroidManifest.xml`：第二个 `<receiver>`（§7-1） |
| `ui/body/BusBody.kt` 的 `waitTone`；`ui/body/QuotaBody.kt` 的 `quotaTone`、`quotaFailures` | `ui/preview/`：`StripScaffold(frame)`，渲染**共享的** `FakeStates` 帧（不另造假状态） |
| `ui/IconRail.kt` 的 `TargetKey` / `PeriodKey` / `iconClickParams`（+E1 `SourceKey`）；`R.drawable.ic_bus` / `ic_quota` | — |
| 共享新增 `ui/Widgets.kt`（E3：`updateAll` / `prepareRender`），5 处调用点替换 | — |

**禁止项（评审红线）**：
- ✘ 4×1 包内出现 `StateStore` 写入、`preferencesDataStore`、`GlanceStateDefinition`、`updateAppWidgetState`。
- ✘ 4×1 包内出现自己的 `ActionCallback`、`decide`/`when(decision)`、"点了该拉什么"的判断，或在渲染时把时段算好塞进 `PeriodKey`（时段外的时段选择只能在 `decide` 里算）。
- ✘ 4×1 包内调用 `Fetcher`、`QuotaClient`、`ChelaileClient`、`AlarmManager`、`WorkManager`。
- ✘ 4×1 包内复制 `contentFor` / `errorApplies` / `effectiveMode` / `isFresh` 的任何规则。
- ✘ 新增 `Screen` / `Target` 枚举值或 `UiState` 字段（4×1 不需要任何新持久化状态）。

**4×1 包允许依赖**：`ui/strip → ui（Palette/Fmt/fs/ViewState/iconClickParams/Widgets）、data（只读类型与纯函数）、action（仅 IconClick::class 与 ClickSource 枚举，用于构造 Action）`。

---

## 6. Preview 与验收清单

### 6.1 Provider 配置与预览

```xml
<!-- res/xml/miwidget_4x1_info.xml -->
<appwidget-provider xmlns:android="http://schemas.android.com/apk/res/android"
    android:minWidth="250dp"
    android:minHeight="40dp"
    android:targetCellWidth="4"
    android:targetCellHeight="1"
    android:minResizeWidth="250dp"
    android:minResizeHeight="40dp"
    android:maxResizeHeight="110dp"
    android:resizeMode="horizontal"
    android:updatePeriodMillis="0"
    android:initialLayout="@layout/widget_loading"
    android:previewLayout="@layout/widget_preview_4x1"
    android:previewImage="@drawable/widget_preview_4x1"
    android:description="@string/widget_desc_4x1"
    android:widgetCategory="home_screen" />
```

- `minHeight=40dp` = 70×1−30（1 行）；`resizeMode="horizontal"`：不允许竖向拉高——要更多信息请用 4×2，避免 4×1 被拉成 2 行后布局空洞。
- `initialLayout` 复用 4×2 的 `widget_loading`（同色底板 + "加载中…"），它是 `match_parent` 的居中文本，1 行高也能放下；真机若被裁切，再加 `layout-…/widget_loading_4x1`。
- `widget_preview_4x1.xml`：普通 XML（非 Glance），`@android:id/background` 根 + 横向 LinearLayout 两块 `weight=1` 的圆角半透明板，左板 `[ic_bus] B8 2分 · 183 9分`，右板 `[ic_quota] ●42% ●78% ●91%`；文字写死示例值，配色取 night 版（与现有 `widget_preview_4x2.xml` 同风格）。小米选择器有时只认 `previewImage`，所以 PNG 也给一份（配 `drawable-night`）。

### 6.2 JVM 单测（共享扩展点必须覆盖）

| 被测 | 用例 |
|---|---|
| `decide(source = PANE)` | 加载中 → Ignore；时段内点 BUS（公交快照新鲜 / 不新鲜 / 额度模式下）→ 一律 `Fetch(BUS)`；点 QUOTA（额度新鲜 ≤30min / 公交模式下）→ 一律 `Fetch(QUOTA)`；时段外无 `busFocus` → `FetchPeriod(nextPeriod)`，周五 18:00 → `COMMUTE_AM`；时段外有 `busFocus` → `FetchPeriod(focus.period)` |
| `decide(source = RAIL)` | 既有 §6.5 全部用例不改、全绿（E1 回归） |
| `derive` | 既有用例不改、全绿（E2 等价重构回归） |
| `quotaRefreshDue` / `nextRerenderAt` | E5 回归用例见 §4.6（`screen = BUS` 时额度过期仍判定到期） |
| `derivePane` | 另一目标加载中 → 本目标返回正常内容（不是 Loading、不灰）；本目标加载中 → `Loading(prev)`；错误只修饰本目标；`screen = OFF_HOURS` 时 `derivePane(BUS)` 与 `screen` 无关；时段外无 focus → `null` |
| `StripText` | `183路`→`183`；TINY 6 单位两班 → `B8 2分 +1`；0 分 → `进站`；`usedPct 100` → `满`；TINY 去 `%`；副行优先级（loading > error > 失败 > 常态）；下一时段跨天带星期、TINY 去时段名 |

### 6.3 真机验收清单（UI 层）

- [ ] 4×6 / 5×6 网格 × 浅 / 深色 × 字体"标准 / 大"：8 组截图，两块板等宽、无裁切、无重叠；测得的 widget 高度回填 §1.1（debug `logOptions` 同 4x2 §9-1）。
- [ ] 热区：板内任意位置（含文字、图标、空白）点击都生效；两板之间 4dp 缝点击不触发。
- [ ] **点右半 = 拉额度**：额度快照 5 分钟前刚拉过，点右半仍发起额度请求（日志 `Fetcher` 可见），右板亮态 + 转圈，左半内容原样、不灰。
- [ ] **点左半 = 拉公交**：时段内，额度模式下、公交快照 ≤60s，点左半仍发起公交请求。
- [ ] **时段外点左半**：无 `busFocus` 时直接按"下一时段"参数表拉取（不出现 10 秒固定画面）；结果出来后左半显示该时段结果、副行为该时段名；再点 = 刷新同一时段。
- [ ] 时段外左半文案：周五 18:00 显示 `周一 上班 07:20`（TINY：`周一 07:20`）；周三 10:00 显示 `去健身 12:00`。
- [ ] 加载中：被点板亮态（`paneBgOn`）+ 转圈；另一板内容与底色不变，点击无效；20 秒后自愈为"查询失败（超时）"并恢复可点。
- [ ] 公交压缩：3 班 → TINY_WIDE 两班 + `+1`（或按预算）、TINY 一班 + `+2`；候车 0/2/3/15/16 分颜色同 4x2 §11；全无车 → `20分钟内无车`。
- [ ] 额度压缩：色点顺序 紫 / 青绿 / 陶土 = GLM / gpt-mfr / Claude；百分比 ≥75 橙、≥90 红、超速橙；单行失败 `!` 红 + 副行说明；缺席 `–`。
- [ ] 深色模式切换：板底色、色点、图标 tint 不点击即同步（4x2 §6.4 坑 7）。
- [ ] **双 widget 同屏**：4×2 与 4×1 同时摆放，点任一个，两个都在同一次刷新里更新；点 4×1 右半后 4×2 切到额度模式（单一状态，预期行为）。
- [ ] **只摆 4×1**（删掉 4×2）：时点闹钟、到期重渲染、额度刷新照常工作（证明 E3 生效、排程不依赖 4×2 实例存在）。
- [ ] **E5**：公交时段结束后不点任何东西，额度过期后自动后台刷新（4×2 回落额度画面 / 4×1 右半副行时刻随之更新）；公交模式下后台刷新额度不转圈、不切画面。
- [ ] 任何画面不出现 `::`、不出现 `HH:mm:ss`。

---

## 7. 坑（实现前须知）

1. **双 receiver 共存**：Manifest 里两个 `<receiver>` 各自指向自己的 provider XML（`miwidget_info` / `miwidget_4x1_info`），`android:label` 必须不同（选择器里靠它区分），`exported="false"` + `APPWIDGET_UPDATE` intent-filter 照抄 4×2。两个 `GlanceAppWidget` 类**都不要**覆写 `stateDefinition` 存业务状态——业务状态只在应用级 `StateStore`（现状即如此，保持）。
2. **`updateAll` 按类生效**：`GlanceAppWidget.updateAll` 只刷新**该类**的实例（内部 `getGlanceIds(javaClass)`）。漏掉 E3，4×1 只在被系统 `APPWIDGET_UPDATE`、或自己被点（Glance 会刷新被点实例）时才动，Fetcher 回写的结果永远上不了 4×1。E3 的 `Widgets.updateAll` 是唯一入口，**以后新增调用点不得再写 `MiWidget().updateAll`**（可加 lint/grep 检查：`grep -rn "MiWidget().updateAll" app/src/main` 结果应只在 `Widgets.kt`）。
3. **provideGlance 副作用**：重渲染闹钟与时点闹钟的续排目前在 `MiWidget.provideGlance` 里。只摆 4×1 时若 4×1 不做同样的事，时点链会断。E3 的 `prepareRender` 让两边一致；两边都排是幂等的。
4. **onEnabled / onDisabled**：现在两个 receiver 都没覆写，保持。将来若要在 `onDisabled` 里取消闹钟，必须先确认**两种** widget 实例数都为 0（`GlanceAppWidgetManager.getGlanceIds` 两个类都查），否则删掉 4×2 会把 4×1 的闹钟一起停掉。同理，不要 `WorkManager.cancelAll`（4x2 §9-11）。
5. **previewLayout 4×1**：API 31+ 才生效；系统按 `targetCellWidth/Height` 缩放预览，XML 里不要写死高度，用 `match_parent` + 垂直居中；根 id 用 `@android:id/background` 才会被套系统圆角。HyperOS 选择器有时忽略 previewLayout，只显示 `previewImage`，两者都要给。
6. **Responsive 组合次数翻倍**：每次 `Widgets.updateAll` 会组合 4×2 的 4 档 + 4×1 的 3 档。组合内零 I/O（state 在 provideGlance 外读好再传入，4x2 §13.6），开销可接受；不要在 `StripContent` 里读 `StateStore`。
7. **clickable 在加权 Box 上**：板是 `Row` 里 `defaultWeight` + `fillMaxHeight` 的 `Box`，clickable 挂在这个 Box 上热区才等于整板；子 `Row/Column/Text` 一律不挂 clickable（子 clickable 会在它的区域内抢走事件，导致板内出现"死区/异区"）。
8. **小圆点**：`Box(size(6.dp)).cornerRadius(3.dp)` 依赖 API 31+ `clipToOutline`，个别桌面对极小视图不裁剪会显示成方块；真机若出现，退化为 9sp Text `●` 着同色（Text 颜色同样是 `ColorProvider(day, night)`）。
9. **SLIM 档无副行**：加载、错误只能靠主行与转圈表达；错误且有 prev 时主行 prev 灰显 + 图标 tint 改 `amber`（SLIM 专属呈现）。
10. **字体缩放**：一律 `fs()` 夹紧；主行宽度预算已按 fontScale 1.15 估算（§1.3），超大字体下靠 `Fmt.fit` 截断兜底，Glance 1.1 的 Text 省略号表现仍需真机确认（4x2 §8.2）。
11. **ActionParameters 兼容**：E1 只在 `source != RAIL` 时写 `SourceKey`，4×2 生成的 PendingIntent extras 与现状完全一致；`IconClick` 读不到或读到未知值时回落 `RAIL`，旧 RemoteViews（升级前桌面缓存）不会误判。

---

## 8. 待定事项

- 4×1 真机高度（§1.1），据此校准 `SLIM / TINY` 分界（52dp）与字号；若主力高度 ≥72dp，可考虑主行升 13sp。
- 板圆角用 `system_app_widget_inner_radius` 还是固定 14dp（§2.2）。
- Claude 身份色点陶土色是否被误读为"警告"，必要时改暖灰褐 `#8E6E5A`（§2.2）。
- E4（错误按目标清除）是否采纳——改共享代码、对 4×2 同等生效（§4.7）。E5 已确认采纳（§4.6）。
- 手动关注时段 `busFocus` 无过期：时段外手动查过一次后，左半会一直显示那次结果（带查询时刻）直到下一个真实时段开始。是否给 `busFocus` 加有效期（如 30 分钟后左半回到"下一时段"），属共享语义改动，需另行确认。
- 4×1 是否需要天气（目前不显示；若要，只能挤进公交副行尾部，TINY_WIDE 才放得下）。
