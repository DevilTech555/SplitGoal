package com.splitgoal.app.features.auth_gate

/**
 * Where a first token comes from, on the platform the app is running on.
 *
 * CON-001 is the reason this exists at all. SplitGoal issues no tokens — no registration
 * form, no password hash, no `/login` — so the gate cannot *produce* the one thing it
 * needs. It can only ask. The question "where does the JWT come from" has one answer per
 * platform and no answer in `commonMain`, which is exactly what an `expect fun` is for.
 *
 * An interface and not an `expect class`. [com.splitgoal.shared.auth.KeyValueStore] and
 * [com.splitgoal.shared.di.httpClientEngine] are the two precedents in the repo and they
 * disagree — the store is an interface with a platform-side factory, the engine is a bare
 * `expect fun` with no type to name — and the store wins here because the two actuals
 * differ in *behaviour*, not only in construction. Android reads an environment variable
 * and a static override; Darwin reads a defaults key. A type is worth naming when the
 * implementations are that different, and the app never holds two of them.
 *
 * The token is a `String?` and not a `Result`. "No token on this device yet" is the
 * ordinary first run and not a failure, so the null is the answer and the gate draws a
 * paste field instead of an error.
 */
interface AuthTokenSource {
    suspend fun acquire(): String?
}

/**
 * The platform's source.
 *
 * A function rather than a Koin definition, for the same reason the HTTP engine is one:
 * there is one correct answer per platform and a qualifier would only make it possible
 * to pick the wrong one.
 *
 * The actuals are in `features/auth_gate/` beside this file, in `androidMain` and
 * `iosMain`.
 */
expect fun platformAuthTokenSource(): AuthTokenSource

/**
 * Debug/dev-only hook used by Android's `MainActivity` to inject a token passed via
 * `--es auth_token "$JWT"`. Guarded by `BuildConfig.DEBUG` at the call site.
 */
expect fun setAuthTokenOverride(token: String?)