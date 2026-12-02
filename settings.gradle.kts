pluginManagement {
    repositories {
        google {
            content {
                includeGroupByRegex("com\\.android.*")
                includeGroupByRegex("com\\.google.*")
                includeGroupByRegex("androidx.*")
            }
        }
        mavenCentral()
        gradlePluginPortal()
    }
}
plugins {
    id("org.gradle.toolchains.foojay-resolver-convention") version "1.0.0"
}
dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        google()
        mavenCentral()
    }
}

rootProject.name = "hermes_front_mobile"
include(":app", ":engine:vrm", ":engine:vrmgl")
include(":feature:avatar", ":feature:vscreen", ":feature:a2ui", ":feature:face", ":feature:voice", ":feature:settings", ":core:domain", ":core:network", ":core:data", ":core:testing", ":feature:chat")
