# 新功能开发工作流（Feature Workflow）

> 适用范围：在 `miwidget` 中新增用户可见功能、扩展数据源协议、改造架构拆分或调整桌面小组件 / 后台服务行为。  
> 所有红线约束、模拟器操作纪律与最终门禁以 [../AGENTS.md](../AGENTS.md) 为准。

---

## 阶段一：需求对齐与边界确认（动手前）

1. **通读权威上下文**：依次核对 [../ARCHITECTURE.md](../ARCHITECTURE.md)、[../DECISIONS.md](../DECISIONS.md) 与对应现行规格（如 [数据源规格-额度查询.md](数据源规格-额度查询.md)、[额度自适应-架构设计.md](额度自适应-架构设计.md)）。
2. **校验红线不触碰**：
   - 业务红线：仅支持广州公交（`BusConfig.CITY_ID = "040"`）、不恢复天气、保留 Android 系统备份能力。
   - 模块与包依赖红线：`:core` 严格纯 JVM；`:app` 保持 0 跨包循环，遵循 `app -> {ui.dialog, ui.one, ui.half} -> ui.strip -> ui -> work -> data -> config -> {retry, debuglog}`；`data` 不依赖 `work`/`ui*`，`config` 不依赖 `ui*`/`data`/`work`。
   - 配置防覆盖红线：`DataStore` 配置键遇损坏 JSON 或非预期顶层容器必须抛出 `ConfigFormatException` 并保留原存储内容；持续订阅 Flow 需妥善重订阅而非向未捕获作用域抛崩溃。
3. **开工声明（多文件改动前）**：简要明确目标模块、涉及文件及验证方式。若涉及新增架构边界、状态兼容契约或异常/降级策略，先更新 [../DECISIONS.md](../DECISIONS.md) 并写明边界例外。

---

## 阶段二：按分层垂直切片实现

按从底层到表现层的顺序推进，禁止自上而下破坏依赖方向：

1. **`:core`（纯协议 / 领域模型 / 解析）**
   - 协议请求、签名/解密、严格 JSON/schema 校验与领域计算放 `:core`（零 `android.*` / `androidx.*`）。
   - 解析器需复用现有严格校验工具（如 `StrictJson`），并覆盖正常响应、缺项/空节点、全畸形拒收及协程取消隔离。
   - 使用 `MockWebServer` 与纯 JVM 单测验证 `:core:test`。
2. **`config` / `data`（配置存储 / 纯状态映射 / 投影）**
   - 持久化与解码逻辑放 `config`，纯视图契约、文案映射、`Projection` 与 `UiState.mirror()` 放 `data`。
   - 为 `DataStore` 新建或扩展键时：补齐编码解码往返测试、损坏 JSON / 错误容器抛 `ConfigFormatException` 且拒绝覆盖原值测试，以及 `UiState` 旧版本反序列化兼容测试。
3. **`work`（协调器 / 后台轮询 / 调度 / 通知）**
   - 状态协调收敛至 `ExperienceEngine` / `BusTrackingEngine`；挂起捕获统一使用不吞 `CancellationException` 的 `runSuspendCatching`。
   - I/O、通知执行器、小组件刷新信号必须异步且锁外派发；状态提交与失败退避起点以 `commit` 时刻为准；跨进程唤醒继续沿用非精确闹钟与开机重排。
   - 并发单测使用虚拟时钟（`runTest`）与显式门控（`CompletableDeferred`），严禁 `Thread.sleep` 赌时序。
4. **`ui*` 与 `app`（组合根 / Compose / Glance）**
   - 小组件（`ui.one`、`ui.half`、`ui.strip`）只读取快照、点击入口保持 `OpenOnly` 不阻塞主线程；需要触发后端或刷新回调时通过组合根 `app`（`MiwidgetApplication`）或回调注入，不引入向上或反向依赖。
   - 新增页面或重型弹窗遵循现行职责拆分（`MainActivity` / `DetailActivity` 拆分子文件），避免重新堆出超大单文件；同时兼顾深浅色模式对比度。

---

## 阶段三：门禁、交叉审查与 R8 核验

1. **全量门禁**：执行并确认全绿退出 `0`（0 失败、0 跳过、0 新增 lint 告警）：
   ```bash
   git diff --check && bash scripts/check.sh
   ```
   - 若清理了 [../scripts/lint-baseline.json](../scripts/lint-baseline.json) 内的确定性告警，同步更新基线；禁止为偷懒将新告警加进基线。
   - 若大改了 `:core` 协议解析或加解密逻辑，按需加跑一次非门禁 `./gradlew :core:pitest` 检查变异覆盖率。
2. **Release / R8 规则核验**：若本次改动新增了 `@Serializable` 类、Manifest 声明（Activity/Service/Receiver/Widget）、反射调用或混淆敏感库：
   - 核查 `app/proguard-rules.pro` 是否保留必要序列化器与入口类；
   - 在签名凭据就绪时执行一次 `./gradlew assembleRelease` 确认 R8 混淆与资源收缩无报错（禁止打印 `pass` 明文）。
3. **独立交叉审查（高风险改动建议必走）**：涉及状态机并发、协议边界、持久化容错或门禁脚手架改动，在 `check.sh` 通过后提交跨模型独立审查；同一问题连续修改验证 2 轮未通过时触发熔断，回退分析根因或升级顾问模型裁决。

---

## 阶段四：文档同步、真机验收与发版衔接

1. **文档同步**：按实际改动同步更新 [../ARCHITECTURE.md](../ARCHITECTURE.md)（模块/包职责）、[../DECISIONS.md](../DECISIONS.md)（新增拍板规则）、[../SMOKE_TESTS.md](../SMOKE_TESTS.md)（新增真机验收项）与 [TODO.md](TODO.md)（登记未完成的真机走查项，已完成项直接删除）。
2. **真机 / 模拟器验收（严守共享设备纪律）**：
   - 严禁未经用户明确授权自行操作共享模拟器 `dshdroid`（`emulator-5554`）。
   - 向用户清晰列出本次“需在真机/模拟器确认的项”（按 [../SMOKE_TESTS.md](../SMOKE_TESTS.md)），由用户实测或明确授权后再执行对应设备命令。
3. **版本发布**：达到发版节点时按 [DEV-ENV.md](DEV-ENV.md) 更新 `CHANGELOG.md` 与 `app/build.gradle.kts` 版本号，构建签名 release APK 并挂载至 GitHub Release；除非用户明确指示跳过人工端到端测试直接发版，否则不跨过验收步骤。
