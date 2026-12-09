import org.jetbrains.kotlin.gradle.dsl.JvmTarget
import java.io.IOException
import java.util.Properties

plugins {
    alias(libs.plugins.androidApplication)
    alias(libs.plugins.composeCompiler)
}

kotlin {
    compilerOptions {
        jvmTarget = JvmTarget.JVM_11
    }
}

dependencies {
    implementation(project(":ui"))
    implementation(project(":core"))
    implementation(project(":plugin-api"))
    implementation(project(":player"))
    implementation(project(":plugin-runtime"))

    implementation(libs.sqldelight.androidDriver)

    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.core.splashscreen)

    implementation(libs.compose.uiToolingPreview)
    debugImplementation(libs.compose.uiTooling)

    implementation(libs.okio)
    implementation(libs.ktor.client.core)
    implementation(libs.ktor.server.cio)
    implementation(libs.ktor.server.websockets)

    testImplementation(libs.junit)
}

val keystorePropertiesFile = rootProject.file("keystore.properties")
val keystoreProperties = Properties()
val signingPropertyPrefix = "muedsa.signingConfig."
val ciStoreFile = providers.environmentVariable("PLUGSCAPE_ANDROID_STORE_FILE").orNull

// 配置阶段收集问题，由 Release 变体的任务报告，避免缺少正式密钥时阻断 Debug 或 IDE 同步。
val keystoreReadProblem = if (ciStoreFile != null) {
    // 发包任务使用临时签名文件，凭据由环境传入，开发机继续读取本地属性文件。
    keystoreProperties.setProperty(signingPropertyPrefix + "storeFile", ciStoreFile)
    mapOf(
        "storePassword" to "PLUGSCAPE_ANDROID_STORE_PASSWORD",
        "keyAlias" to "PLUGSCAPE_ANDROID_KEY_ALIAS",
        "keyPassword" to "PLUGSCAPE_ANDROID_KEY_PASSWORD",
    ).forEach { (name, variable) ->
        keystoreProperties.setProperty(signingPropertyPrefix + name, providers.environmentVariable(variable).orNull.orEmpty())
    }
    null
} else if (keystorePropertiesFile.isFile) {
    try {
        keystorePropertiesFile.inputStream().use { keystoreProperties.load(it) }
        null
    } catch (_: IOException) {
        "无法读取项目根目录的 keystore.properties。"
    } catch (_: IllegalArgumentException) {
        "项目根目录的 keystore.properties 格式无效。"
    }
} else {
    "构建 Release 需要项目根目录的 keystore.properties。"
}
val missingSigningProperties = listOf("storeFile", "storePassword", "keyAlias", "keyPassword")
    .map { signingPropertyPrefix + it }
    .filter { keystoreProperties.getProperty(it).isNullOrBlank() }
val releaseSigningProblem = keystoreReadProblem ?: missingSigningProperties
    .takeIf { it.isNotEmpty() }
    ?.let { "构建 Release 缺少签名属性 ${it.joinToString()}。" }

val requireReleaseSigning = releaseSigningProblem?.let { problem ->
    tasks.register("requireReleaseSigning") {
        doLast { throw GradleException(problem) }
    }
}

android {
    namespace = "com.muedsa.plugscape"
    compileSdk = libs.versions.android.compileSdk.get().toInt()

    defaultConfig {
        applicationId = "com.muedsa.plugscape"
        minSdk = libs.versions.android.minSdk.get().toInt()
        targetSdk = libs.versions.android.targetSdk.get().toInt()
        versionCode = providers.gradleProperty("plugscape.androidVersionCode").get().toInt()
        versionName = providers.gradleProperty("plugscape.appVersion").get()
    }
    signingConfigs {
        if (releaseSigningProblem == null) {
            create("release") {
                // 相对路径继续以 androidApp 为基准，兼容现有 keystore.properties。
                storeFile = file(keystoreProperties.getProperty(signingPropertyPrefix + "storeFile"))
                storePassword = keystoreProperties.getProperty(signingPropertyPrefix + "storePassword")
                keyAlias = keystoreProperties.getProperty(signingPropertyPrefix + "keyAlias")
                keyPassword = keystoreProperties.getProperty(signingPropertyPrefix + "keyPassword")
            }
        }
    }
    packaging {
        resources {
            excludes += "/META-INF/{AL2.0,LGPL2.1}"
        }
    }
    buildTypes {
        release {
            signingConfig = signingConfigs.findByName("release")
            isMinifyEnabled = false
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_11
        targetCompatibility = JavaVersion.VERSION_11
    }
    buildFeatures {
        compose = true
        buildConfig = true
    }
}

androidComponents {
    requireReleaseSigning?.let { check ->
        // 通过变体预构建入口校验签名，覆盖 assembleRelease 与 bundleRelease。
        onVariants(selector().withBuildType("release")) { variant ->
            variant.lifecycleTasks.registerPreBuild(check)
        }
    }

    onVariants { variant ->
        val buildTypeName = variant.buildType ?: "unknown"
        variant.outputs.forEach { output ->
            val versionName = output.versionName.orNull ?: "0.0.0"
            output.outputFileName = "${rootProject.name}-${versionName}-${buildTypeName}.apk"
        }
    }
}
