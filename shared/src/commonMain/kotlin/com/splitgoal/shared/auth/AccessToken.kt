package com.splitgoal.shared.auth

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.longOrNull

/**
 * The access token the auth server issues, decoded.
 *
 * **This does not verify anything.** SplitGoal has no signing key and must not
 * acquire one — the auth server is the authority (CON-001) and the backend
 * re-verifies every request. The client parses claims for two reasons only: to know
 * *which* user it is before the first response arrives, and to read `exp` so it can
 * refresh rather than send a token it already knows is dead.
 *
 * A client that verified here would need the JWKS, a cache of it, clock-skew
 * handling and a revocation story — all of which the server already has, and none
 * of which would change a decision the client makes. The one thing signature
 * checking would add is protection against a *malicious local* token, and that is a
 * threat to the client's own keychain, not to the API.
 *
 * Expired is therefore not the same as invalid, and neither is refused at this
 * layer: [AccessToken.parse] is lenient and returns the claims it can read, while
 * [isExpired] answers the one question the caller actually has.
 *
 * Both issuers are understood, because the deployed auth server is the pre-migration
 * Kotlin Ktor one and its tokens carry seven claims, not the Rust service's ten:
 * `sub, iss, iat, exp, username, roles, allowed_services, jti`. The client reads the
 * intersection and treats the Rust-only `aud`/`scopes`/`token_type` as absent.
 */
data class AccessToken(
    val subject: String,
    val username: String? = null,
    val issuer: String? = null,
    val issuedAt: Long? = null,
    val expiresAt: Long? = null,
    val jti: String? = null,
    val roles: List<String> = emptyList(),
    val allowedServices: List<String> = emptyList(),
    val audience: String? = null,
    val scopes: List<String> = emptyList(),
    val tokenType: String? = null,
) {
    /**
     * Whether this token has expired at [nowEpochSeconds], accounting for [leewaySeconds].
     *
     * A token with no `exp` claim is treated as non-expiring (`false`) here because
     * the client only refreshes proactively when it actually knows the expiry time;
     * the server remains the authority on token validity.
     */
    fun isExpired(nowEpochSeconds: Long, leewaySeconds: Long = 30): Boolean {
        val exp = expiresAt ?: return false
        return nowEpochSeconds + leewaySeconds >= exp
    }

    companion object {
        private val json = Json { ignoreUnknownKeys = true }

        /**
         * Leniently decode a three-segment JWT without verifying its signature.
         *
         * Rejects malformed strings, `alg: "none"` headers, non-JSON segments, and
         * tokens without a non-blank string `sub` claim. Expired tokens are still
         * returned so the caller can decide whether to refresh.
         */
        fun parse(raw: String): AccessToken? {
            val parts = raw.trim().split('.')
            if (parts.size != 3) return null
            if (parts.any { it.isBlank() }) return null

            val header = decodeSegmentJson(parts[0]) ?: return null
            val alg = (header["alg"] as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull
            if (alg != null && alg.equals("none", ignoreCase = true)) return null

            val payload = decodeSegmentJson(parts[1]) ?: return null
            val subject = payload.stringClaim("sub")?.takeIf { it.isNotBlank() } ?: return null

            return AccessToken(
                subject = subject,
                username = payload.stringClaim("username"),
                issuer = payload.stringClaim("iss"),
                issuedAt = payload.longClaim("iat"),
                expiresAt = payload.longClaim("exp"),
                jti = payload.stringClaim("jti"),
                roles = payload.stringListClaim("roles"),
                allowedServices = payload.stringListClaim("allowed_services"),
                audience = payload.stringClaim("aud"),
                scopes = payload.stringListClaim("scopes"),
                tokenType = payload.stringClaim("token_type"),
            )
        }

        private fun decodeSegmentJson(segment: String): JsonObject? {
            val decoded = runCatching { base64Decode(segment) }.getOrNull() ?: return null
            if (decoded.isBlank()) return null
            return runCatching { json.parseToJsonElement(decoded).jsonObject }.getOrNull()
        }

        private fun JsonObject.stringClaim(key: String): String? =
            (this[key] as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull

        private fun JsonObject.longClaim(key: String): Long? =
            (this[key] as? JsonPrimitive)?.takeUnless { it.isString }?.longOrNull

        private fun JsonObject.stringListClaim(key: String): List<String> =
            (this[key] as? JsonArray)
                ?.mapNotNull { (it as? JsonPrimitive)?.takeIf { p -> p.isString }?.contentOrNull }
                ?: emptyList()
    }
}

/**
 * Decode a base64 or base64url-encoded JWT segment into UTF-8 text.
 *
 * Platform actuals live in `Base64.android.kt` and `Base64.ios.kt`.
 */
expect fun base64Decode(input: String): String
