rootProject.name = "splitgoal"

pluginManagement {
    repositories {
        // AGP is on Google's; Kotlin and everything else on Central; the Compose
        // Gradle plugin and its runtime artifacts on JetBrains' Space repo, which
        // is *not* mirrored by Central — org.jetbrains.compose:* 404s there.
        google {
            content {
                includeGroupByRegex("com\\.android.*")
                includeGroupByRegex("com\\.google.*")
                includeGroupByRegex("androidx.*")
            }
        }
        mavenCentral()
        gradlePluginPortal()
        maven("https://maven.pkg.jetbrains.space/public/p/compose/dev")
    }
}

dependencyResolutionManagement {
    repositories {
        google()
        mavenCentral()
        maven("https://maven.pkg.jetbrains.space/public/p/compose/dev")
    }
}

include(":shared")
include(":composeApp")