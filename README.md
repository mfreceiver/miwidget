# miwidget — 小米桌面小组件（公交到站 + 订阅额度）

[![Release](https://img.shields.io/github/v/release/mfreceiver/miwidget?display_name=tag&sort=semver)](https://github.com/mfreceiver/miwidget/releases)

个人侧载使用的 Android 桌面小组件（原生 AppWidget / Jetpack Glance），运行于小米
MIUI/HyperOS 桌面。**不上架商店、不走小米官方 Widget 接入**（个人使用无需企业账号，
原生路线已确认满足全部需求，见 [docs/调研与可行性报告.md](docs/调研与可行性报告.md)）。

## 功能

- **公交到站**（数据源：车来了 chelaile 协议直调，无需账号，仅支持广州 `CITY_ID = "040"`）：
  - 行程（关注线路 + 可选的 `HH:mm` 时点标注）全部由用户在应用内配置，无内置种子；时点仅用于列表展示与排序；
  - `1×1` / `2×1` 的公交入口点击传入 `OpenOnly` 打开 `DetailActivity` 弹窗查看缓存并在弹窗内手动刷新；到站提醒由用户在弹窗内显式开启单行程前台关注（`BusTrackingService`），进入预计到站分钟区间或连续失败时发出高优先级通知；
  - 协议细节（endpoint / 签名 / 解密 / 字段映射）以客户端源码注释与单测为准：
    [ChelaileClient.kt](core/src/main/kotlin/com/mar/miwidget/client/chelaile/ChelaileClient.kt)。
- **额度查询**（数据源：gpt-relay `/status/upstream` 公网端点 + observer token，规格见
  [docs/数据源规格-额度查询.md](docs/数据源规格-额度查询.md)）：
  - 打开额度弹窗时先展示缓存。无快照或快照已超过 5 分钟，且已过失败退避期时，静默更新；
  - 额度快照在 30 分钟到期后由联网闹钟自动刷新，额度查询失败时自动重试从 5 分钟起指数退避，含少量抖动，最长 60 分钟；公交预测仅由用户手动刷新或前台关注（`BusTrackingService`）轮询更新。手动刷新可立即重试；
  - 联网与重绘闹钟都是**非精确**闹钟（不申请精确闹钟权限）：系统会批量、延后投递，额度到期刷新可能晚几分钟，到点后按实际时间对账，不会漏掉也不会重复；
  - 未配置凭证时显示「未配置」，不发请求。
- **组件规格**：`1×1` 入口按钮与 `2×1` 条块（左公交弹窗入口 + 右前 2 个启用额度项）两种桌面组件（`2×2` 已于 `0.12.0` 下线；弹窗设计见 [docs/UI设计-弹窗与新版式.md](docs/UI设计-弹窗与新版式.md)）；候车 <3min 红 / >15min 蓝；窗口外无车线路收进行末括号。

## 使用手册（重装 / 换机后恢复）

应用保留了 Android 系统备份能力；若未通过系统备份恢复、或重装/换机前清除了应用数据，本地 DataStore 中的行程与额度配置会丢失，需按下文手动恢复。
恢复用的材料都不在 git 里，只在本机；回答「怎么恢复 / token 在哪 / 端点是什么」这类问题时以此节为准。

### 1. 公交基础 4 行程

| 行程 | 导出串 |
| --- | --- |
| 上班 | `apk/trips-import.txt` 第 2 行 |
| 去健身 | 第 5 行 |
| 健身回程 | 第 8 行 |
| 下班 | 第 11 行 |

- 导出串文件：`apk/trips-import.txt`（`# 名称` + 一行 Base64，格式见
  [TripTransfer.kt](app/src/main/kotlin/com/mar/miwidget/config/TripTransfer.kt)，信封 `{"v":1,"trip":TripConfig}`）。
  `apk/` 被 `.gitignore` 忽略，该文件只在本机，不随仓库分发。
- 导入步骤：打开 App → 行程列表的「导入」（空列表时同样有）→ 粘贴**一条** Base64 串 →「导入」，重复 4 次。
  不支持批量（整段文件贴进去会报「不支持批量导入」）；导入是新增，重名自动加「(2)」后缀。
- 导入后在桌面打开公交弹窗即可选择对应行程。导出串不含 chelaile 的 salt / key，无需额外配置。
- 以后改了行程记得重新导出（行程菜单「导出」→ 复制到剪贴板）并更新该文件，否则下次重装只能恢复旧版本。

### 2. 额度查询端点与 key

- **端点（首选 supercpa）**：`https://<your-relay-primary>/status/upstream?schema=2`
  - 备用：`https://<your-relay-backup>/status/upstream?schema=2`。两者是同一上游的两个公网入口，
    `/status/*` 行为与鉴权相同（见 gpt-relay 仓库 `docs/ops/CLIENT.md` §1.1–1.2）；supercpa 间歇 502 时换 newcpa。
- **key**：`grpo-` 前缀的 observer token（只读，仅可访问 `/status/*`），**不写入仓库**。查找方法：
  1. 文件 `~/.config/dsh/relay-observer.key`（纯文本一行；支持 `{file:}` / `{env:}` 占位符）；
  2. 环境变量 `GPT_RELAY_OBSERVER_TOKEN`（优先级更高，通常未设）；
  3. 旧路径 `~/.config/opencode/secrets/relay-observer.key`（legacy，目录已删）。
  解析顺序的权威实现是 DSH 的 `~/.dsh/scripts/list-plan.py`（`_relay_observer_token()`），其默认查询端点就是上面的 supercpa。
- **App 内填写**：App →「额度接口」→ 查询地址填端点，Bearer Token 填 key → 保存 → 刷新一次 → 在设置页勾选要显示的额度项。
- key 丢失时只能在 gpt-relay 侧重新签发（`scripts/relay_admin.py key-add <租户名> --name <备注> --kind observer`，明文仅返回一次），
  签发后同步更新 `~/.config/dsh/relay-observer.key`。
- DeepSeek 平台余额（`api.deepseek.com/user/balance`，另一把 key）不纳入 miwidget。

## 技术栈

Kotlin + Jetpack Glance（1.1.1）+ AlarmManager（联网闹钟 `TimepointScheduler` 与重绘闹钟 `RerenderScheduler` 分开调度；业务任务不使用 WorkManager，`work-runtime-ktx` 仅作为 Glance session 运行时依赖保留）+ `BusTrackingService` 前台服务 + `BootReceiver` 重排。环境与版本基线见 [docs/DEV-ENV.md](docs/DEV-ENV.md)，架构说明见 [ARCHITECTURE.md](ARCHITECTURE.md)。

## 文档索引

| 文件 | 内容 |
| --- | --- |
| [ARCHITECTURE.md](ARCHITECTURE.md) | `:core` / `:app` 模块划分、依赖边界、状态存储与核心运行链路 |
| [DECISIONS.md](DECISIONS.md) | 业务与技术决策记录（广州单城、无天气、保留备份、门禁策略等） |
| [SMOKE_TESTS.md](SMOKE_TESTS.md) | 真机与模拟器发版前冒烟检查清单 |
| [AGENTS.md](AGENTS.md) | 模拟器共享纪律、安全边界与 AI 工程规范（含 `bash scripts/check.sh` 门禁） |
| [WORKFLOW-FEATURE.md](docs/WORKFLOW-FEATURE.md) | 新功能开发标准作业流程（红线核对、分层落地、门禁与发版衔接） |
| [WORKFLOW-BUGFIX.md](docs/WORKFLOW-BUGFIX.md) | Bug 修复标准作业流程（稳定复现先红、根因收口、两轮熔断） |
| [调研与可行性报告.md](docs/调研与可行性报告.md) | 小米小组件路线结论、需求定义、可行性、架构草图 |
| [数据源规格-额度查询.md](docs/数据源规格-额度查询.md) | gpt-relay 额度端点、认证、超时语义、窗口常量 |
| [体验重构-问题清单与决策.md](docs/体验重构-问题清单与决策.md) | 体验重构：问题清单、已拍板规则、文档偏差（历史设计上下文） |
| [体验重构-架构设计.md](docs/体验重构-架构设计.md) | 体验重构：接纳 / 取消 / 通知、存储形状、工作包拆分 |
| [UI设计-弹窗与新版式.md](docs/UI设计-弹窗与新版式.md) | 详情弹窗与新版式设计（布局树、状态机、视觉规格、线框） |
| [UI设计-2x2.md](docs/UI设计-2x2.md)、[UI设计-4x1.md](docs/UI设计-4x1.md) | 历史组件设计归档（4×1、2×2 已先后下线，视觉取值供参考） |
| [DEV-ENV.md](docs/DEV-ENV.md) | 开发环境、版本依赖基线、本地配置模板与发版流程 |
| [TODO.md](docs/TODO.md) | 短期待办（完成即删，含真机走查与工程改造项） |
| [ChelaileClient.kt](core/src/main/kotlin/com/mar/miwidget/client/chelaile/ChelaileClient.kt) | 公交数据源协议直调（endpoint / 签名 / 解密 / 字段映射） |

## 状态

已可侧载使用（变更见 [CHANGELOG.md](CHANGELOG.md)）；体验重构的设计与工作包见
[docs/体验重构-架构设计.md](docs/体验重构-架构设计.md)，短期待办见 [docs/TODO.md](docs/TODO.md)。

## 许可

个人自用项目，不对外分发。数据源协议（车来了、gpt-relay）为第三方服务，使用风险自担。
