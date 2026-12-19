# AGENTS.md（miwidget 项目级操作纪律）

## 模拟器操作纪律

本机模拟器（AVD `dshdroid`，`emulator-5554`）是**共享资源**，可能同时被其他会话/项目占用。

- **没有用户明确要求，禁止自行操作模拟器。** 包括但不限于：`adb install/uninstall`、`adb shell input`
  （点击/滑动/按键/拖拽）、`am start`/`monkey`/`force-stop`、`run-as` 写文件、启动/关闭模拟器实例、
  放置或移除桌面 widget。
- 只读且不影响前台的查询（如 `adb devices`）仅在确有必要时使用，且不得据此推进任何写操作。
- 验证 UI 改动时：先完成代码、构建与单测，再把"需在真机/模拟器确认的项"如实列给用户，由用户决定是否授权操作模拟器。
- 用户明确授权的操作，范围仅限该次授权所述内容；完成后不得顺带做其他模拟器操作，并如实报告留下的残留状态。

## 架构与模块边界

改动代码前先阅读 [ARCHITECTURE.md](ARCHITECTURE.md) 与 [DECISIONS.md](DECISIONS.md)，不得无故推翻已拍板决策：

- **业务边界**：仅支持广州公交（`BusConfig.CITY_ID = "040"`），不恢复天气功能，保留 Android 系统备份能力。
- **模块隔离**：`:core` 保持纯 JVM，严禁引入 `android.*` / `androidx.*` 或 Gradle Android 插件依赖。
- **包依赖方向**：`:app` 中 `data` 不得依赖 `work` / `ui*`；`config` 不得依赖 `ui*` / `data` / `work`；全源码保持 0 跨包循环依赖（与 [scripts/check_lib.py](scripts/check_lib.py) 阻断规则一致）。
- **配置防覆盖**：`DataStore` 配置解析遇到损坏 JSON、未加引号字面量或非预期顶层容器时必须抛出 `ConfigFormatException` 并保留原始存储内容，禁止用默认值静默覆写；后台持续订阅 `Flow` 需妥善重订阅退避而非向无保护作用域抛出未捕获崩溃。
- **密钥、凭据与构建物**：严禁将 `local.properties`、`*.apk`、`*.keystore`、真实 `grpo-` token 或 Chelaile 明文盐值写入 git 跟踪文件；读取本机 `pass`（`android/release-shared/*`、`gitea/vectory-18443-token`）或本地密钥文件时，仅可在子进程环境变量/内存中传递给构建或发布工具，**严禁回显、打印进输出日志或写入任何临时报告**。

## 任务执行与测试纪律

- **标准工作流**：功能开发遵循 [docs/WORKFLOW-FEATURE.md](docs/WORKFLOW-FEATURE.md)；缺陷修复遵循 [docs/WORKFLOW-BUGFIX.md](docs/WORKFLOW-BUGFIX.md)。
- **开工声明**：开始多文件改动前，简要说明目标模块、涉及文件及验证方式，确认未触碰红线约束。
- **Bug 先复现再修复**：修复任何逻辑或状态 Bug 时，先编写能稳定复现失败的单元测试并验证其失败，再修改实现并确认测试通过。
- **两轮失败熔断**：同一问题连续修改并验证失败 2 轮后，立即停止盲目试错，退回分析根因、拆分问题或向用户汇报卡点。
- **高风险交叉审查**：涉及并发状态机、外部协议/配置边界或门禁脚手架改动时，在 `check.sh` 全绿后宜经独立交叉审查收敛；若同一审查项连续 2 轮未收敛，升级顾问模型做底层裁决。
- **文档同步**：当模块职责、依赖边界或已拍板规则变更时，同步更新 [ARCHITECTURE.md](ARCHITECTURE.md)、[DECISIONS.md](DECISIONS.md)、[SMOKE_TESTS.md](SMOKE_TESTS.md) 与 [docs/TODO.md](docs/TODO.md)。

## 提交前门禁与发版纪律

任何提交或宣称完成前，必须执行并全绿通过：

```bash
bash scripts/check.sh
```

门禁涵盖 secrets/产物检查、`:core` 与图层依赖校验、`:core:test`、`:app:testDebugUnitTest`（0 失败 0 跳过）、`:app:lintDebug`（0 error 且无超出 [scripts/lint-baseline.json](scripts/lint-baseline.json) 的告警）以及 `:app:assembleDebug`；若代码修复了基线内的确定性 lint 告警，需同步更新 `scripts/lint-baseline.json`。真机/模拟器人工验证步骤按 [SMOKE_TESTS.md](SMOKE_TESTS.md) 列明交付。

- **Release / R8 核验**：若新增 `@Serializable` 模型、Manifest 组件或涉及反射的第三方依赖，须核查 `app/proguard-rules.pro` 并在签名凭据可用时验证 `./gradlew assembleRelease`（开启 R8 混淆与资源收缩）。
- **发版操作**：仅在用户明确指令下按 [docs/DEV-ENV.md](docs/DEV-ENV.md) 执行签名打包、打 tag 与 Gitea Release 上传；即使按用户指令跳过人工真机/模拟器端到端验收直接发版，修改版本号与 `CHANGELOG.md` 后仍须通过 `bash scripts/check.sh`。

## 提交信息

提交信息规范属于发版流程，见 [docs/RELEASING.md](docs/RELEASING.md)。
