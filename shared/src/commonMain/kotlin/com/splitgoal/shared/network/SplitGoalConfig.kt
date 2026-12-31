package com.splitgoal.shared.network

/**
 * Root URL configuration for [SplitGoalApi].
 *
 * A `value class` and not a `data class`: it wraps one string, so it costs nothing
 * over that string while `equals` and `hashCode` are what the plain `String` already
 * had.
 *
 * `@JvmInline` reads like a JVM annotation and is not one. It is in
 * `kotlin.jvm.JvmInline` for historical reasons only — the declaration it marks is
 * a `value class`, which has been common since 1.5, and the annotation is the
 * required spelling on *every* target rather than a JVM-only opt-in. Unqualified here
 * only because nothing else named `JvmInline` is in scope; KMP-001 is about
 * `java.time.*` and `java.util.UUID`, and this file has neither.
 */
@kotlin.jvm.JvmInline
value class SplitGoalConfig(val baseUrl: String) {
    companion object {
        /** Android emulator loopback pointing at the backend's default port (8084). */
        val LOCAL: SplitGoalConfig = SplitGoalConfig("http://10.0.2.2:8084")

        /** Host/iOS simulator loopback pointing at the backend's default port (8084). */
        val LOCALHOST: SplitGoalConfig = SplitGoalConfig("http://127.0.0.1:8084")
    }
}
