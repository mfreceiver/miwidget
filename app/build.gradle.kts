import java.util.Properties

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.kotlin.serialization)
}

// ── Release 签名（与 dshdroid 同一套路）──────────────────────────────
// 跨应用统一 key：~/.android/app-release-shared.keystore（alias=release），
// 凭据在 pass android/release-shared/*，由构建发起方经环境变量传入（不进仓库 / 不进
// gradle.properties）。四项齐全且 keystore 文件存在才注册 release 签名；否则 release
// 构建在打包前 fail-loud（绝不产出未签名 APK，也绝不回落 debug key——debug 签名的
// release 包无法覆盖安装旧统一 key 版本）。Debug 构建不需要任何凭据。
fun envSecret(name: String) = providers.environmentVariable(name).orElse(providers.gradleProperty(name))
fun present(p: org.gradle.api.provider.Provider<String>) = p.map { it.isNotBlank() }.getOrElse(false)

val relKeystore = envSecret("MIW_KEYSTORE")
val relStorePassword = envSecret("MIW_KEYSTORE_PASSWORD")
val relKeyAlias = envSecret("MIW_KEY_ALIAS")
val relKeyPassword = envSecret("MIW_KEY_PASSWORD")
val releaseSigningReady = present(relKeystore) && present(relStorePassword) &&
    present(relKeyAlias) && present(relKeyPassword) &&
    relKeystore.map { it.isNotBlank() && file(it).isFile }.getOrElse(false)

android {
    namespace = "com.mar.miwidget"
    compileSdk { version = release(37) { minorApiLevel = 2 } }

    // 密钥经 local.properties → BuildConfig 注入，不进 git（TODO salt/key 注入）。
    buildFeatures { buildConfig = true }

    val localProps = Properties().apply {
        rootProject.file("local.properties").takeIf { it.exists() }?.inputStream()?.use { load(it) }
    }
    fun secret(name: String): String =
        (localProps.getProperty(name) ?: "").replace("\\", "\\\\").replace("\"", "\\\"")


    defaultConfig {
        applicationId = "dev.mar.miwidget"
        minSdk = 31
        targetSdk = 34
        versionCode = 38
        versionName = "0.14.5"

        // 通信盐值经 local.properties 注入（不入库）。额度凭证无内置种子，全部由用户在设置页录入。
        buildConfigField("String", "CHELAILE_SALT", "\"${secret("miwidget.chelaileSalt")}\"")
        buildConfigField("String", "CHELAILE_SALT_KEY", "\"${secret("miwidget.chelaileSaltKey")}\"")
    }

    buildTypes {
        release {
            // 体积精简：minify + shrinkResources（proguard-rules.pro 保留序列化/receiver）
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            // 个人发版：跨应用统一 release key（见上方签名块）；凭据缺失时下方门禁直接失败
            if (releaseSigningReady) {
                signingConfig = signingConfigs.create("release") {
                    storeFile = file(relKeystore.get())
                    storePassword = relStorePassword.get()
                    keyAlias = relKeyAlias.get()
                    keyPassword = relKeyPassword.get()
                }
            }
            // 只出 arm64-v8a（真机）；模拟器用 debug 产物
            ndk { abiFilters += "arm64-v8a" }
            // 资源语言仅保留中/英
            androidResources { localeFilters += listOf("zh", "en") }
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    kotlin {
        compilerOptions {
            jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)
            allWarningsAsErrors.set(true)
        }
    }

    // DebugLog/Log 在单测里不跑真机：Log.* 返回默认值而非抛异常
    testOptions {
        unitTests.isReturnDefaultValues = true
    }
}

dependencies {
    implementation(project(":core"))
    constraints {
        implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.11.1") {
            because("Match the runtime Lifecycle version so lint does not load incompatible 2.6.2 checks")
        }
    }

    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.datastore.preferences)
    implementation(libs.androidx.glance.appwidget)
    implementation(libs.androidx.glance.material)
    // Glance uses WorkManager for widget sessions. Keep the runtime and DB schema compatible with installed releases.
    implementation(libs.androidx.work.runtime.ktx)
    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.kotlinx.serialization.json)
    implementation(libs.okhttp)

    // Compose UI（用于 MainActivity 配置页与 DetailActivity 详情弹窗，桌面小组件仍纯 Glance）
    implementation(platform(libs.compose.bom))
    implementation(libs.androidx.activity.compose)
    implementation(libs.compose.material3)
    implementation(libs.compose.icons.core)
    implementation(libs.compose.foundation)

    testImplementation(libs.junit)
    testImplementation(libs.kotlinx.coroutines.test)
}

// 凭据缺失时 release 打包任务 fail-loud（不产未签名产物，不回落 debug key）
if (!releaseSigningReady) {
    tasks.matching {
        it.name == "packageRelease" || it.name == "validateSigningRelease" || it.name == "assembleRelease" ||
            it.name == "packageReleaseBundle" || it.name == "bundleRelease"
    }.configureEach {
        doFirst {
            throw GradleException(
                "Release signing is not configured: miwidget release uses the shared release key " +
                    "(~/.android/app-release-shared.keystore, alias=release). Provide MIW_KEYSTORE, " +
                    "MIW_KEYSTORE_PASSWORD, MIW_KEY_ALIAS and MIW_KEY_PASSWORD (from " +
                    "pass android/release-shared/*) and make sure the keystore file exists. " +
                    "Debug builds need none of this.",
            )
        }
    }
}
