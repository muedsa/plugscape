rootProject.name = "plugscape"

pluginManagement {
    repositories {
        google {
            mavenContent {
                includeGroupAndSubgroups("androidx")
                includeGroupAndSubgroups("com.android")
                includeGroupAndSubgroups("com.google")
            }
        }
        mavenCentral()
        gradlePluginPortal()
    }
}

dependencyResolutionManagement {
    // 本地与 CI 共用一套只读凭据，两个 Maven 仓库分别限制可解析的模块。
    fun MavenArtifactRepository.gitHubPackages(repository: String) {
        name = "GitHubPackages-$repository"
        url = uri("https://maven.pkg.github.com/muedsa/$repository")
        credentials {
            username = providers.gradleProperty("gpr.user").orNull ?: System.getenv("GPR_USER")
            password = providers.gradleProperty("gpr.key").orNull ?: System.getenv("GPR_KEY")
        }
    }

    repositories {
        google {
            mavenContent {
                includeGroupAndSubgroups("androidx")
                includeGroupAndSubgroups("com.android")
                includeGroupAndSubgroups("com.google")
            }
        }
        mavenCentral()
        // 本地开发可选：-PuseLocalVibeJs=true 时优先使用 publishToMavenLocal 的产物
        if (providers.gradleProperty("useLocalVibeJs").orNull == "true") {
            mavenLocal()
        }
        maven {
            gitHubPackages("vibe-js")
            content {
                includeGroup("com.muedsa.js")
            }
        }
        // 分支与 Maven Central 上游坐标相同，但 Android 最低版本分别为 API 24 和 29。
        // KMP 元数据还会跳转到平台模块，必须一起限定来源，避免混用两套制品。
        exclusiveContent {
            forRepository {
                maven { gitHubPackages("tdanmaku") }
            }
            filter {
                includeModuleByRegex("""dev\.nihildigit""", "tdanmaku(-.+)?")
            }
        }
    }
}

plugins {
    id("org.gradle.toolchains.foojay-resolver-convention") version "1.0.0"
}

include(":core")
include(":plugin-api")
include(":plugin-runtime")
include(":player")
include(":ui")
include(":androidApp")
include(":desktopApp")
