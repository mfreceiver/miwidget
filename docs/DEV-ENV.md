# miwidget 开发环境、版本依赖与发版基线

> 参照 dshdroid（`<dshdroid-repo>`）既有基线形成；本机已有 Android 构建环境
> （JDK 25、`<android-sdk>`、AVD `dshdroid`），直接复用。

## 开发环境（本机实测 2026-11-07）

| 项 | 值 |
| --- | --- |
| JDK | OpenJDK 25.0.4.1（Ubuntu） |
| Android SDK | `<android-sdk>`（local.properties 指向，勿进 git） |
| 模拟器 AVD | `dshdroid`（复用现有） |
| 构建 | `bash scripts/check.sh`（门禁全检） / `./gradlew assembleDebug` / `assembleRelease` |
| 本地配置模板 | 复制 [../local.properties.example](../local.properties.example) 为 `local.properties` 后填写（勿入库） |

## 版本基线（以 gradle/libs.versions.toml 与 app/build.gradle.kts 为准）

| 依赖 | 版本 | 备注 |
| --- | --- | --- |
| Gradle | 9.9.4 | 使用仓库 Wrapper |
| AGP | 9.5.3 | 使用新 DSL 和内置 Kotlin，`:core` 仍用 Kotlin JVM 插件 |
| Kotlin | 2.5.0 | `:core` 与 `:app` 均已开启 `allWarningsAsErrors` |
| compileSdk / minSdk / targetSdk | 37.2 / 31 / 34 | Android 12+（MIUI / HyperOS） |
| AndroidX Core KTX / Lifecycle Runtime KTX | 1.20.0 / 2.11.1 | Lifecycle 通过依赖约束对齐 |
| Glance | 1.2.0 | `glance-appwidget` |
| Activity Compose | 1.13.1 | 配置页与详情弹窗 |
| Jetpack Compose BOM | 2026.12.00 | 用于 `MainActivity` 配置页与 `DetailActivity` 详情弹窗，桌面组件仍为纯 Glance |
| DataStore Preferences | 1.3.0 | 本地持久化配置与 `UiState` |
| kotlinx-coroutines | 1.11.0 | 协程并发与测试 |
| kotlinx-serialization-json | 1.13.0 | 配置与接口 JSON 编解码 |
| OkHttp / MockWebServer | 5.5.1 | chelaile / gpt-relay 请求 |
| WorkManager | 2.12.0 | 仅作 Glance widget session 运行时依赖与 DB 兼容保留，业务不使用 Worker |

AES/MD5 直接使用 JDK `javax.crypto` / `MessageDigest`，不引入第三方加密库。

## 权限清单（AndroidManifest）

- `INTERNET` / `ACCESS_NETWORK_STATE`
- `RECEIVE_BOOT_COMPLETED`（开机 / 时区变化后重排闹钟）
- `POST_NOTIFICATIONS`（Android 13+ 到站关注通知；拒绝后弹窗引导跳系统设置，不绕过权限）
- `FOREGROUND_SERVICE` / `FOREGROUND_SERVICE_DATA_SYNC`（公交前台轮询关注）
- ~~`SCHEDULE_EXACT_ALARM`~~ —— 2026-11-30 起移除：联网 / 重绘只用非精确闹钟，不再申请精确闹钟权限

## 凭据与机密

- chelaile 签名 salt / AES key：源码公开常量，但经 `local.properties` → `BuildConfig`
  注入，仓库内不明文复述。
- gpt-relay observer token（grpo-）：App 配置页输入存本地 DataStore，不进 git；
- 签名密钥（release keystore）：`~/.android/` 下生成，构建 release 时由环境变量或 Gradle property 提供 `MIW_KEYSTORE`、`MIW_KEYSTORE_PASSWORD`、`MIW_KEY_ALIAS`、`MIW_KEY_PASSWORD`（不进 git，也不从 `local.properties` 读取）。

## 发版流程（沿用 dshdroid 习惯）

1. 语义化版本（SemVer），0.x 为开发期；
2. 根目录 `CHANGELOG.md`（Keep a Changelog 格式），每次发版一段；
3. release 流程：
   1. 更新 CHANGELOG 与版本号（`app/build.gradle.kts` versionName/versionCode）；
   2. `./gradlew assembleRelease` 出签名 APK；
   3. APK 仅本地归档到 `apk/miwidget-<version>.apk`（`.gitignore` 已忽略 `apk/`）；**APK 一律不入 git**——不入库、不 `git add -f`、不刷新入库版 `latest.apk`（2026-11-12 已用 git-filter-repo 清除历史入库 APK 并 force push，勿再引入）；
   4. `adb install -r` 真机安装，按 [TODO.md](TODO.md) 当前批次验收项走查；
   5. 提交并打 tag `v<version>`，`git push origin main --tags`（仓库已于 2026-12 迁移至 GitHub `mfreceiver/miwidget`，单提交无旧历史，推送须使用 noreply 邮箱 `16054496+mfreceiver@users.noreply.github.com`）；
   6. **建 GitHub Release（`github.com/mfreceiver/miwidget`，必须显式创建，push tag 不会自动生成）**：
      - 从唯一的变更事实生成并审阅正文：`python3 scripts/release_notes.py v<version> > /tmp/miwidget-release-notes.md`；核对版本、制品来源及升级事项，缺失或占位内容须先补全。
      - 使用 `gh release create v<version> apk/miwidget-<version>.apk --title "v<version>" --notes-file /tmp/miwidget-release-notes.md`（复用本机 `gh auth` 登录态）；
      - **发布产物只经 GitHub Release 附件分发，仓库内不出现任何 APK**；
      - 完成后核对 Releases 页面 tag + 附件齐全。
4. 侧载分发即 Release 页下载 / adb / 文件传输，无商店流程。

## git 纪律

- `local.properties`、`*.apk`（任何位置，包括 `apk/` 归档目录）、keystore 不进 git（.gitignore 覆盖 `apk/`，禁止 `git add -f`）；
- TODO 条目完成即删（见 [TODO.md](TODO.md) 头注），历史看 git log 与 CHANGELOG。
