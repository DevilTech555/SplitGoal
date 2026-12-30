package com.splitgoal.shared.auth

import com.splitgoal.shared.ALICE_ID
import com.splitgoal.shared.ALICE_TOKEN
import com.splitgoal.shared.BOB_ID
import com.splitgoal.shared.BOB_TOKEN
import com.splitgoal.shared.EXPIRED_TOKEN
import com.splitgoal.shared.base64Url
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * [SessionManager] — the token's lifecycle, from cold start to sign-out.
 *
 * TASK-002's client half is three classes: [AccessToken] decodes, [SessionManager]
 * holds, [TokenProvider] is the seam the API client reads through. The decoder is
 * [AccessTokenTest]'s subject; this file is about the state machine, and the state
 * machine is where the questions that matter live:
 *
 *  - **What does a cold start see?** A keychain entry that may or may not parse, and a
 *    UI that has to decide between the auth gate and the daily quests from it.
 *  - **What survives a failed sign-in?** The answer is "the previous token", and it is
 *    the difference between a rejected login and a logged-out user.
 *  - **Which clock?** [SessionManager] takes one as a constructor argument rather than
 *    reading the wall clock, so the expiry tests below move time instead of sleeping.
 *    That argument exists for these tests and nothing else, which is the right reason
 *    for a constructor argument to exist.
 *
 * [InMemoryKeyValueStore] stands in for both platforms' stores. It is not a shortcut —
 * the store is an interface precisely so that a keychain and an
 * `EncryptedSharedPreferences` are interchangeable behind it (KMP-002), and a test that
 * needed the real thing would be testing Apple's and Google's encryption rather than
 * this class.
 */
class SessionManagerTest {

    // ------------------------------------------------------------- a cold start ----

    @Test
    fun signedOutWhenTheStoreIsEmpty() = runTest {
        val session = SessionManager(InMemoryKeyValueStore())

        assertIs<Session.State.SignedOut>(session.state.value)
        assertNull(session.state.value.token())
        assertNull(session.currentToken())
        assertNull(session.cachedUserId())
        assertNull(session.userId(), "the non-suspend read, which is the one the UI uses")
    }

    /**
     * A restored session.
     *
     * The constructor reads the store *eagerly* and publishes the result as the initial
     * state, which is what lets the app's very first composition see a signed-in user
     * instead of a frame of the auth gate followed by a jump. [cached] is parsed at the
     * same moment for the same reason: `userId()` is a plain `val` read and must not be
     * the thing that decodes.
     */
    @Test
    fun aStoredTokenIsRestoredAtConstruction() = runTest {
        val store = InMemoryKeyValueStore(ALICE_TOKEN)
        val session = SessionManager(store)

        assertEquals(Session.State.SignedIn(ALICE_TOKEN), session.state.value)
        assertEquals(ALICE_ID, session.userId())
        assertEquals(ALICE_ID, session.cachedUserId())
        assertEquals(ALICE_TOKEN, session.currentToken())
        assertFalse(session.isExpired() ?: true, "signed in and not expired")
    }

    /**
     * A store holding something that is not a JWT.
     *
     * The state is `SignedIn` — the store said there was a token and the manager does
     * not re-read it to check — but nothing parsed, so `userId()` is null and
     * `isExpired()` is null. Signed-in *and* unidentifiable is the state that sends the
     * user to the auth gate, and it has to be reachable without throwing.
     *
     * The parse is private, so these are the only two ways to see it: the state says one
     * thing and the id says the other.
     */
    @Test
    fun aCorruptStoreEntryIsSignedInButUnreadable() = runTest {
        val session = SessionManager(InMemoryKeyValueStore("left-over-from-a-half-finished-login"))

        assertIs<Session.State.SignedIn>(session.state.value)
        assertNull(session.userId())
        assertNull(session.cachedUserId())
        assertNull(session.isExpired(), "no claims, so no expiry to compare")
    }

    // -------------------------------------------------------------- sign in / out --

    @Test
    fun signInPersistsAndPublishes() = runTest {
        val store = InMemoryKeyValueStore()
        val session = SessionManager(store)

        val result = session.signIn(BOB_TOKEN)

        assertTrue(result.isSuccess, "the failure would name the problem: ${result.exceptionOrNull()?.message}")
        assertEquals(BOB_TOKEN, store.read(), "written through to the store, not held in memory")
        assertEquals(Session.State.SignedIn(BOB_TOKEN), session.state.value)
        assertEquals(BOB_ID, session.cachedUserId())
        assertEquals(BOB_TOKEN, session.currentToken())
    }

    /**
     * The raw string is what is stored and what is published.
     *
     * Not the parsed [AccessToken], and not a re-encoded one: the store has to hand back
     * the *same* bytes the auth server issued, because the backend verifies the
     * signature and a re-encoding would have to be byte-identical to survive it.
     */
    @Test
    fun theRawTokenIsWhatSurvivesARoundTrip() = runTest {
        val store = InMemoryKeyValueStore()
        SessionManager(store).signIn(BOB_TOKEN)
        assertEquals(BOB_TOKEN, store.read())
    }

    @Test
    fun signInRejectsSomethingThatIsNotAJwt() = runTest {
        val store = InMemoryKeyValueStore()
        val session = SessionManager(store)

        val result = session.signIn("not-a-jwt")

        assertTrue(result.isFailure)
        assertTrue(
            result.exceptionOrNull()!!.message!!.contains("Not a JWT"),
            "the message names the reason: ${result.exceptionOrNull()!!.message}",
        )
    }

    /**
     * A rejected sign-in writes nothing.
     *
     * Parse-before-write, in that order, and the test is the order: the manager signs in
     * *over* an existing session, so a garbage token arriving late must leave the working
     * one in place rather than overwrite it and log the user out.
     */
    @Test
    fun aRejectedSignInLeavesThePreviousTokenAlone() = runTest {
        val store = InMemoryKeyValueStore(ALICE_TOKEN)
        val session = SessionManager(store)

        assertTrue(session.signIn("not-a-jwt").isFailure)

        assertEquals(ALICE_TOKEN, store.read(), "the working token is still there")
        assertEquals(Session.State.SignedIn(ALICE_TOKEN), session.state.value)
        assertEquals(ALICE_ID, session.userId())
    }

    @Test
    fun signOutClearsAllThreePlaces() = runTest {
        val store = InMemoryKeyValueStore()
        val session = SessionManager(store)
        session.signIn(BOB_TOKEN)

        session.signOut()

        assertNull(store.read(), "the keychain, in that order")
        assertNull(session.currentToken())
        assertEquals(Session.State.SignedOut, session.state.value)
        assertNull(session.userId(), "and the parsed cache, which is the one a UI reads")
    }

    /**
     * Signing in over a session replaces rather than accumulates.
     *
     * The account-switch case, and the reason [SessionManager] holds one token and not a
     * map: the auth service issues one access token per user, and a second sign-in is a
     * different person on the same device.
     */
    @Test
    fun signInReplacesThePreviousSession() = runTest {
        val store = InMemoryKeyValueStore(ALICE_TOKEN)
        val session = SessionManager(store)

        session.signIn(BOB_TOKEN)

        assertEquals(BOB_ID, session.userId())
        assertEquals(BOB_TOKEN, store.read())
        assertEquals(Session.State.SignedIn(BOB_TOKEN), session.state.value)
    }

    // -------------------------------------------------------------------- refresh --

    @Test
    fun refreshStoresWhatTheSupplierReturned() = runTest {
        val store = InMemoryKeyValueStore(ALICE_TOKEN)
        val session = SessionManager(store)
        var calls = 0

        val refreshed = session.refresh {
            calls++
            BOB_TOKEN
        }

        assertTrue(refreshed)
        assertEquals(1, calls, "the supplier is called exactly once")
        assertEquals(BOB_TOKEN, store.read())
        assertEquals(BOB_ID, session.userId())
    }

    /**
     * A null from the supplier is not a failure to refresh, it is *nothing to refresh
     * with* — and the old token stays.
     *
     * The distinction matters at the call site: the supplier is "go ask the auth service
     * for a new access token", and a null means it could not (no refresh credential, no
     * network). Clearing the stored token on that answer would log the user out whenever
     * the network was down.
     */
    @Test
    fun refreshWithNothingToRefreshWithKeepsTheOldToken() = runTest {
        val store = InMemoryKeyValueStore(ALICE_TOKEN)
        val session = SessionManager(store)

        assertFalse(session.refresh { null })

        assertEquals(ALICE_TOKEN, store.read())
        assertEquals(ALICE_ID, session.userId())
    }

    @Test
    fun refreshWithAnUnparseableTokenKeepsTheOldToken() = runTest {
        val store = InMemoryKeyValueStore(ALICE_TOKEN)
        val session = SessionManager(store)

        assertFalse(session.refresh { "an-error-body-instead-of-a-token" })

        assertEquals(ALICE_TOKEN, store.read(), "the error body did not become the session")
        assertEquals(ALICE_ID, session.userId())
    }

    // ---------------------------------------------------------------------- clock --

    /**
     * Expiry, on a clock the test moves.
     *
     * [SessionManager] takes `clock: () -> Long` and defaults it to
     * [com.splitgoal.shared.auth.currentEpochSeconds], which is an `expect` per platform.
     * Injecting it here is the only reason the injection exists — the alternative is
     * sleeping until 2020 — and it is also what makes the two `isExpired` paths
     * distinguishable: [AccessToken.isExpired] takes `now` as an argument, this one
     * reads the clock.
     */
    @Test
    fun isExpiredFollowsTheInjectedClock() = runTest {
        var now = 1767139200L // 2026-01-01
        val session = SessionManager(InMemoryKeyValueStore(EXPIRED_TOKEN), clock = { now })

        assertTrue(session.isExpired() ?: false, "2026 against a 2020 expiry")

        now = 1599999000L // 2020-09-13, before exp = 1600003600
        assertFalse(session.isExpired() ?: true)
    }

    /** The leeway reaches the manager too, not only the data class. */
    @Test
    fun theLeewayReachesThroughTheManager() = runTest {
        val exp = 1600003600L
        val token = tokenWithExpiry(exp)
        val session = SessionManager(InMemoryKeyValueStore(token), clock = { exp - 10 })

        assertTrue(session.isExpired() ?: false, "10 seconds early, inside the 30-second window")
        assertFalse(session.isExpired(leewaySeconds = 5) ?: true, "and outside a 5-second one")
    }

    @Test
    fun isExpiredIsNullWhenSignedOut() = runTest {
        val session = SessionManager(InMemoryKeyValueStore())
        assertNull(session.isExpired(), "no token, so no answer — not `false`")
    }

    // -------------------------------------------------------------- the two seams --

    @Test
    fun fromStoreBuildsAManagerWithTheSameBehaviour() = runTest {
        var now = 1L
        val store = InMemoryKeyValueStore(ALICE_TOKEN)
        val session = SessionManager.fromStore(store, clock = { now })

        assertEquals(ALICE_ID, session.userId())
        assertEquals(Session.State.SignedIn(ALICE_TOKEN), session.state.value)
    }

    /**
     * [StaticTokenProvider], the other [TokenProvider].
     *
     * It is what the API client is wired with in every test that is not about auth, and
     * what a debug build uses when a developer pastes a token from the auth service's
     * response. Both methods come from the same string, and `cachedUserId` parsing it
     * means the client can name a user without a network round trip.
     */
    @Test
    fun theStaticProviderAnswersFromItsToken() = runTest {
        val provider = StaticTokenProvider(BOB_TOKEN)
        assertEquals(BOB_TOKEN, provider.currentToken())
        assertEquals(BOB_ID, provider.cachedUserId())

        val none = StaticTokenProvider(null)
        assertNull(none.currentToken())
        assertNull(none.cachedUserId())
    }

    /** A provider whose token is garbage: the header still goes out, the id is absent. */
    @Test
    fun theStaticProviderToleratesAGarbageToken() = runTest {
        val provider = StaticTokenProvider("garbage")
        assertEquals("garbage", provider.currentToken())
        assertNull(provider.cachedUserId())
    }

    @Test
    fun theInMemoryStoreIsAStore() {
        val store = InMemoryKeyValueStore()
        assertNull(store.read())

        store.write(ALICE_TOKEN)
        assertEquals(ALICE_TOKEN, store.read())

        store.clear()
        assertNull(store.read())
    }

    /** The seeded constructor, which is the cold-start-with-a-session case. */
    @Test
    fun theInMemoryStoreTakesAnInitialValue() {
        assertEquals(ALICE_TOKEN, InMemoryKeyValueStore(ALICE_TOKEN).read())
    }

    /** [Session.State.token] is the one method the sealed interface declares. */
    @Test
    fun theStateExposesItsToken() {
        assertEquals(BOB_TOKEN, Session.State.SignedIn(BOB_TOKEN).token())
        assertNull(Session.State.SignedOut.token())
    }

    /**
     * A token with one claim the test chooses.
     *
     * Built here and not in [com.splitgoal.shared.Fixtures] because the expiry belongs
     * to this file's clock tests and nowhere else; the header is the same literal the
     * fixtures use, so the `alg` check sees the same shape it sees everywhere.
     */
    private fun tokenWithExpiry(exp: Long): String =
        "eyJhbGciOiJSUzI1NiIsInR5cCI6IkpXVCJ9." +
            "${base64Url("""{"sub":"$ALICE_ID","exp":$exp}""")}.c2lnbmF0dXJl"
}