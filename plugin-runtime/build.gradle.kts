import groovy.json.JsonSlurper
import org.gradle.api.DefaultTask
import org.gradle.api.file.DirectoryProperty
import org.gradle.api.file.RegularFileProperty
import org.gradle.api.tasks.InputFile
import org.gradle.api.tasks.OutputDirectory
import org.gradle.api.tasks.TaskAction
import org.gradle.api.tasks.UntrackedTask
import org.jetbrains.kotlin.gradle.dsl.JvmTarget
import java.net.URI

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

/**
 * Android 和桌面端共用同一份代理配置。执行时才读环境变量，避免把明文作为 Gradle
 * 任务输入保存到配置缓存和执行历史。每次检查环境，值不变时不改写源码。
 */
@UntrackedTask(because = "构建凭据只在任务执行时读取，不缓存生成任务")
abstract class GenerateDandanplayConfigTask : DefaultTask() {
    @get:OutputDirectory
    abstract val outputDir: DirectoryProperty

    @TaskAction
    fun generate() {
        val url = System.getenv("PLUGSCAPE_DANDANPLAY_BASE_URL").orEmpty().trim()
        val headersJson = System.getenv("PLUGSCAPE_DANDANPLAY_HEADERS").orEmpty().trim()
        check(url.isEmpty() == headersJson.isEmpty()) {
            "请同时配置 PLUGSCAPE_DANDANPLAY_BASE_URL 和 PLUGSCAPE_DANDANPLAY_HEADERS，无需请求头时请填 {}。"
        }
        val baseUrl = if (url.isEmpty()) "" else validateUrl(url)
        val headers = if (headersJson.isEmpty()) emptyMap() else parseHeaders(headersJson)
        val source = buildString {
            appendLine("package com.muedsa.plugscape.plugin.runtime.content")
            appendLine()
            appendLine("internal object DandanplayBuildConfig {")
            // 使用普通属性，切换环境时只更新配置类，避免把地址内联进各调用点。
            appendLine("    val baseUrl: String = ${literal(baseUrl)}")
            appendLine("    val headers: Map<String, String> = mapOf(")
            for ((name, value) in headers) {
                appendLine("        ${literal(name)} to ${literal(value)},")
            }
            appendLine("    )")
            appendLine("}")
        }
        val file = outputDir.file("com/muedsa/plugscape/plugin/runtime/content/DandanplayBuildConfig.kt").get().asFile
        if (!file.isFile || file.readText() != source) {
            file.parentFile.mkdirs()
            file.writeText(source)
        }
    }

    private fun validateUrl(url: String): String {
        // 路径允许代理前缀。查询参数由请求单独提供，避免把认证信息混入 URL。
        val message = "PLUGSCAPE_DANDANPLAY_BASE_URL 必须是 HTTPS 基础地址，不能含账号、查询参数或片段。"
        val uri = try {
            URI(url)
        } catch (_: java.net.URISyntaxException) {
            // URI 和 JSON 解析异常可能附带完整输入，构建日志只给出变量名和规则。
            throw GradleException(message)
        }
        check(uri.scheme.equals("https", ignoreCase = true) && !uri.host.isNullOrBlank() &&
            uri.rawUserInfo == null && uri.rawQuery == null && uri.rawFragment == null &&
            (uri.port == -1 || uri.port in 1..65535)) { message }
        return uri.toASCIIString().trimEnd('/')
    }

    private fun parseHeaders(json: String): Map<String, String> {
        val message = "PLUGSCAPE_DANDANPLAY_HEADERS 必须是请求头名称到字符串值的 JSON 对象。"
        val parsed = try {
            JsonSlurper().parseText(json)
        } catch (_: Exception) {
            throw GradleException(message)
        }
        check(parsed is Map<*, *>) { message }
        val names = mutableSetOf<String>()
        val token = Regex("[a-zA-Z0-9!#$%&'*+.^_`|~-]+")
        return buildMap {
            for ((name, value) in parsed) {
                check(name is String && value is String) { message }
                // HTTP 头名称不区分大小写。阻止换行注入与对连接目标、报文分帧的覆盖。
                check(token.matches(name) && names.add(name.lowercase()) &&
                    name.lowercase() !in setOf("host", "content-length", "transfer-encoding", "connection") &&
                    value.all { it == '\t' || it in ' '..'~' }) {
                    "PLUGSCAPE_DANDANPLAY_HEADERS 含无效、重复或受限的请求头。"
                }
                put(name, value)
            }
        }
    }

    // 配置是数据。引号、反斜线、制表符和美元符号都必须按 Kotlin 字符串字面量转义。
    private fun literal(value: String): String =
        "\"" + value.replace("\\", "\\\\").replace("\"", "\\\"").replace("\t", "\\t").replace("$", "\\$") + "\""
}

val generateDandanplayConfig = tasks.register<GenerateDandanplayConfigTask>("generateDandanplayConfig") {
    group = "build"
    description = "从当前构建环境生成宿主弹弹play代理配置"
    outputDir.set(layout.buildDirectory.dir("generated/dandanplay"))
}

kotlin {
    jvm {
        compilerOptions {
            jvmTarget.set(JvmTarget.JVM_11)
        }
    }
    android {
        namespace = "com.muedsa.plugscape.plugin.runtime"
        compileSdk {
            version = release(libs.versions.android.compileSdk.get().toInt()) {
                minorApiLevel = libs.versions.android.compileSdkMinor.get().toInt()
            }
        }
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
            kotlin.srcDir(generateDandanplayConfig)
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
