import org.gradle.api.DefaultTask
import org.gradle.api.file.DirectoryProperty
import org.gradle.api.file.RegularFileProperty
import org.gradle.api.tasks.InputFile
import org.gradle.api.tasks.OutputDirectory
import org.gradle.api.tasks.TaskAction
import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    alias(libs.plugins.kotlinMultiplatform)
    alias(libs.plugins.androidMultiplatformLibrary)
    alias(libs.plugins.kotlinSerialization)
    alias(libs.plugins.sqldelight)
}

/**
 * 把 sdk/dist/index.js 嵌成 Kotlin 常量，保证 App 内注入的 SDK 与 npm 包是同一份文件。
 * 构建前需先执行 `pnpm -C sdk build`。
 */
abstract class GenerateSdkSourceTask : DefaultTask() {

    @get:InputFile
    abstract val sdkFile: RegularFileProperty

    @get:OutputDirectory
    abstract val outputDir: DirectoryProperty

    @TaskAction
    fun generate() {
        val source = sdkFile.get().asFile
        check(source.isFile) {
            "Missing ${source.absolutePath}. Run 'pnpm -C sdk build' before building :plugin-runtime."
        }
        val text = source.readText()
        check(!text.contains("\"\"\"")) { "SDK source must not contain triple quotes" }
        val escaped = text.replace("$", "\${'$'}")
        val output = outputDir.get()
            .file("com/muedsa/plugscape/plugin/runtime/SdkSource.kt")
            .asFile
        output.parentFile.mkdirs()
        output.writeText(
            buildString {
                appendLine("package com.muedsa.plugscape.plugin.runtime")
                appendLine()
                appendLine("internal const val SDK_SOURCE: String = \"\"\"")
                appendLine(escaped)
                appendLine("\"\"\"")
            },
        )
    }
}

val generateSdkSource = tasks.register<GenerateSdkSourceTask>("generateSdkSource") {
    group = "build"
    description = "Embed sdk/dist/index.js into SdkSource.kt"
    sdkFile.set(rootProject.layout.projectDirectory.file("sdk/dist/index.js"))
    outputDir.set(layout.buildDirectory.dir("generated/sdk"))
}

kotlin {
    jvm {
        compilerOptions {
            jvmTarget.set(JvmTarget.JVM_11)
        }
    }
    android {
        namespace = "com.muedsa.plugscape.plugin.runtime"
        compileSdk = libs.versions.android.compileSdk.get().toInt()
        minSdk = libs.versions.android.minSdk.get().toInt()
        withHostTest {}
        compilerOptions {
            jvmTarget = JvmTarget.JVM_11
        }
    }
    sourceSets {
        // Android 与 JVM 共用同一份 JDK 实现（java.util.zip / MessageDigest）。
        // 用共享源码目录而不是自定义 source set，避免 KMP 层级模板警告。
        jvmMain {
            kotlin.srcDir("src/jvmAndroidShared/kotlin")
        }
        androidMain {
            kotlin.srcDir("src/jvmAndroidShared/kotlin")
        }

        commonMain {
            kotlin.srcDir(generateSdkSource)
        }
        commonMain.dependencies {
            api(project(":plugin-api"))
            api(project(":core"))
            implementation(libs.vibe.js.core)
            implementation(libs.vibe.js.host)
            implementation(libs.kotlinx.coroutines.core)
            implementation(libs.kotlinx.serialization.json)
            implementation(libs.ktor.client.core)
            implementation(libs.ktor.client.websockets)
            implementation(libs.okio)
            implementation(libs.sqldelight.runtime)
            implementation(libs.sqldelight.coroutines)
            implementation(libs.kermit)
        }
        androidMain.dependencies {
            // Android 7–8 等缺少 ChaCha20-Poly1305 的设备仅在调用该算法时使用独立的提供者。
            implementation(libs.conscrypt.android)
            implementation(libs.ktor.client.okhttp)
            implementation(libs.ktor.client.cio)
            implementation(libs.jsoup)
            implementation(libs.brotli.decoder)
            implementation(libs.protobuf.java)
        }
        jvmMain.dependencies {
            implementation(libs.ktor.client.okhttp)
            implementation(libs.ktor.client.cio)
            implementation(libs.jsoup)
            implementation(libs.brotli.decoder)
            implementation(libs.protobuf.java)
        }
        commonTest.dependencies {
            implementation(libs.kotlin.test)
            implementation(libs.kotlinx.coroutines.test)
            implementation(libs.ktor.client.mock)
        }
        jvmTest.dependencies {
            implementation(libs.kotlin.test)
            implementation(libs.sqldelight.sqliteDriver)
            implementation(libs.ktor.server.cio)
            implementation(libs.ktor.server.websockets)
        }
    }
}

sqldelight {
    databases {
        create("PluginDatabase") {
            packageName.set("com.muedsa.plugscape.plugin.runtime.db")
        }
    }
}

tasks.named<Test>("jvmTest") {
    val example = rootProject.layout.projectDirectory.dir("examples/simple")
    inputs.files(example.file("dist/simple.zip"))
}
