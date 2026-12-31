package com.splitgoal.app.features.auth_gate

import platform.Foundation.NSUserDefaults

/**
 * The token, from the app's own defaults.
 *
 * `NSUserDefaults` and not the keychain, which is what [shared]'s
 * [com.splitgoal.shared.auth.KeychainKeyValueStore] uses. The two answer different
 * questions and this one is the earlier: the keychain is *where the session is kept once
 * it exists*, and this is *where a token arrives from before it becomes a session*.
 *
 * That is the paste-a-token-from-a-website flow on a simulator, where there is no
 * clipboard handoff and no shell. The simulator app is sandboxed to its own container, so
 * the defaults file is reachable from the Mac with `defaults write` or a plain text
 * editor — which is the only way to get a token into a simulator at all.
 *
 * Dev-only convenience: `NSUserDefaults` is plaintext storage on the simulator container
 * and should only be used to seed a token during local testing. Once
 * [com.splitgoal.shared.auth.SessionManager.signIn] accepts it, the keychain copy is
 * the one that matters and this key is read once per install.
 */
private object IosAuthTokenSource : AuthTokenSource {

    @kotlin.concurrent.Volatile
    private var override: String? = null

    override suspend fun acquire(): String? =
        override ?: NSUserDefaults.standardUserDefaults
            .stringForKey("splitgoal.auth_token")
            ?.takeIf { it.isNotBlank() }

    fun setOverride(token: String?) {
        override = token?.takeIf { it.isNotBlank() }
    }
}

actual fun platformAuthTokenSource(): AuthTokenSource = IosAuthTokenSource

actual fun setAuthTokenOverride(token: String?) {
    IosAuthTokenSource.setOverride(token)
}