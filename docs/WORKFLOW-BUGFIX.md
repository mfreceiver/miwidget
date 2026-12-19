# Bug 修复工作流（Bugfix Workflow）

> 适用范围：修复逻辑缺陷、并发竞态、协议/配置解析异常、通知生命周期残留、UI 状态回退与门禁/构建问题。  
> 强制遵循“先复现、再修复、严控熔断”纪律（见 [../AGENTS.md](../AGENTS.md)）。

---

## 1. 定性与定位（先查契约，不猜代码）

1. **界定故障所属层级与既定契约**：
   - 协议/解析/解密/HTTP 错类：查 `:core` 及 [数据源规格-额度查询.md](数据源规格-额度查询.md)、`ChelaileClient.kt`；
   - 配置/持久化/损坏覆写：查 `config` 与 [../DECISIONS.md](../DECISIONS.md) ADR-07；
   - 状态协调/前台服务/通知生命周期/退避计时：查 `work`（`ExperienceEngine`、`BusTrackingEngine`、`BusTrackingService`、`BusTrackingNotifications`）；
   - 状态镜像与投影展示：查 `data`（`ResourceState.mirror()`、`Projection`、`WaitLabels`）与 [../ARCHITECTURE.md](../ARCHITECTURE.md)；
   - 门禁/依赖校验/Lint/Build：查 `scripts/check_lib.py`、`scripts/check_test.py`、`app/build.gradle.kts`。
2. **只读核查上下文**：追踪完整调用链，确认究竟是“实现偏离文档契约”，还是“文档表述本身存在歧义或遗漏边界”（如阶段三曾出现的 `pools.<pool>.display_name`、阶段四的 `config -> data/work` 约束）。

---

## 2. 先写失败复现单测（Red First）

1. **编写最小、稳定可复现的单元测试**：
   - 必须先验证该测试**在修复前稳定失败**，禁止口头推演后直接改实现再补测试。
   - **并发/异步竞态 Bug**：使用 `CompletableDeferred`、挂起回调钩子（`beforeUpdate` / 注入执行器）与协程 `runTest` 控制确定性交错顺序，禁止用 `Thread.sleep` 制造假稳定。
   - **协程取消 Bug**：用显式 `started.await()` 确保子协程进入 `try` / 挂起体内部后再触发 `cancel()`，防止协程尚未启动就被跳过逻辑分支。
   - **DataStore 损坏/格式 Bug**：在 JVM `PreferenceDataStoreFactory` 真实落盘环境下验证异常抛出及磁盘原始键值未被覆写；持续订阅场景验证不向无保护作用域抛出异常且内容修复后可自愈恢复。
   - **门禁/脚本 Bug**：在 [../scripts/check_test.py](../scripts/check_test.py) 通过 `TemporaryDirectory()` 构造最小 Kotlin/Java 样本并用 `check_main(..., root=tmp)` 验证真实命令退出码。
2. 运行对应单个测试任务（如 `./gradlew :app:testDebugUnitTest --tests ...` 或 `python3 -m unittest ...`）确认稳定红灯。

---

## 3. 最小根因修复与同类排查

1. **围绕根因做最小、清晰修复**：
   - 优先复用既有基础设施（如 `:core` `StrictJson`、`RetryBackoff.runSuspendCatching`、`DebugLog` 单锁/`truncateUtf8`），不复制两套相同校验或补丁代码。
   - 涉及多分支同类路径时顺手同修：例如修复 `ExperienceEngine.runQuota` 时间起点时核对 `runBus`；修复 `QuotaDisplaySettings` JSON 解析时核对同文件其他键；修复日志截断时同时检查 `brief()` 与 `truncateUtf8()`。
   - 若涉及 Android `isMinifyEnabled = true` 才出现的 release 专属问题（如序列化器被 R8 裁剪），同步修正 `app/proguard-rules.pro` 并补充保留规则注释。
2. **严格执行两轮失败熔断**：
   - 同一 Bug 连续修改并验证失败 **2 轮**后，**立即停止继续打补丁**；
   - 退回重新核对编译器语义/并发时序/底层库行为，或切换更高/不同模型视角（如利用同版本编译器实测或顾问裁决）找清根因后再动代码。

---

## 4. 全量门禁、文档补洞与收尾

1. **验证复现测试转绿并跑通全门禁**：
   ```bash
   git diff --check && bash scripts/check.sh
   ```
   - 确认 `:core:test`、`:app:testDebugUnitTest` 全部 0 失败 0 跳过；Lint 0 error 且无新增基线外告警（如顺带消除了基线内告警需同步更新 [../scripts/lint-baseline.json](../scripts/lint-baseline.json)）。
2. **修复契约偏差**：
   - 若根因包含规范歧义或隐含前提缺失，同步更新 [../DECISIONS.md](../DECISIONS.md) 或 [../ARCHITECTURE.md](../ARCHITECTURE.md)。
   - 若 Bug 涉及桌面小组件显示、权限弹窗、前台通知栏或系统回调（如 `onDestroy` / `onTimeout`），在 [../SMOKE_TESTS.md](../SMOKE_TESTS.md) 核对/补充对应人工冒烟条目。
3. **交付与真机约束**：
   - 不擅自操作共享模拟器 `dshdroid`（`emulator-5554`）；若修复无法在纯 JVM 完全闭合验证（如 MIUI/HyperOS 桌面重绘、系统通知渠道状态），在回复中如实列明“需在真机/模拟器确认的项”，由用户决定后续验证或发版安排。
