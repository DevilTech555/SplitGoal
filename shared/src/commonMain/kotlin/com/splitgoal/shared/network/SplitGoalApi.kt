package com.splitgoal.shared.network

import com.splitgoal.shared.auth.TokenProvider
import com.splitgoal.shared.data.CalendarSummaryDto
import com.splitgoal.shared.data.CheckInstanceRequest
import com.splitgoal.shared.data.CheckResponseDto
import com.splitgoal.shared.data.CheckResultParser
import com.splitgoal.shared.data.CoupleDto
import com.splitgoal.shared.data.CreateCoupleRequest
import com.splitgoal.shared.data.CreateRewardRequest
import com.splitgoal.shared.data.CreateTemplateRequest
import com.splitgoal.shared.data.DailyViewDto
import com.splitgoal.shared.data.HealthAuthDto
import com.splitgoal.shared.data.HealthDto
import com.splitgoal.shared.data.JoinCoupleRequest
import com.splitgoal.shared.data.NudgeRequest
import com.splitgoal.shared.data.RedeemRewardRequest
import com.splitgoal.shared.data.RedemptionDto
import com.splitgoal.shared.data.RewardDto
import com.splitgoal.shared.data.StreakFreezeDto
import com.splitgoal.shared.data.SyncUserRequest
import com.splitgoal.shared.data.TemplateDto
import com.splitgoal.shared.data.UncheckResponseDto
import com.splitgoal.shared.data.UpdateCoupleRequest
import com.splitgoal.shared.data.UpdateTemplateRequest
import com.splitgoal.shared.data.UserDto
import com.splitgoal.shared.domain.CheckResult
import io.ktor.client.HttpClient
import io.ktor.client.request.HttpRequestBuilder
import io.ktor.client.request.header
import io.ktor.client.request.parameter
import io.ktor.client.request.prepareGet
import io.ktor.client.request.request
import io.ktor.client.request.setBody
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsChannel
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpMethod
import io.ktor.http.contentType
import io.ktor.http.encodeURLPathPart
import io.ktor.http.isSuccess
import io.ktor.http.takeFrom
import io.ktor.utils.io.readUTF8Line
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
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
 * [ApiException] on non-2xx or transport errors, rather than returning a `Result`.
 */
class SplitGoalApi(
    private val config: SplitGoalConfig,
    private val httpClient: HttpClient,
    private val tokenProvider: TokenProvider,
    private val json: Json = defaultJson,
) {

    // --------------------------------------------------------- health / auth ---

    suspend fun health(): HealthDto =
        sendAndDecode(HttpMethod.Get, "/health", requireAuth = false)

    suspend fun healthAuth(): HealthAuthDto =
        sendAndDecode(HttpMethod.Get, "/v1/health/auth")

    // ----------------------------------------------------------------- users ---

    suspend fun syncUser(request: SyncUserRequest): UserDto =
        sendAndDecode(HttpMethod.Post, "/v1/users/sync") {
            jsonBody(request)
        }

    suspend fun currentUser(): UserDto =
        sendAndDecode(HttpMethod.Get, "/v1/users/me")

    // --------------------------------------------------------------- couples ---

    suspend fun createCouple(request: CreateCoupleRequest): CoupleDto =
        sendAndDecode(HttpMethod.Post, "/v1/couples") {
            jsonBody(request)
        }

    suspend fun joinCouple(request: JoinCoupleRequest): CoupleDto =
        sendAndDecode(HttpMethod.Post, "/v1/couples/join") {
            jsonBody(request)
        }

    suspend fun myCouple(): CoupleDto =
        sendAndDecode(HttpMethod.Get, "/v1/couples/me")

    suspend fun updateCouple(request: UpdateCoupleRequest): CoupleDto =
        sendAndDecode(HttpMethod.Patch, "/v1/couples/me") {
            jsonBody(request)
        }

    suspend fun buyStreakFreeze(): StreakFreezeDto =
        sendAndDecode(HttpMethod.Post, "/v1/couples/me/streak-freeze")

    // ----------------------------------------------------------------- tasks ---

    suspend fun createTemplate(request: CreateTemplateRequest): TemplateDto =
        sendAndDecode(HttpMethod.Post, "/v1/tasks/templates") {
            jsonBody(request)
        }

    suspend fun updateTemplate(templateId: String, request: UpdateTemplateRequest): TemplateDto =
        sendAndDecode(HttpMethod.Patch, "/v1/tasks/templates/${templateId.encodeURLPathPart()}") {
            jsonBody(request)
        }

    suspend fun dailyView(date: String? = null): DailyViewDto =
        sendAndDecode(HttpMethod.Get, "/v1/tasks/daily") {
            if (date != null) parameter("date", date)
        }

    suspend fun checkInstance(
        instanceId: String,
        request: CheckInstanceRequest = CheckInstanceRequest(),
    ): CheckResult {
        val dto: CheckResponseDto = sendAndDecode(
            HttpMethod.Post,
            "/v1/tasks/instances/${instanceId.encodeURLPathPart()}/check",
        ) {
            jsonBody(request)
        }
        return CheckResultParser.parse(dto)
    }

    suspend fun uncheckInstance(instanceId: String): UncheckResponseDto =
        sendAndDecode(
            HttpMethod.Post,
            "/v1/tasks/instances/${instanceId.encodeURLPathPart()}/uncheck",
        )

    suspend fun nudgeInstance(
        instanceId: String,
        request: NudgeRequest = NudgeRequest(),
    ) {
        sendUnit(
            HttpMethod.Post,
            "/v1/tasks/instances/${instanceId.encodeURLPathPart()}/nudge",
        ) {
            jsonBody(request)
        }
    }

    // -------------------------------------------------------------- calendar ---

    suspend fun calendarSummary(month: String? = null): CalendarSummaryDto =
        sendAndDecode(HttpMethod.Get, "/v1/calendar/summary") {
            if (month != null) parameter("month", month)
        }

    // --------------------------------------------------------------- rewards ---

    suspend fun listRewards(): List<RewardDto> =
        sendAndDecode(HttpMethod.Get, "/v1/rewards")

    suspend fun createReward(request: CreateRewardRequest): RewardDto =
        sendAndDecode(HttpMethod.Post, "/v1/rewards") {
            jsonBody(request)
        }

    suspend fun listRedemptions(): List<RedemptionDto> =
        sendAndDecode(HttpMethod.Get, "/v1/rewards/redemptions")

    suspend fun redeemReward(
        rewardId: String,
        request: RedeemRewardRequest = RedeemRewardRequest(),
    ): RedemptionDto =
        sendAndDecode(HttpMethod.Post, "/v1/rewards/${rewardId.encodeURLPathPart()}/redeem") {
            jsonBody(request)
        }

    suspend fun fulfillRedemption(redemptionId: String): RedemptionDto =
        sendAndDecode(
            HttpMethod.Post,
            "/v1/rewards/redemptions/${redemptionId.encodeURLPathPart()}/fulfill",
        )

    // -------------------------------------------------------------- realtime ---

    /**
     * Open the couple-scoped SSE stream at `GET /v1/events/stream` and invoke
     * [onEvent] for each complete frame.
     *
     * Throws [ApiException.Http] for non-2xx responses (so [SplitGoalEventStream]
     * can stop retrying on terminal statuses like 401/403/404) and
     * [ApiException.Network] on transport failures.
     */
    suspend fun events(onEvent: (ServerEvent) -> Unit) {
        try {
            httpClient.prepareGet {
                url { takeFrom(urlFor("/v1/events/stream")) }
                header(HttpHeaders.Accept, ContentType.Text.EventStream.toString())
                authenticated()
            }.execute { response ->
                ensureSuccess(response)

                val channel = response.bodyAsChannel()
                var eventName: String? = null
                val dataLines = mutableListOf<String>()

                fun dispatchFrame() {
                    if (dataLines.isNotEmpty()) {
                        val payload = dataLines.joinToString("\n")
                        val parsed = parseServerEvent(eventName, payload, json)
                        if (parsed != null) onEvent(parsed)
                    }
                    eventName = null
                    dataLines.clear()
                }

                while (true) {
                    val line = channel.readUTF8Line() ?: break
                    when {
                        line.isEmpty() -> dispatchFrame()
                        line.startsWith(':') -> Unit // SSE comment / keep-alive
                        line.startsWith("event:") -> eventName = line.removePrefix("event:").trim()
                        line.startsWith("data:") -> {
                            dataLines += line.removePrefix("data:").removePrefix(" ")
                        }
                    }
                }
                dispatchFrame()
            }
        } catch (cancellation: CancellationException) {
            throw cancellation
        } catch (api: ApiException) {
            throw api
        } catch (failure: Throwable) {
            throw ApiException.Network(
                message = failure.message ?: "Event stream connection failed",
                cause = failure,
            )
        }
    }

    // ------------------------------------------------------------- internals ---

    private suspend inline fun <reified T> sendAndDecode(
        httpMethod: HttpMethod,
        path: String,
        requireAuth: Boolean = true,
        noinline configure: HttpRequestBuilder.() -> Unit = {},
    ): T {
        val text = execute(httpMethod, path, requireAuth, configure)
        return try {
            json.decodeFromString<T>(text)
        } catch (cancellation: CancellationException) {
            throw cancellation
        } catch (failure: Throwable) {
            throw ApiException.Network(
                message = "Failed to decode response from $path: ${failure.message}",
                cause = failure,
            )
        }
    }

    private suspend fun sendUnit(
        httpMethod: HttpMethod,
        path: String,
        requireAuth: Boolean = true,
        configure: HttpRequestBuilder.() -> Unit = {},
    ) {
        execute(httpMethod, path, requireAuth, configure)
    }

    private suspend fun execute(
        httpMethod: HttpMethod,
        path: String,
        requireAuth: Boolean,
        configure: HttpRequestBuilder.() -> Unit,
    ): String {
        val response = try {
            httpClient.request {
                method = httpMethod
                url { takeFrom(urlFor(path)) }
                if (requireAuth) authenticated()
                configure()
            }
        } catch (cancellation: CancellationException) {
            throw cancellation
        } catch (api: ApiException) {
            throw api
        } catch (failure: Throwable) {
            throw ApiException.Network(
                message = failure.message ?: "Network request failed",
                cause = failure,
            )
        }

        ensureSuccess(response)
        return response.bodyAsText()
    }

    private suspend fun ensureSuccess(response: HttpResponse) {
        if (response.status.isSuccess()) return
        val rawBody = runCatching { response.bodyAsText() }.getOrNull()
        val parsedError = rawBody?.let(::extractErrorEnvelope)
        val headerCode = response.headers["x-error-code"]?.takeIf { it.isNotBlank() }
        throw apiException(
            statusCode = response.status.value,
            code = parsedError?.first ?: headerCode,
            message = parsedError?.second,
            body = rawBody,
        )
    }

    private fun extractErrorEnvelope(rawBody: String): Pair<String?, String?>? {
        val root = runCatching { json.parseToJsonElement(rawBody) as? JsonObject }.getOrNull() ?: return null
        val err = root["error"] as? JsonObject ?: root
        val code = (err["code"] as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() }
        val message = (err["message"] as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() }
        return code to message
    }

    /** The single place in the client that reads [tokenProvider]. */
    private suspend fun HttpRequestBuilder.authenticated() {
        val token = tokenProvider.currentToken()?.takeIf { it.isNotBlank() } ?: return
        header(HttpHeaders.Authorization, "Bearer $token")
    }

    private inline fun <reified T> HttpRequestBuilder.jsonBody(payload: T) {
        contentType(ContentType.Application.Json)
        setBody(json.encodeToString(payload))
    }

    private fun urlFor(path: String): String =
        "${config.baseUrl.trimEnd('/')}/${path.trimStart('/')}"

    companion object {
        /**
         * Shared JSON configuration for both Ktor ContentNegotiation and direct
         * DTO serialization.
         *
         * `encodeDefaults` and `explicitNulls` are enabled so requests such as
         * `SyncUserRequest(display_name, avatar_url = null)` transmit explicit
         * `null` values on the wire to match the backend's double-option semantics.
         */
        @OptIn(ExperimentalSerializationApi::class)
        val defaultJson: Json = Json {
            ignoreUnknownKeys = true
            encodeDefaults = true
            explicitNulls = true
            isLenient = true
        }
    }
}
