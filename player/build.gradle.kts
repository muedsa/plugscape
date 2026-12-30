import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    alias(libs.plugins.kotlinMultiplatform)
    alias(libs.plugins.androidMultiplatformLibrary)
    alias(libs.plugins.composeMultiplatform)
    alias(libs.plugins.composeCompiler)
}

// 桌面制品在目标平台构建，只带该平台的 OpenGL 原生库。
val desktopOs = System.getProperty("os.name").orEmpty().lowercase()
val desktopArch = System.getProperty("os.arch").orEmpty().lowercase()
val openGlNatives = when {
    desktopOs.startsWith("windows") && desktopArch in setOf("amd64", "x86_64") -> "natives-windows-amd64"
    desktopOs.startsWith("mac") -> "natives-macosx-universal"
    desktopOs.startsWith("linux") && desktopArch in setOf("amd64", "x86_64") -> "natives-linux-amd64"
    desktopOs.startsWith("linux") && desktopArch in setOf("aarch64", "arm64") -> "natives-linux-aarch64"
    else -> null
}

kotlin {
    jvm {
        compilerOptions {
            jvmTarget.set(JvmTarget.JVM_11)
        }
    }
    android {
        namespace = "com.muedsa.plugscape.player"
        compileSdk {
            version = release(libs.versions.android.compileSdk.get().toInt()) {
                minorApiLevel = libs.versions.android.compileSdkMinor.get().toInt()
            }
        }
        minSdk = libs.versions.android.minSdk.get().toInt()
        compilerOptions {
            jvmTarget = JvmTarget.JVM_11
        }
        withHostTest {}
    }
    sourceSets {
        commonMain.dependencies {
            api(project(":plugin-api"))
            implementation(project(":core"))
            implementation(libs.kotlinx.coroutines.core)
            implementation(libs.compose.runtime)
            implementation(libs.compose.ui)
            implementation(libs.compose.foundation)
        }
        androidMain.dependencies {
            implementation(libs.androidx.activity.compose)
            implementation(libs.media3.exoplayer)
            implementation(libs.media3.exoplayer.hls)
            implementation(libs.media3.exoplayer.dash)
            implementation(libs.media3.exoplayer.rtsp)
            implementation(libs.media3.exoplayer.smoothstreaming)
            implementation(libs.media3.datasource.okhttp)
            implementation(libs.media3.ui)
        }
        jvmMain.dependencies {
            implementation(libs.jna.core)
            implementation(libs.jogamp.jogl)
            implementation(libs.jogamp.gluegen)
            if (openGlNatives != null) {
                val jogampVersion = libs.versions.jogamp.get()
                runtimeOnly("org.jogamp.jogl:jogl-all:$jogampVersion:$openGlNatives")
                runtimeOnly("org.jogamp.gluegen:gluegen-rt:$jogampVersion:$openGlNatives")
            }
        }
        commonTest.dependencies {
            implementation(libs.kotlin.test)
        }
    }
}
