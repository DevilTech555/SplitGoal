package com.splitgoal.shared.auth

import com.splitgoal.shared.ALICE_ID
import com.splitgoal.shared.ALICE_TOKEN
import com.splitgoal.shared.BOB_ID
import com.splitgoal.shared.BOB_TOKEN
import com.splitgoal.shared.EXPIRED_TOKEN
import com.splitgoal.shared.LEGACY_ISSUER
import com.splitgoal.shared.NONE_ALG_TOKEN
import com.splitgoal.shared.RUST_ISSUER
import com.splitgoal.shared.base64Url
import com.splitgoal.shared.jwtWithPayload
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class AccessTokenTest {

    @Test
    fun parsesLegacyKotlinAuthServiceToken() {
        val token = assertNotNull(AccessToken.parse(ALICE_TOKEN))
        assertEquals(ALICE_ID, token.subject)
        assertEquals("alice", token.username)
        assertEquals(LEGACY_ISSUER, token.issuer)
        assertEquals(1767139200L, token.issuedAt)
        assertEquals(1893427200L, token.expiresAt)
        assertEquals(listOf("user"), token.roles)
        assertEquals(emptyList(), token.allowedServices)
        assertEquals("jti-alice-1", token.jti)
        assertNull(token.audience)
        assertEquals(emptyList(), token.scopes)
        assertNull(token.tokenType)
    }

    @Test
    fun parsesRustAuthServiceToken() {
        val token = assertNotNull(AccessToken.parse(BOB_TOKEN))
        assertEquals(BOB_ID, token.subject)
        assertEquals("bob", token.username)
        assertEquals(RUST_ISSUER, token.issuer)
        assertEquals(1767139200L, token.issuedAt)
        assertEquals(1893427200L, token.expiresAt)
        assertEquals(listOf("user", "premium"), token.roles)
        assertEquals("jti-bob-1", token.jti)
        assertEquals("splitgoal", token.audience)
        assertEquals(listOf("openid"), token.scopes)
        assertEquals("ACCESS", token.tokenType)
    }

    @Test
    fun rejectsMalformedAndAlgNoneTokens() {
        assertNull(AccessToken.parse(""))
        assertNull(AccessToken.parse("not-a-jwt"))
        assertNull(AccessToken.parse("only.two"))
        assertNull(AccessToken.parse("a.b.c.d"))
        assertNull(AccessToken.parse(".."))
        assertNull(AccessToken.parse(NONE_ALG_TOKEN))
        assertNull(AccessToken.parse(jwtWithPayload("""{"iss":"auth_service"}""")))
        assertNull(AccessToken.parse(jwtWithPayload("""{"sub":"   "}""")))
        assertNull(AccessToken.parse(jwtWithPayload("""not-json""")))
    }

    @Test
    fun ignoresQuotedNumericClaims() {
        val token = assertNotNull(
            AccessToken.parse(jwtWithPayload("""{"sub":"$ALICE_ID","exp":"1600003600","iat":"123"}""")),
        )
        assertEquals(ALICE_ID, token.subject)
        assertNull(token.expiresAt)
        assertNull(token.issuedAt)
        assertFalse(token.isExpired(nowEpochSeconds = 2_000_000_000L))
    }

    @Test
    fun expiredTokenStillParsesAndReportsExpiryWithLeeway() {
        val token = assertNotNull(AccessToken.parse(EXPIRED_TOKEN))
        assertEquals(ALICE_ID, token.subject)
        assertEquals(1600003600L, token.expiresAt)

        assertTrue(token.isExpired(nowEpochSeconds = 1600003600L, leewaySeconds = 0))
        assertTrue(token.isExpired(nowEpochSeconds = 1600003590L, leewaySeconds = 30))
        assertFalse(token.isExpired(nowEpochSeconds = 1600003590L, leewaySeconds = 5))
        assertFalse(token.isExpired(nowEpochSeconds = 1600000000L, leewaySeconds = 30))
    }

    @Test
    fun base64UrlUsesUrlSafeAlphabetAndRoundTrips() {
        assertEquals("YWI-", base64Url("ab>"))
        assertEquals("YWI_", base64Url("ab?"))

        for (text in listOf("ab>", "ab?", "The Millers — 2026-12-30", "\u0000\u00FF\u1234")) {
            val encoded = base64Url(text)
            assertFalse(encoded.contains('+'), "no `+` outside the url-safe alphabet: $encoded")
            assertFalse(encoded.contains('/'), "no `/` outside the url-safe alphabet: $encoded")
            assertFalse(encoded.contains('='), "no padding `=` in unpadded base64url: $encoded")
            assertEquals(text, base64Decode(encoded), "round-trip failed for: $text")
        }
    }

    @Test
    fun parsesTokenWithUrlSafeCharactersInPayload() {
        val token = assertNotNull(
            AccessToken.parse(jwtWithPayload("""{"sub":"$ALICE_ID","username":"alice>bob?—test"}""")),
        )
        assertEquals("alice>bob?—test", token.username)
    }
}
