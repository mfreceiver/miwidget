# UI 设计：2×2 widget（方块版）

> 状态：**设计评审稿 v1**（2026-11-08），已按此实现（[MiWidget2x2.kt](../app/src/main/kotlin/com/mar/miwidget/ui/square/MiWidget2x2.kt) / [SquareContent.kt](../app/src/main/kotlin/com/mar/miwidget/ui/square/SquareContent.kt)）；本文保留为设计稿，行为以代码与 [体验重构-问题清单与决策.md](体验重构-问题清单与决策.md) 为准。
> 需求：「再设计一个 2×2 样式的，功能应与现有的 4×1 相同，同样支持切换两种模式，点击后显示弹窗。」
> 图片在 [mockups/](mockups/) 的 `2x2-*.png`；生成器 [mockups/src/gen_2x2.py](mockups/src/gen_2x2.py)（HTML + headless Chrome，2x 分辨率，复用 [gen.py](mockups/src/gen.py) 的看板骨架和弹窗）。
> 视觉取值全部对照**已实现的 4×1**：[4×1 归档设计](UI设计-4x1.md)、[QuotaBar.kt](../app/src/main/kotlin/com/mar/miwidget/ui/strip/QuotaBar.kt)、[Palette.kt](../app/src/main/kotlin/com/mar/miwidget/ui/Palette.kt)。

## 1. 功能语义

| 项 | 规则 |
|---|---|
| 模式 | 正文按 `autoSwitch` 行程的时段切换。时段内显示公交，包括无数据或失败时的重试入口；其余时间显示额度。周六、周日全天额度。 |
| 时段边界 | 联网闹钟在启用 `autoFetch` 的行程开始时拉取公交。重绘闹钟在 `autoSwitch` 时段边界更新正文。 |
| 内容区点击 | 当前模式的弹窗：`actionStartActivity<DetailActivity>(TargetKey = mode)`。 |
| 竖条上半（公交） | 公交弹窗（TargetKey = BUS）；高亮 = 面板当前是公交。 |
| 竖条下半（额度） | 额度弹窗（TargetKey = QUOTA）；高亮 = 面板当前是额度。 |
| 额度未配置 | 点击直达 App「额度接口设置」（`MainActivity.EXTRA_PAGE = PAGE_QUOTA_SETTINGS`，同 4×1）。 |
| 加载 | 对应半块竖条显示查询中。公交和额度分别跟踪加载状态，可各自保留已有数据。 |
| 弹窗 | 沿用 [mockups/07–09](mockups/)，2×2 不新增弹窗样式。 |

## 2. 图

| 图 | 内容 |
|---|---|
| ![](mockups/2x2-00-版式选型.png) | **版式选型**：额度 A「每行一个订阅」（推荐）vs B「2×2 网格放大」；公交 A「首班大字 + 列表」（推荐）vs B「纯列表 5 班」。 |
| ![](mockups/2x2-01-时段内-公交.png) | **时段内公交**：A 正常（2 线 4 班，带热区标注 ①②③）/ B 多车次（同线交错、折 +3）/ C 首班进站 + 1路 失败 / D 窗口内无车。 |
| ![](mockups/2x2-02-时段内-失败与加载.png) | **失败与加载**：E 整体失败 / F 时段刚开始首次查询（骨架）/ G 刷新中（灰显 + 竖条转圈）/ H 紧凑档。 |
| ![](mockups/2x2-03-时段外-额度.png) | **时段外额度**：A 正常 / B 告警（93% 红、81% 琥珀、超速琥珀）/ C 单项失败（Claude 认证过期）/ D 未配置 / E 刷新中 / F 紧凑档。 |
| ![](mockups/2x2-04-亮色对照.png) | **亮色对照**：公交 3 态 + 额度 3 态。 |
| ![](mockups/2x2-05-模式切换示意.png) | **模式切换示意**：07:19 → 07:20 → 07:31 → 07:40 的时间驱动切换；时段内点额度半块 → 额度弹窗、时段外点公交半块 → 公交弹窗选行程，面板都不跟着切。 |

## 3. 推荐版式与取舍

### 3.1 额度：每行一个订阅（推荐 A）

- **条长约为网格的 2 倍**（标准档约 106dp 对 52dp）。额度条要看的是「填充 vs 白刻度」谁在前，条越长越容易看出超速或富余。
- 多出来的高度放**窗口 + 重置时刻**（「5h · 15:00 重置」）。4×1 宽度放不下，只能在弹窗里看；2×2 是第一个能在面板上直接看到重置时刻的尺寸。
- 标准档用全名（GLM / gpt-mfr / Claude，即 `QuotaProvider.label`），紧凑档回落到 4×1 的短名（GLM / GPT / CL，`StripText.shortName`）。
- 备选 B（网格，即 4×1 现实现的 2×2 网格放大）：百分比可以更大（20sp），但条只有一半长，第 4 格只能放查询时刻，信息量更少。

### 3.2 公交：首班大字 + 车次列表（推荐 A）

- 面板最常回答的问题是「下一班还有几分钟」，所以首班用 31sp 大字。
- 后面按**全局到站时间**列出后续车次。同一条线的多辆车交错排列，排序和 4×1 主行一致（`StripText.busEntries` / `busMain`）。放不下的车次在右下角折成「+K」，K 是被截掉的车次数，含义同 4×1 的 `busMain` 第二返回值。
- 备选 B（纯列表）能多放 1 班，但 5 行一样大，没有视觉焦点。时段只有 20–40 分钟，第 5 班的价值不如让首班更醒目。

## 4. 尺寸档

2×2 的格子大小因桌面网格而异，按 `LocalSize` 分两档（`SizeMode.Responsive`）：

| 档 | 判定（建议） | 参考尺寸 | 公交容量 | 额度行 |
|---|---|---|---|---|
| **COMPACT** | 宽或高 < 150dp | 130×130dp | 3 班（首班 + 2） | 名称 + 百分比 + 条（无第 3 行），短名 |
| **STANDARD** | 宽、高都 ≥ 150dp | 170×170dp（图中标准） | 4 班（首班 + 3） | 名称 + 百分比 + 条 + 「窗口 · 重置」，全名 |

info xml 建议：`targetCellWidth=2`、`targetCellHeight=2`、`minWidth=110dp`、`minHeight=110dp`。是否允许缩放见 §8。

## 5. 布局树（标准档；紧凑档的值写在括号里）

```
Root Box  bg=Palette.bg  corner=system_app_widget_background_radius  padding 6 (5)
└─ Row  fillMax
   ├─ SideRail  Column width 26 (22)  fillMaxHeight
   │   ├─ RailHalf(BUS)    weight 1  corner 10 (9)  btnBg / btnBgOn  icon 18 (16) tint textSec / btnTextOn；busy → CircularProgressIndicator 14
   │   ├─ Spacer 4
   │   └─ RailHalf(QUOTA)  同上
   ├─ Spacer 6 (5)
   └─ Panel  weight 1  bg=panelEdge corner 14 padding 1   ← 1dp 描边
       └─ Box  bg=panel corner 13
           ├─ BUS  → BusPane2x2   (clickable → DetailActivity BUS)
           └─ QUOTA→ QuotaPane2x2 (clickable → DetailActivity QUOTA；未配置 → MainActivity 设置页)
```

**BusPane2x2**：`Column padding h10 (7) v8/7 (6)`

```
Header   Row: 行程名 11.5sp Bold textPri  +  "· 站名" 10.5sp textSec（maxLines 1，站名省略）     (10.5 / 9.5)
Hero     Row(baseline): 线路 13sp Bold textSec │ 分钟 31sp Bold waitTone + "分" 12sp textSec │ 右对齐 "HH:mm 到" 10.5sp textSec
         （0 分 → "进站" 22sp red，右侧只写 HH:mm；紧凑档 25sp / 进站 18sp，右侧不带"到"）
         下边 1dp 分隔线（--sep）
List     weight 1，后续 N−1 班均分高度；每行：线路 11sp Bold textSec 固定宽 32dp (25) │ 分钟 14.5sp Bold waitTone + "分" 9.5sp │ 右对齐到站 10sp textSec
Footer   "HH:mm 查询" 9.5sp textSec  [· "1路 失败" amber]   …   "+K" 10.5sp Bold btnTextOn
```

- 整体失败：Header + 居中「⚠ 查询失败」16sp Bold amber + 原因短语（`ErrorKind.short`）10.5sp + 「HH:mm · 点开重试」。
- 无车：居中「N 分钟内无车」16sp + 线路名单（`noCarLines`）+ 页脚查询时刻。
- 首次查询（当前时段没有快照且 loading）：线路名 + 占位块（track 色圆角矩形），页脚「查询中…」。

**QuotaPane2x2**：`Column padding h10 (8) v6/5`，3 行用 weight 均分，加页脚：

```
Row×3   ┌ 头: 色点 6dp(tone) │ 名称 11.5sp SemiBold textSec │ 右对齐 百分比 18sp Bold tone      (10.5 / 15.5)
        ├ 条: QuotaBar Image fillMaxWidth height 10（条 6dp + 刻度 10dp），widthDp ≈ 面板内宽 − 20
        └ 元: "5h · 15:00 重置" 9.5sp textSec（Fmt.dayOrTime）                                  （紧凑档省略）
Footer  "查询时间 HH:mm" 9.5sp textSec（StripText.quotaSub，0.2.0 后的格式）
```

- 单项失败：色点灰，百分比位置写原因短语（`QuotaRowError.phrase`，11.5sp **red**，与 4×1 `quotaCell` 的 RED 一致），条只画底轨，元行写「1W · 点开查看原因」。
- 未配置：「额度」标题 + 居中「额度未配置」16sp amber + 「点此设置」。
- 着色：`quotaTone`（≥90 红、≥75 琥珀、超速 ≥15 琥珀）。色点和条用 `QuotaBar.toneColor` 的位图色（#4C8DF6 / #F5A623 / #F2554D），百分比用 `Tone.color`。

## 6. 字号速查（sp，标准 / 紧凑）

| 元素 | 标准 | 紧凑 | 4×1 对应 |
|---|---|---|---|
| 公交首班分钟 | 31 | 25 | 主行 14 |
| 公交列表分钟 | 14.5 | 12.5 | — |
| 线路名 | 13（首班）/ 11 | 11 / 10 | 主行内联 |
| 行程名 / 站名 | 11.5 / 10.5 | 10.5 / 9.5 | 副行 10 |
| 额度百分比 | 18 | 15.5 | 16 |
| 额度名称 | 11.5 | 10.5 | 11 |
| 窗口·重置 / 页脚 | 9.5 | 9 | 10 |

## 7. 与 4×1 的差异

| 项 | 4×1（现实现） | 2×2 |
|---|---|---|
| 竖条 | 28dp 宽，半块约 26dp 高 | 26dp（22dp）宽，半块约 75dp 高，触控面积大得多 |
| 公交主信息 | 一行「B8 5分 · 183 12分 +K」 | 首班大字 + 列表，每班多一列**到站时刻** |
| 公交容量 | SLIM 2 / TINY 3 / TINY_WIDE 4 | COMPACT 3 / STANDARD 4 |
| 公交失败线 | 主行无车时才显示「1路 查询失败」 | 页脚始终追加琥珀「· 1路 失败」 |
| 首次查询 | 「点击查询公交」 | 线路名 + 占位块（纯视觉，点击行为不变） |
| 额度排布 | 2×2 网格（三订阅 + 查询时刻格） | 每行一个订阅 + 页脚查询时刻 |
| 额度名称 | 短名 GLM / GPT / CL | 全名（紧凑档回落短名） |
| 窗口 / 重置时刻 | 只在弹窗 | 面板第 3 行直接显示 |
| 色点 | 无 | 名称前 6dp 色点，与条同色（新增，见 §8-3） |

可复用的部分：`StripText.busEntries / busSub / noCarText / quotaCell / elapsedFraction / quotaSub`、`QuotaBar.render`、`SideRail / RailHalf`（参数化宽度后共用）、`Palette` 全部 token。实现上只需新增 `MiWidget2x2` + Receiver、`miwidget_2x2_info.xml`、预览 layout，并把 2×2 加进统一的 `updateAll`；数据层不用改。

## 8. 待定项

1. **是否允许缩放**：建议 `resizeMode="horizontal|vertical"`，但只按 §4 两档响应。若拉成 2×3 或 3×2，额外空间暂时只拉开行距，不增加车次。备选：`resizeMode="none"` 固定 2×2。
2. **公交容量**：标准档 4 班是否足够？纯列表方案（图 00 公交 B）可以放 5 班。
3. **额度色点**：4×1 目前没有色点，这是 2×2 新加的视觉元素。保留就同步加到 4×1；不保留就删掉，只靠百分比和条着色。
4. **单项失败颜色**：沿用 4×1 现实现的红色（`quotaCell` 错误 → RED），v2 mockup 05 画的是琥珀色。两者需要统一，本稿按实现画。
5. **多站行程（健身回来）**：列表行能否用 `stationShort` 替换到站时刻（例如「B8 2分 文明①」）？本稿不显示站名，站名只在弹窗里。
6. **首次查询骨架**：是否接受与 4×1「点击查询公交」不一致？也可以统一回文字提示。
