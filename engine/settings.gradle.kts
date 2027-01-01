pluginManagement {
    includeBuild("build-logic")
    repositories {
        gradlePluginPortal()
        maven("https://maven.fabricmc.net/")
    }
}

plugins {
    id("org.gradle.toolchains.foojay-resolver-convention") version "1.0.0"
}

dependencyResolutionManagement {
    repositories {
        mavenCentral()
        maven("https://maven.fabricmc.net/")
    }
}

includeBuild("gate-checks")

rootProject.name = "assembly-engine"

include(
    "logging",
    "canonical-json",
    "extension-api",
    "authoring-api",
    "authoring",
    "world",
    "engine",
    "workspace",
    "lsp",
    "serve",
    "cli",
    "sync-protocol",
    "sync-core",
    "sync-mod-1.20.1",
)
