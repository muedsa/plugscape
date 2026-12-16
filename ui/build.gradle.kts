import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    alias(libs.plugins.kotlinMultiplatform)
    alias(libs.plugins.androidMultiplatformLibrary)
    alias(libs.plugins.composeMultiplatform)
    alias(libs.plugins.composeCompiler)
}

kotlin {
    jvm {
        compilerOptions {
            jvmTarget.set(JvmTarget.JVM_11)
        }
    }
    android {
        namespace = "com.muedsa.plugscape.ui"
        compileSdk = libs.versions.android.compileSdk.get().toInt()
        minSdk = libs.versions.android.minSdk.get().toInt()
        compilerOptions {
            jvmTarget = JvmTarget.JVM_11
        }
        androidResources {
            enable = true
        }
        withHostTest {
            isIncludeAndroidResources = true
        }
    }
    sourceSets {
        androidMain { kotlin.srcDir("src/jvmAndroidShared/kotlin") }
        jvmMain { kotlin.srcDir("src/jvmAndroidShared/kotlin") }
        named("androidHostTest") { kotlin.srcDir("src/jvmAndroidSharedTest/kotlin") }
        jvmTest { kotlin.srcDir("src/jvmAndroidSharedTest/kotlin") }

        androidMain.dependencies {
            // 从 tdanmaku 0.2.2 源码按 API 24 构建，供 Android 手机和 TV 使用。
            implementation(fileTree("libs") { include("tdanmaku.aar") })
            implementation(libs.compose.uiToolingPreview)
            implementation(libs.compose.uiTooling)
            implementation(libs.androidx.activity.compose)
            implementation(libs.coil.networkOkhttp)
            implementation(libs.zxing.core)
        }
        jvmMain.dependencies {
            implementation(fileTree("libs") { include("tdanmaku-jvm-0.2.2.jar") })
            // 桌面图片请求复用插件运行时使用的 Ktor Java 引擎。
            implementation(libs.coil.networkKtor)
            implementation(libs.ktor.client.java)
            // 仅在桌面端通过 JNA 调用 libheif，Android 沿用系统图片解码器。
            implementation(libs.jna.core)
            implementation(libs.zxing.core)
        }
        commonMain.dependencies {
            api(project(":plugin-api"))
            implementation(project(":core"))
            implementation(project(":player"))
            implementation(libs.coil.compose)
            implementation(libs.compose.runtime)
            implementation(libs.compose.foundation)
            implementation(libs.compose.material3)
            implementation(libs.compose.ui)
            implementation(libs.compose.components.resources)
            implementation(libs.compose.uiToolingPreview)
            implementation(libs.androidx.lifecycle.viewmodelCompose)
            implementation(libs.androidx.lifecycle.runtimeCompose)
        }
        commonTest.dependencies {
            implementation(libs.kotlin.test)
            implementation(libs.kotlinx.coroutines.test)
        }
    }
}

compose.resources {
    packageOfResClass = "com.muedsa.plugscape.ui.resources"
}

// Windows 的解码回归测试直接使用分发包中的 DLL，无需先构建桌面应用，也不依赖 PATH。
if (System.getProperty("os.name").startsWith("Windows", ignoreCase = true)) {
    val testResources = tasks.named<ProcessResources>("jvmTestProcessResources") {
        from(zipTree(rootProject.layout.projectDirectory.file("desktopApp/packaging/heif/windows-x64.zip"))) {
            into("heif")
        }
    }
    tasks.named<Test>("jvmTest") {
        systemProperty("compose.application.resources.dir", testResources.get().destinationDir.absolutePath)
    }
}
