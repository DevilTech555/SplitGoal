@file:Suppress("unused")

package com.splitgoal.shared

import com.splitgoal.shared.auth.StaticTokenProvider
import com.splitgoal.shared.network.SplitGoalApi
import com.splitgoal.shared.network.SplitGoalConfig
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.MockRequestHandleScope
import io.ktor.client.engine.mock.respond
import io.ktor.client.engine.mock.respondError
import io.ktor.client.plugins.contentnegotiation.ContentNegotiation
import io.ktor.client.request.HttpRequestData
import io.ktor.client.request.HttpResponseData
import io.ktor.http.content.TextContent
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import io.ktor.serialization.kotlinx.json.json
import kotlin.time.Instant

/**
 * Shared scaffolding for the `commonTest` suite.
 *
 * In `commonTest` and not `commonMain` because the interesting fixture is the API
 * client itself, which is a `single` in the Koin graph and has to be built against a
 * fake engine — a test-only wiring.
 */

/** The Rust auth service's claim set. */
const val RUST_ISSUER = "auth_service"

/** The deployed Kotlin Ktor auth service. `AuthService`, not `auth_service`. */
const val LEGACY_ISSUER = "AuthService"

const val ALICE_ID = "3f1a9c2e-7b64-4d08-9f1a-6c2d5e8b0a11"
const val BOB_ID = "9d40e7b1-2c85-4a3f-b6e0-1f7a3c9d2b54"

/** A moment every fixture in the suite is built from, so a diff is a diff of one thing. */
val INSTANT: Instant = Instant.parse("2026-01-01T00:00:00Z")

const val COUPLE_ID = "c1e2d3f4-a5b6-47c8-9d0e-1f2a3b4c5d6e"

// ------------------------------------------------------------------- the tokens --
//
// Hand-built JWT *literals* rather than something that base64-encodes a map at
// test time, because then the encoder would be writing the input the decoder reads
// and a bug in one would be invisible in the other. The payload segments below are
// the two claim sets the app actually meets in development:
//
//   ALICE_TOKEN — the deployed Kotlin Ktor service. Seven claims:
//     sub, iss="AuthService", iat, exp, username, roles, allowed_services, jti
//   BOB_TOKEN — the Rust service. Ten claims, adding aud, scopes, token_type.
//
// The signatures are a constant string. Nothing verifies one — the client has no
// signing key and must not acquire one (CON-001) — but a third segment is still
// required for `split('.').size == 3` to be a test of the shape and not the text.

const val ALICE_TOKEN =
    "eyJhbGciOiJSUzI1NiIsInR5cCI6IkpXVCJ9." +
        "eyJzdWIiOiIzZjFhOWMyZS03YjY0LTRkMDgtOWYxYS02YzJkNWU4YjBhMTEiLCJpc3MiOiJBdXRoU2VydmljZSIsImlh" +
        "dCI6MTc2NzEzOTIwMCwiZXhwIjoxODkzNDI3MjAwLCJ1c2VybmFtZSI6ImFsaWNlIiwicm9sZXMiOlsidXNlciJdLCJh" +
        "bGxvd2VkX3NlcnZpY2VzIjpbXSwianRpIjoianRpLWFsaWNlLTEifQ" +
        ".c2lnbmF0dXJl"

const val BOB_TOKEN =
    "eyJhbGciOiJSUzI1NiIsInR5cCI6IkpXVCJ9." +
        "eyJzdWIiOiI5ZDQwZTdiMS0yYzg1LTRhM2YtYjZlMC0xZjdhM2M5ZDJiNTQiLCJ1c2VybmFtZSI6ImJvYiIsImlzcyI6ImF1" +
        "dGhfc2VydmljZSIsImlhdCI6MTc2NzEzOTIwMCwiZXhwIjoxODkzNDI3MjAwLCJqdGkiOiJqdGktYm9iLTEiLCJyb2xlcyI6WyJ1" +
        "c2VyIiwicHJlbWl1bSJdLCJhdWQiOiJzcGxpdGdvYWwiLCJzY29wZXMiOlsib3BlbmlkIl0sInRva2VuX3R5cGUiOiJBQ0NFU1Mi" +
        "fQ.c2lnbmF0dXJl"

/** Structurally valid, `exp` in 2020. */
const val EXPIRED_TOKEN =
    "eyJhbGciOiJSUzI1NiIsInR5cCI6IkpXVCJ9." +
        "eyJzdWIiOiIzZjFhOWMyZS03YjY0LTRkMDgtOWYxYS02YzJkNWU4YjBhMTEiLCJpc3MiOiJhdXRoX3NlcnZpY2UiLCJp" +
        "YXQiOjE2MDAwMDAwMDAsImV4cCI6MTYwMDAwMzYwMCwianRpIjoianRpLW9sZCJ9.c2lnbmF0dXJl"

/** `alg: none` — the forged-token header. Rejected at parse, not at verification. */
const val NONE_ALG_TOKEN =
    "eyJhbGciOiJub25lIiwidHlwIjoiSldUIn0." +
        "eyJzdWIiOiIzZjFhOWMyZS03YjY0LTRkMDgtOWYxYS02YzJkNWU4YjBhMTEiLCJpc3MiOiJhdXRoX3NlcnZpY2UifQ" +
        ".c2lnbmF0dXJl"

/**
 * A JWT whose payload is this exact string.
 *
 * For the tests that need a *specific* payload — a missing `sub`, a quoted `exp` —
 * without spelling out twenty lines of base64. [base64Url] is written out here rather
 * than taken from `kotlin.io.encoding.Base64.UrlSafe`, which would do it, precisely so
 * that the round-trip tests the client's own [com.splitgoal.shared.auth.base64Decode].
 */
fun jwtWithPayload(payload: String): String =
    "${base64Url("""{"alg":"RS256","typ":"JWT"}""")}.${base64Url(payload)}.c2lnbmF0dXJl"

private const val ALPHABET = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789-_"

/**
 * Standard base64 to the URL-safe alphabet, unpadded.
 *
 * Every byte is masked with `0xFF`, and the third one was not — which is a two-character
 * difference with a large blast radius. An unmasked `bytes[i].toInt()` is *negative* for
 * any byte ≥ 0x80, and OR-ing a negative into the chunk sets its high 24 bits to 1, which
 * is exactly where the other two bytes live. The group `E2 80 94` therefore encoded as
 * `____` instead of `4oCU`: not a corrupted third byte, the *first two* silently
 * overwritten.
 *
 * It survived until a test fed it a non-ASCII string, because every JWT segment before
 * then was base64 of ASCII JSON, and ASCII never goes negative.
 *
 * Written out rather than taken from `kotlin.io.encoding.Base64.UrlSafe`, which would do
 * it, precisely so that the round-trip tests the client's own decoder rather than
 * comparing the stdlib to itself.
 */
fun base64Url(value: String): String {
    val bytes = value.encodeToByteArray()
    val out = StringBuilder()
    var i = 0
    while (i < bytes.size) {
        val chunk = (bytes[i].toInt() and 0xFF shl 16) or
            ((if (i + 1 < bytes.size) bytes[i + 1].toInt() else 0) and 0xFF shl 8) or
            ((if (i + 2 < bytes.size) bytes[i + 2].toInt() else 0) and 0xFF)
        out.append(ALPHABET[(chunk ushr 18) and 0x3F])
        out.append(ALPHABET[(chunk ushr 12) and 0x3F])
        if (i + 1 < bytes.size) out.append(ALPHABET[(chunk ushr 6) and 0x3F])
        if (i + 2 < bytes.size) out.append(ALPHABET[chunk and 0x3F])
        i += 3
    }
    return out.toString()
}

// ------------------------------------------------------------------- the stub ----

/** What a stubbed route answers with. */
sealed interface StubResponse {
    data class Json(val text: String) : StubResponse
    data class Error(val code: HttpStatusCode, val text: String) : StubResponse
}

/** A single route rule for [StubApi]. */
class Route(
    private val method: String,
    private val path: String,
    private val responder: (Int) -> StubResponse,
) {
    constructor(method: String, path: String, jsonBody: String) : this(
        method = method,
        path = path,
        responder = { StubResponse.Json(jsonBody) },
    )

    fun matches(request: HttpRequestData): Boolean =
        request.method.value.equals(method, ignoreCase = true) &&
            request.url.encodedPath == path

    fun respond(callIndex: Int): StubResponse = responder(callIndex)
}

/** A lightweight [SplitGoalApi] wired over Ktor's [MockEngine]. */
class StubApi(vararg routes: Route, token: String? = ALICE_TOKEN) {
    val requests = mutableListOf<HttpRequestData>()
    private val routeList = routes.toList()

    val engine: MockEngine = MockEngine { request ->
        requests += request
        val route = routeList.lastOrNull { it.matches(request) }
        when (val response = route?.respond(requests.size - 1)) {
            null -> respondError(
                HttpStatusCode.NotFound,
                """{"error":{"code":"NOT_FOUND","message":"no stub for ${request.url.encodedPath}"}}""",
                headersOf(HttpHeaders.ContentType, "application/json"),
            )

            is StubResponse.Error -> respondError(
                response.code,
                response.text,
                headersOf(HttpHeaders.ContentType, "application/json"),
            )

            is StubResponse.Json -> respond(
                content = response.text,
                status = HttpStatusCode.OK,
                headers = headersOf(HttpHeaders.ContentType, "application/json"),
            )
        }
    }

    val api: SplitGoalApi = SplitGoalApi(
        config = SplitGoalConfig.LOCAL,
        httpClient = HttpClient(engine) {
            expectSuccess = false
            install(ContentNegotiation) {
                json(SplitGoalApi.defaultJson)
            }
        },
        tokenProvider = StaticTokenProvider(token),
    )
}
