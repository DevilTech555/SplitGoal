import org.jetbrains.kotlin.gradle.ExperimentalKotlinGradlePluginApi
import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    alias(libs.plugins.kotlinMultiplatform)
    alias(libs.plugins.androidLibrary)
    alias(libs.plugins.kotlinSerialization)
}

kotlin {
    // Module-wide opt-in for kotlin.time.Instant.
    //
    // The domain and the DTOs both speak in instants, and the one that is *not*
    // deprecated — kotlin.time.Instant — is still marked experimental, so without
    // this the whole module warns on every use. It is the same class as the old
    // kotlinx.datetime.Instant (which is now a deprecated typealias to it), so the
    // swap is an import change and nothing else. Instant is the stable part of
    // kotlin.time; what is genuinely experimental is the arithmetic, which this
    // module does not do — the backend owns every date boundary (CON-003).
    //
    // Per-target would work too, but the same flag would then have to be repeated in
    // every target block, and forgetting it in one is a silent divergence.
    targets.configureEach {
        compilations.configureEach {
            compileTaskProvider.configure {
                compilerOptions {
                    optIn.add("kotlin.time.ExperimentalTime")
                }
            }
        }
    }

    // A library, so it ships a .aar to the app and a framework to iosApp. The
    // iOS targets are declared everywhere and only compiled on a Mac; see
    // kotlin.native.ignoreDisabledTargets in gradle.properties.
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
            baseName = "Shared"
            isStatic = true
        }
    }

    // KMP-002: expect/actual is kept to a minimum. Four in total — base64 decode,
    // the token's key/value store, the epoch clock, and the HTTP engine — each with a
    // one-line actual, and each for a thing the common stdlib genuinely lacks.
    sourceSets {
        commonMain.dependencies {
            implementation(libs.ktor.client.core)
            implementation(libs.ktor.client.content.negotiation)
            implementation(libs.ktor.serialization.kotlinx.json)
            implementation(libs.kotlinx.serialization.json)
            implementation(libs.kotlinx.coroutines.core)
            implementation(libs.kotlinx.datetime)
            implementation(libs.koin.core)
        }
        commonTest.dependencies {
            implementation(libs.kotlin.test)
            implementation(libs.ktor.client.mock)
            implementation(libs.kotlinx.coroutines.test)
        }
        androidMain.dependencies {
            // OkHttp for the engine, and security-crypto for the token. Both are
            // androidMain-only: commonMain reaches neither, which is the point of the
            // two expects in di/ and auth/.
            implementation(libs.ktor.client.okhttp)
            implementation(libs.androidx.security.crypto)
        }
        iosMain.dependencies {
            // Darwin for the engine. The keychain and base64 need no dependency —
            // they are platform.framework bindings.
            implementation(libs.ktor.client.darwin)
        }
    }
}

android {
    namespace = "com.splitgoal.shared"
    // The platform package by name, for the reason spelled out in composeApp's
    // build file: an integer `compileSdk` always resolves to `android-<n>.0`.
    // A library's AAR metadata is not checked against its dependencies the way an
    // application's is, so this one would tolerate `android-37.0` — but a library and
    // the app that consumes it compiling against two different platforms is a
    // divergence to avoid on principle, not on error.
    compileSdkVersion(libs.versions.compileSdkPlatform.get())
    defaultConfig {
        minSdk = libs.versions.minSdk.get().toInt()
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}