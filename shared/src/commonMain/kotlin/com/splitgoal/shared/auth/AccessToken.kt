package com.splitgoal.shared.auth

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject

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