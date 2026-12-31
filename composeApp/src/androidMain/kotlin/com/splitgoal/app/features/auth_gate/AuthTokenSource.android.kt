package com.splitgoal.app.features.auth_gate

/**
 * The token, for a device that has one.
 *
 * Two orders of precedence and the override is deliberately first. An environment
 * variable is set once and outlives the process, so a developer who exports it while
 * debugging one account has no way to hand a second token to a second account without
 * restarting the shell. The static is the escape hatch from that: [MainActivity] copies
 * an `auth_token` intent extra into it, which makes the whole sign-in flow reachable from
 * a single command —
 *
 * ```
 * adb shell am start -n com.splitgoal.app/.MainActivity --es auth_token "$JWT"
 * ```
 *
 * and a command is the only reason this screen exists in a build that has no login.
 *
 * The env var is read on every [acquire] and not cached at class load. A process started
 * before the export would otherwise carry a null for its whole lifetime, which is the
 * kind of stale that costs an afternoon.
 */
private object AndroidAuthTokenSource : AuthTokenSource {

    @Volatile
    internal var override: String? = null

    override suspend fun acquire(): String? =
        override ?: System.getenv("SPLITGOAL_AUTH_TOKEN")?.takeIf { it.isNotBlank() }
}

actual fun platformAuthTokenSource(): AuthTokenSource = AndroidAuthTokenSource

/**
 * The seam [MainActivity] uses. The reasoning is on the `expect` in `commonMain`; this is
 * the half that writes.
 */
actual fun setAuthTokenOverride(token: String?) {
    AndroidAuthTokenSource.override = token
}