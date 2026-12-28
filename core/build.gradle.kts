import org.gradle.api.artifacts.component.ProjectComponentIdentifier
import java.util.zip.ZipFile

plugins {
    alias(libs.plugins.kotlin.jvm)
    alias(libs.plugins.kotlin.serialization)
}

kotlin {
    compilerOptions {
        allWarningsAsErrors.set(true)
    }
}

// 纯 Kotlin JVM 模块：chelaile / quota 客户端（TODO #2/#3），禁止 Android 依赖。
dependencies {
    implementation(libs.kotlinx.coroutines.core)
    implementation(libs.kotlinx.serialization.json)
    implementation(libs.okhttp)

    testImplementation(libs.junit)
    testImplementation(libs.kotlinx.coroutines.test)
    testImplementation(libs.mockwebserver)
}

val coreProjectExtensions = extensions

tasks.register("verifyPureJvm") {
    val targetCfgNames = listOf("compileClasspath", "runtimeClasspath", "testCompileClasspath", "testRuntimeClasspath")
    inputs.files(targetCfgNames.map { configurations.named(it) })
    doLast {
        val forbiddenPlugins = listOf(
            "com.android.application",
            "com.android.library",
            "com.android.base",
            "com.android.kotlin.multiplatform.library",
            "com.android.test",
            "com.android.dynamic-feature",
            "org.jetbrains.kotlin.android",
        )
        if (coreProjectExtensions.findByName("android") != null || forbiddenPlugins.any { plugins.hasPlugin(it) }) {
            throw GradleException(":core must remain pure JVM (Android plugin/extension detected)")
        }
        val forbiddenPrefixes = listOf("androidx.", "com.android.", "com.google.android.")
        val badCoords = mutableListOf<String>()
        val badClasses = mutableListOf<String>()
        val forbiddenPkgPrefixes = listOf("android/", "androidx/", "com/android/", "com/google/android/")

        for (cfgName in targetCfgNames) {
            val cfg = configurations.getByName(cfgName)
            val rootId = cfg.incoming.resolutionResult.root.id
            for (comp in cfg.incoming.resolutionResult.allComponents) {
                val id = comp.id
                if (id is ProjectComponentIdentifier && id != rootId) {
                    badCoords += "$cfgName -> project ${id.build.buildPath}:${id.projectPath}"
                }
                val mv = comp.moduleVersion
                if (mv != null) {
                    val coord = "${mv.group}:${mv.name}"
                    if (forbiddenPrefixes.any { coord.startsWith(it) } || coord.startsWith("android:")) {
                        badCoords += "$cfgName -> $coord"
                    }
                }
            }
            for (file in cfg.files) {
                if (file.isFile && file.name.endsWith(".aar", ignoreCase = true)) {
                    badClasses += "$cfgName -> forbidden .aar artifact ${file.name}"
                } else if (file.isDirectory) {
                    file.walkTopDown()
                        .filter { it.isFile && it.name.endsWith(".class") }
                        .forEach { cls ->
                            val rel = cls.relativeTo(file).invariantSeparatorsPath
                            if (forbiddenPkgPrefixes.any { rel.startsWith(it) }) {
                                badClasses += "$cfgName (${file.name}) -> $rel"
                            }
                        }
                } else if (file.isFile && (file.name.endsWith(".jar", ignoreCase = true) || file.name.endsWith(".zip", ignoreCase = true))) {
                    ZipFile(file).use { zip ->
                        val entries = zip.entries()
                        while (entries.hasMoreElements()) {
                            val rawName = entries.nextElement().name
                            if (!rawName.endsWith(".class")) continue
                            val normalized = rawName.removePrefix("META-INF/versions/")
                                .let { if (it != rawName) it.substringAfter('/', "") else rawName }
                            if (forbiddenPkgPrefixes.any { normalized.startsWith(it) }) {
                                badClasses += "$cfgName (${file.name}) -> $rawName"
                            }
                        }
                    }
                }
            }
        }
        val allBad = (badCoords + badClasses).distinct()
        if (allBad.isNotEmpty()) {
            throw GradleException(":core resolved forbidden Android dependencies or classes:\n" + allBad.joinToString("\n"))
        }
    }
}

val pitestTool: Configuration = configurations.create("pitestTool")

dependencies {
    pitestTool("org.pitest:pitest-command-line:1.17.1")
}

// 非门禁试点：按需运行 `./gradlew :core:pitest` 对纯 JVM `:core` 执行变异测试。
tasks.register<JavaExec>("pitest") {
    group = "verification"
    description = "Run PIT mutation testing pilot for :core (non-gating)."
    dependsOn("testClasses")
    mainClass.set("org.pitest.mutationtest.commandline.MutationCoverageReport")
    val reportDir = layout.buildDirectory.dir("reports/pitest")
    val mainClassesDirs = sourceSets.main.get().output.classesDirs.files
    val fullClasspath = files(
        pitestTool,
        sourceSets.main.get().output.classesDirs,
        sourceSets.test.get().output.classesDirs,
        sourceSets.test.get().runtimeClasspath,
    )
    classpath = fullClasspath
    doFirst {
        val reportOut = reportDir.get().asFile
        reportOut.mkdirs()
        args(
            "--reportDir", reportOut.absolutePath,
            "--mutableCodePaths", mainClassesDirs.joinToString(",") { it.absolutePath },
            "--targetClasses", "com.mar.miwidget.client.chelaile.*,com.mar.miwidget.client.quota.*",
            "--targetTests", "com.mar.miwidget.client.*",
            "--excludedClasses", "com.mar.miwidget.client.**.*serializer*,*Test,*Test$*,*TestKt,*TestKt$*",
            "--sourceDirs", file("src/main/kotlin").absolutePath,
            "--outputFormats", "HTML,XML",
            "--threads", "2",
            "--mutators", "DEFAULTS",
            "--verbose", "false",
        )
    }
}
