package com.splitgoal.shared.auth

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * The signed-in state, and the only thing that writes it.
 *
 * TASK-002's client half. The app holds one of these; [com.splitgoal.shared.network.SplitGoalApi]
 * holds a [TokenProvider] that reads from it, and nothing else in the app reads a
 * token. That is KMP-003's "centralized token wiring" stated as a rule about
 * dependencies: `SessionManager` → `TokenProvider` → `SplitGoalApi`, one direction,
 * no shortcuts.
 *
 * **Why the state is a [StateFlow] and not a callback.** The auth gate needs to
 * re-render when a session appears or disappears, and the value it needs — is there
 * a usable token — is derived from state that changes in two places (a refresh that
 * fails, and a sign-out). A flow collapses both into one observable, and a
 * ViewModel that collects it survives a configuration change without re-reading a
 * keychain.
 *
 * **The mutex.** `refresh()` can be entered concurrently — a 401 on two requests at
 * once, say — and two refreshes would mean two token writes and a window where the
 * second overwrites the first with an older one. The lock is held across the whole
 * read-refresh-store, not just the store.
 *
 * **Storage is a `KeyValueStore` expect, not a keychain.** The token lives in
 * `EncryptedSharedPreferences` on Android and the keychain on iOS, but the
 * interface here is get/set/clear so the class is testable with a map. A keychain
 * is the *right* store and the *wrong* thing to make the class depend on for a test
 * that only wants to know what happens when a token expires.
 */
class SessionManager(
    private val store: KeyValueStore,
    private val clock: () -> Long = ::currentEpochSeconds,
) : TokenProvider {

    private val mutex = Mutex()

    private val initial: String? = store.read()

    private val _state = MutableStateFlow(
        initial?.let { Session.State.SignedIn(it) } ?: Session.State.SignedOut,
    )
    val state: StateFlow<Session.State> = _state.asStateFlow()

    /** The parsed token in memory, so [cachedUserId] does not re-decode. */
    private var cached: AccessToken? = initial?.let { AccessToken.parse(it) }

    /**
     * The token to send, or null.
     *
     * Reads through to [store] rather than only the in-memory copy, because the
     * process can be killed and restored with the token present and this object
     * freshly constructed — and because a developer editing the stored value by hand
     * should take effect without a reinstall. The cost is a keychain read per
     * request, which is microseconds against a round trip.
     */
    override suspend fun currentToken(): String? = store.read()

    override suspend fun cachedUserId(): String? = cached?.subject

    /** The `sub` of a token without going to storage. */
    fun userId(): String? = cached?.subject

    /**
     * Install a token.
     *
     * Parses it first and stores only what parses, so a malformed value cannot
     * become a signed-in session that fails every request. An expired token *is*
     * accepted: the point of signing in is that a refresh follows.
     */
    suspend fun signIn(rawToken: String): Result<Unit> {
        val token = AccessToken.parse(rawToken)
            ?: return Result.failure(
                IllegalArgumentException("Not a JWT: the token has no decodable `sub` claim"),
            )
        mutex.withLock {
            store.write(rawToken)
            cached = token
            _state.value = Session.State.SignedIn(rawToken)
        }
        return Result.success(Unit)
    }

    /**
     * Sign out.
     *
     * Clears storage *and* memory. The order matters in the other direction — a
     * reader that sees a cleared state but a stale `cached` would report a user id
     * for a signed-out session.
     */
    suspend fun signOut() {
        mutex.withLock {
            store.clear()
            cached = null
            _state.value = Session.State.SignedOut
        }
    }

    /**
     * Whether the held token has passed `exp`.
     *
     * Null when signed out. This is the check a caller runs before a request it
     * expects to be authorized, and it is why [isExpired] carries leeway: a request
     * sent in the last 30 seconds of a token's life would otherwise be a coin flip.
     */
    suspend fun isExpired(leewaySeconds: Long = 30): Boolean? =
        cached?.isExpired(clock(), leewaySeconds)

    /**
     * Replace the token from a refresh.
     *
     * [tokenSupplier] is injected rather than a URL because the client does not
     * call the auth server — the auth SDK does (CON-001), and which SDK is a host
     * concern. The manager's job is to accept the new value and keep the state
     * coherent, not to know where it came from.
     *
     * Returns false when the supplier produced nothing usable, leaving the previous
     * token in place rather than clearing the session on a failed refresh. A failed
     * refresh is a transient; only a 401 from the backend should sign out.
     */
    suspend fun refresh(tokenSupplier: suspend () -> String?): Boolean {
        val next = tokenSupplier() ?: return false
        val parsed = AccessToken.parse(next) ?: return false
        mutex.withLock {
            store.write(next)
            cached = parsed
            _state.value = Session.State.SignedIn(next)
        }
        return true
    }

    companion object {
        /**
         * A session over a [KeyValueStore], for the app and for tests.
         *
         * The `TokenProvider` handed to [com.splitgoal.shared.network.SplitGoalApi]
         * is `this`, so the API client never learns that a store exists.
         */
        fun fromStore(store: KeyValueStore, clock: () -> Long = ::currentEpochSeconds): SessionManager =
            SessionManager(store, clock)
    }
}

/** The signed-in state. A sealed type so the two cases are exhaustive at the gate. */
object Session {
    sealed interface State {
        fun token(): String?

        data class SignedIn(val rawToken: String) : State {
            override fun token(): String? = rawToken
        }

        data object SignedOut : State {
            override fun token(): String? = null
        }
    }
}

/**
 * Key/value persistence for the token.
 *
 * An interface and not an `expect class`. The first attempt was an expect, and it
 * does not work: Android's implementation needs a [android.content.Context] to build
 * `EncryptedSharedPreferences`, and an `expect class` declares its constructors in
 * `commonMain`, so the common declaration would have to name a type only one platform
 * has. As an interface the platform constructors stay platform-side —
 * `KeyValueStore.create(context)` on Android, the keychain on iOS needs no arguments
 * at all — and the DI module takes whichever one the host built.
 *
 * Three methods, and that smallness is the reason a test can back it with a
 * [MutableMap] instead of a keychain.
 */
interface KeyValueStore {
    fun read(): String?
    fun write(value: String)
    fun clear()
}

/** An in-memory [KeyValueStore], for tests and for the no-persistence posture. */
class InMemoryKeyValueStore(initial: String? = null) : KeyValueStore {
    private var value: String? = initial
    override fun read(): String? = value
    override fun write(value: String) { this.value = value }
    override fun clear() { value = null }
}

/** Unix seconds, for the clock the expiry check reads. */
expect fun currentEpochSeconds(): Long