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
            url = uri("https://maven.pkg.github.com/muedsa/vibe-js")
            content {
                includeGroup("com.muedsa.js")
            }
            credentials {
                username = providers.gradleProperty("gpr.user").getOrNull() ?: System.getenv("GPR_USER")
                password = providers.gradleProperty("gpr.key").getOrNull() ?: System.getenv("GPR_KEY")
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
