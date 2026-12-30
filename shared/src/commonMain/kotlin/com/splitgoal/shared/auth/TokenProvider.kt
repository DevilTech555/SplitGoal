package com.splitgoal.shared.auth

/**
 * Where the access token comes from.
 *
 * A one-method interface rather than a concrete store, because there are three
 * answers to "where" and they do not share a lifecycle:
 *
 *  - [StaticTokenProvider] — a fixed string, for the dev stack where a developer
 *    pastes a token from the auth server and the app is the only consumer.
 *  - [SessionManager]'s own provider — the real one, backed by the platform
 *    keychain and a refresh.
 *  - the test fake, which returns a canned JWT or null.
 *
 * The interface is what lets [com.splitgoal.shared.network.SplitGoalApi] take "a
 * source of tokens" and be tested without a keychain. It is also the seam KMP-003
 * names: the API client depends on this and on nothing that knows where the token
 * came from.
 *
 * **Suspending, not a property.** The real implementation reads a keychain and may
 * have to refresh; a `val token: String?` would either block or lie. A caller that
 * wants the value synchronously — the UI deciding which screen to show — reads
 * [cachedUserId] instead, which is answered from memory.
 */
interface TokenProvider {
    /**
     * The current access token, or null when there is none.
     *
     * Null is a normal answer, not a failure: it means "not signed in" and the
     * request goes out unauthenticated. [SplitGoalApi] omits the header rather than
     * sending `Bearer ` so the backend's two 401 messages stay distinguishable —
     * "Missing Authorization header" versus "Expected a Bearer token".
     */
    suspend fun currentToken(): String?

    /**
     * The `sub` of the token we hold, without verifying or decoding it.
     *
     * Answered from the identity the session already parsed, so it is available
     * before and after a token rotates. Null when signed out. The UI uses this to
     * decide whose check-offs are "mine" without waiting on a network call.
     */
    suspend fun cachedUserId(): String?
}

/**
 * A fixed token. Dev, and the seed for [SessionManager] before a refresh.
 *
 * Not `@Serializable` and not persisted: a token in a config file is a token a
 * developer has to paste, which is the point — it is the shortest path from "the
 * auth server is running" to "the app is authenticated" without a login flow.
 */
class StaticTokenProvider(private val token: String?) : TokenProvider {
    override suspend fun currentToken(): String? = token
    override suspend fun cachedUserId(): String? = token?.let { AccessToken.parse(it)?.subject }
}