import io.ktor.client.request.header
import io.ktor.client.request.HttpRequestBuilder
import io.ktor.client.request.parameter
import io.ktor.client.request.request
import io.ktor.client.request.setBody
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpMethod
import io.ktor.http.isSuccess
import io.ktor.http.takeFrom
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

/**
 * Every route the backend exposes.
 *
 * **Token wiring (KMP-003).** A `TokenProvider` is passed to the constructor and
 * read in exactly one place — [authenticated] — so no call site names a header, no
 * interceptor holds a token, and a test can substitute the provider without
 * touching the client. The backend does the same thing from the other side: its
 * `AuthUser` extractor is "the only place a token is read".
 *
 * **Methods are suspending and return the domain or DTO directly**, throwing
 * [ApiException] otherwise, rather than returning a `Result`. The exception is the
 * shape Ktor's own plugins and the mock engine already speak, and the call sites are
 * ViewModels that are already in a `try`.
 *
 * Two kinds of return value, and the split is intentional:
 *  - the **read** endpoints map DTO → domain here, because a `CalendarDay` is
 *    useless to a Compose list as a `CalendarDayDto`;
 *  - the **write** endpoints return the DTO, because the caller is about to hand it
 *    to a mapper anyway and the mapping is the same call.
 *
 * [httpClient] and [tokenProvider] are constructor parameters with no defaults so
 * that [SplitGoalApi] is trivially fakeable — [com.splitgoal.shared.network.ApiTest]
 * builds one over `MockEngine` and a fixed token.
 */
class SplitGoalApi(
    private val config: SplitGoalConfig,
    private val httpClient: HttpClient,
    private val tokenProvider: TokenProvider,
    private val json: Json = defaultJson,
) {

    /**
     * Serialize idempotency keys and 409s correctly under a slow network.
     *