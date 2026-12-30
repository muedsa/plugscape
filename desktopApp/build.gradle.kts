import org.jetbrains.compose.desktop.application.dsl.TargetFormat
import org.jetbrains.compose.desktop.application.tasks.AbstractJLinkTask
import org.jetbrains.kotlin.gradle.dsl.JvmTarget
import java.util.Properties

plugins {
    alias(libs.plugins.kotlinJvm)
    alias(libs.plugins.composeMultiplatform)
    alias(libs.plugins.composeCompiler)
}

kotlin {
    compilerOptions {
        jvmTarget.set(JvmTarget.JVM_11)
    }
}

java {
    sourceCompatibility = JavaVersion.VERSION_11
    targetCompatibility = JavaVersion.VERSION_11
}

dependencies {
    implementation(project(":ui"))
    implementation(project(":core"))
    implementation(project(":plugin-api"))
    implementation(project(":player"))
    implementation(project(":plugin-runtime"))

    implementation(libs.sqldelight.sqliteDriver)
    implementation(libs.jna.platform)
    implementation(libs.kermit)

    // Compose 1.13 的桌面 UI 已包含各平台运行库，打包时由插件筛出当前平台的原生文件。
    implementation(libs.compose.runtime)
    implementation(libs.compose.ui)
    implementation(libs.kotlinx.coroutines.swing)

    implementation(libs.compose.components.resources)

    implementation(libs.okio)
    implementation(libs.ktor.client.core)

    testImplementation(libs.kotlin.test)
}

compose.resources {
    packageOfResClass = "com.muedsa.plugscape.desktop.resources"
}

val isWindows = System.getProperty("os.name").startsWith("Windows", ignoreCase = true)
val isX64 = System.getProperty("os.arch").lowercase() in setOf("amd64", "x86_64")
val desktopResources = layout.buildDirectory.dir("generated/desktopAppResources")
val appVersion = providers.gradleProperty("plugscape.appVersion").get()

// 开发运行和安装包从同一资源读取版本，避免打包元数据与更新检查使用不同值。
tasks.processResources {
    val versionProperties = mapOf("appVersion" to appVersion)
    inputs.properties(versionProperties)
    filesMatching("plugscape-version.properties") { expand(versionProperties) }
}

if (isWindows) {
    val mpvResources = tasks.register<Sync>("prepareWindowsMpvResources") {
        check(isX64) { "Windows 桌面分发目前只支持 x64，请使用 x64 JDK 构建和运行。" }
        // 保存固定版本的原生库，GitHub 日构建清理后仍能从源码打包。
        from(zipTree(layout.projectDirectory.file("packaging/mpv/windows-x64.zip")))
        from("packaging/mpv") {
            include("NOTICE.txt", "licenses/**")
        }
        // LGPL 3.0 引用了 GPL 3.0 正文，随动态库一并提供。
        from(rootProject.layout.projectDirectory.file("LICENSE")) {
            into("licenses")
            rename { "GPL-3.0.txt" }
        }
        into(desktopResources.map { it.dir("windows-x64/mpv") })
    }
    val heifResources = tasks.register<Sync>("prepareWindowsHeifResources") {
        // 保持解码器和播放组件各自的 DLL 搜索目录，更新其中一组时不会覆盖另一组。
        from(zipTree(layout.projectDirectory.file("packaging/heif/windows-x64.zip")))
        from("packaging/heif") {
            include("NOTICE.txt", "licenses/**")
        }
        into(desktopResources.map { it.dir("windows-x64/heif") })
    }
    // Compose 为开发运行、应用目录和安装包使用同一个资源准备任务。
    tasks.matching { it.name == "prepareAppResources" }.configureEach {
        dependsOn(mpvResources, heifResources)
    }
}

// Compose 会移除镜像中的 java 命令。直接检查 jlink 生成的模块清单，
// 避免构建机完整 JDK 的字符集支持掩盖安装包缺少 Big5 的问题。
tasks.withType<AbstractJLinkTask>().configureEach {
    val releaseFile = destinationDir.file("release")
    doLast {
        val metadata = Properties()
        releaseFile.get().asFile.inputStream().use { metadata.load(it) }
        val imageModules = metadata.getProperty("MODULES").orEmpty().trim('"').split(' ')
        check("jdk.charsets" in imageModules) {
            "桌面运行镜像缺少 jdk.charsets，插件无法使用 Big5 编解码。"
        }
    }
}

compose.desktop {
    application {
        mainClass = "com.muedsa.plugscape.MainKt"

        // JNA 通过反射绑定 libmpv 和 libheif 的结构体与函数，桌面 Release 保留完整依赖。
        buildTypes.release.proguard.isEnabled.set(false)

        jvmArgs += listOf(
            // 如果在部分 Linux 桌面遇到画面撕裂或透明窗口异常，可指定 OpenGL 渲染模式
            // "-Dskiko.renderApi=OPENGL",
            // 提升高分屏（HiDPI / 2K / 4K）下的视频与 UI 缩放清晰度
            "-Dsun.java2d.uiScale.enabled=true"
        )

        nativeDistributions {
            targetFormats(TargetFormat.Dmg, TargetFormat.Msi, TargetFormat.Exe, TargetFormat.Deb)
            packageName = "Plugscape"
            packageVersion = appVersion
            vendor = "MUEDSA"
            if (isWindows) appResourcesRootDir.set(desktopResources)
            // Big5 由 jdk.charsets 提供。插件按名称动态选择编码，静态依赖分析无法推断此模块。
            modules("jdk.httpserver", "java.net.http", "java.sql", "java.logging", "jdk.unsupported", "jdk.charsets")

            // Linux 安装包和 Compose 窗口共用 PNG，其他安装包使用平台的多尺寸图标。
            linux {
                packageName = "plugscape"
                menuGroup = "AudioVideo;Video;Player;"
                appCategory = "video"
                iconFile.set(project.file("src/main/composeResources/drawable/plugscape_icon.png"))
            }
            windows {
                upgradeUuid = "c8b9474c-262f-5990-adfd-104ed6e5b0c3"
                menuGroup = "PlugScape"
                dirChooser = true
                shortcut = true
                menu = true
                iconFile.set(project.file("packaging/icons/plugscape.ico"))
            }
            macOS {
                bundleID = "com.muedsa.plugscape"
                dockName = "PlugScape"
                iconFile.set(project.file("packaging/icons/plugscape.icns"))
            }
        }
    }
}
