import org.jetbrains.compose.desktop.application.dsl.TargetFormat
import org.jetbrains.kotlin.gradle.dsl.JvmTarget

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

    implementation(compose.desktop.currentOs)
    implementation(libs.kotlinx.coroutines.swing)

    implementation(libs.compose.components.resources)
    implementation(libs.compose.uiToolingPreview)

    implementation(libs.okio)
    implementation(libs.ktor.client.core)
}

compose.resources {
    packageOfResClass = "com.muedsa.plugscape.desktop.resources"
}

compose.desktop {
    application {
        mainClass = "com.muedsa.plugscape.MainKt"

        // JNA 会通过反射创建本地类型并调用 VLCJ 回调，桌面 Release 需要保留完整依赖。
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
            packageVersion = "1.0.0"
            // 运行镜像需要支持 SQLDelight 的 JDBC 数据库和桌面的文件日志。
            // VLCJ 分配视频缓冲区时还需要 jdk.unsupported 提供 sun.misc.Unsafe。
            modules("jdk.httpserver", "java.net.http", "java.sql", "java.logging", "jdk.unsupported")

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
