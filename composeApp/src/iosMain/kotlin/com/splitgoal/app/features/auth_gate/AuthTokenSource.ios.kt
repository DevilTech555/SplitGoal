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
 * Once [com.splitgoal.shared.auth.SessionManager.signIn] accepts it, the keychain copy is
 * the one that matters and this key is read exactly once per install.
 */
private object IosAuthTokenSource : AuthTokenSource {

    override suspend fun acquire(): String? =
        NSUserDefaults.standardUserDefaults
            .stringForKey("splitgoal.auth_token")
            ?.takeIf { it.isNotBlank() }
}

actual fun platformAuthTokenSource(): AuthTokenSource = IosAuthTokenSource