import org.jetbrains.kotlin.gradle.ExperimentalKotlinGradlePluginApi
import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    alias(libs.plugins.kotlinMultiplatform)
    alias(libs.plugins.androidApplication)
    alias(libs.plugins.composeMultiplatform)
    alias(libs.plugins.composeCompiler)
    alias(libs.plugins.kotlinSerialization)
}

kotlin {
    // Module-wide opt-in for kotlin.time.Instant, matching :shared so every target
    // compiles with the same experimental API surface.
    targets.configureEach {
        compilations.configureEach {
            compileTaskProvider.configure {
                compilerOptions {
                    optIn.add("kotlin.time.ExperimentalTime")
                }
            }
        }
    }

    androidTarget {
        @OptIn(ExperimentalKotlinGradlePluginApi::class)
        compilerOptions {
            jvmTarget.set(JvmTarget.JVM_17)
        }
    }
    listOf(
        iosX64(),
        iosArm64(),
        iosSimulatorArm64(),
    ).forEach { target ->
        target.binaries.framework {
            baseName = "ComposeApp"
            isStatic = true
        }
    }

    sourceSets {
        commonMain.dependencies {
            implementation(project(":shared"))
            implementation(compose.runtime)
            implementation(compose.foundation)
            implementation(compose.material3)
            implementation(compose.ui)
            implementation(compose.components.resources)
            implementation(libs.lifecycle.viewmodel.compose)
            implementation(libs.navigation.compose)
            implementation(libs.kotlinx.coroutines.core)
            implementation(libs.kotlinx.datetime)
            // koinInject() from a @Composable. api is injected rather than constructed
            // in App so that a test can hand the root a client over a MockEngine.
            implementation(libs.koin.compose)
            implementation(libs.koin.compose.viewmodel)
        }
        commonTest.dependencies {
            implementation(libs.kotlin.test)
            implementation(libs.ktor.client.mock)
            implementation(libs.ktor.client.content.negotiation)
            implementation(libs.ktor.serialization.kotlinx.json)
            implementation(libs.kotlinx.serialization.json)
            implementation(libs.kotlinx.coroutines.test)
        }
        androidMain.dependencies {
            implementation(libs.androidx.activity.compose)
            implementation(libs.koin.android)
            // The AuthService client SDK, consumed as AARs from the sibling repo
            // (Android StudioProjects/AuthService — rebuild and re-copy when it changes).
            // Three AARs, not one: a KMP AAR carries only its own classes, and
            // sdk-client's `api(projects.shared)` / `api(projects.models)` are
            // dependency edges, not bundled code.
            implementation(files(
                "libs/auth-models-release.aar",
                "libs/auth-shared-release.aar",
                "libs/auth-sdk-client-release.aar",
            ))
            // The AARs have no POM, so their transitive deps are listed here.
            // Only what the code paths SplitGoal touches actually load:
            //  - multiplatform-settings: MultiplatformTokenStorage persists via Settings()
            //  - credentials + googleid: class-loaded by the SDK's Google sign-in
            //    support even when the button is hidden.
            // Ktor, serialization and coroutines come from :shared at app versions.
            implementation("com.russhwolf:multiplatform-settings-no-arg:1.3.0")
            implementation("androidx.credentials:credentials:1.3.0")
            implementation("androidx.credentials:credentials-play-services-auth:1.3.0")
            implementation("com.google.android.libraries.identity.googleid:googleid:1.1.1")
        }
    }
}

android {
    namespace = "com.splitgoal.app"
    // Use the platform package by name so it matches :shared and avoids resolving an
    // integer compileSdk to an unintended minor package (e.g. android-37.0).
    compileSdkVersion(libs.versions.compileSdkPlatform.get())
    defaultConfig {
        applicationId = "com.splitgoal.app"
        minSdk = libs.versions.minSdk.get().toInt()
        targetSdk = libs.versions.targetSdk.get().toInt()
        versionCode = 1
        versionName = "1.0"
    }
    buildFeatures {
        // gradle.properties disables BuildConfig by default; SplitGoalApp.kt reads
        // com.splitgoal.app.BuildConfig.DEBUG to guard debug Koin logging.
        buildConfig = true
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}
