package com.splitgoal.app

import com.splitgoal.shared.auth.StaticTokenProvider
import com.splitgoal.shared.network.ServerEvent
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
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.content.TextContent
import io.ktor.http.headersOf
import io.ktor.serialization.kotlinx.json.json
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow

const val ME_ID = "3f1a9c2e-7b64-4d08-9f1a-6c2d5e8b0a11"
const val PARTNER_ID = "9d40e7b1-2c85-4a3f-b6e0-1f7a3c9d2b54"
const val COUPLE_ID = "c1e2d3f4-a5b6-47c8-9d0e-1f2a3b4c5d6e"
const val TEST_TOKEN = "test-jwt-token"

private const val BUFFER = 16

sealed interface StubResponse {
    data class Json(val text: String) : StubResponse
    data class Error(val code: HttpStatusCode, val text: String) : StubResponse
}

class Route(
    private val method: String,
    private val pathContains: String,
    private val handler: (attempt: Int) -> StubResponse,
) {
    fun matches(request: HttpRequestData): Boolean =
        request.method.value == method && request.url.encodedPath.contains(pathContains)

    fun respond(attempt: Int): StubResponse = handler(attempt)
}

/**
 * In-memory HTTP mock + SSE event fan-out shared by `:composeApp` unit tests.
 *
 * Mirrors [com.splitgoal.shared.network.SplitGoalEventStream]'s zero-replay, `tryEmit`
 * fan-out: events sent before a subscriber attaches are dropped.
 */
class StubBackend(vararg routes: Route) {
    private val all = routes.toMutableList()
    val requests = mutableListOf<HttpRequestData>()

    private val eventFlow = MutableSharedFlow<ServerEvent>(extraBufferCapacity = BUFFER)

    /** The fan-out a subscription collects. */
    val events: SharedFlow<ServerEvent> get() = eventFlow

    /** Pushes one event at every subscriber. */
    fun send(event: ServerEvent): Boolean = eventFlow.tryEmit(event)

    fun add(route: Route): StubBackend = also { all += route }

    val lastRequest: HttpRequestData get() = requests.last()
    val callCount: Int get() = requests.size

    /** The last request's body as the wire saw it. Empty when the request had none. */
    val lastBody: String
        get() = (requests.last().body as? TextContent)?.text ?: ""

    val engine: MockEngine = MockEngine { request ->
        requests += request
        val route = all.lastOrNull { it.matches(request) }
        when (val response = route?.respond(requests.size - 1)) {
            null -> respondError(HttpStatusCode.NotFound, notFound(request))
            is StubResponse.Error -> respondError(
                response.code,
                response.text,
                headersOf(HttpHeaders.ContentType, "application/json"),
            )
            is StubResponse.Json -> respondJson(response.text)
        }
    }

    private fun MockRequestHandleScope.respondJson(text: String): HttpResponseData =
        respond(
            content = text,
            status = HttpStatusCode.OK,
            headers = headersOf(HttpHeaders.ContentType, "application/json"),
        )
}

private fun notFound(request: HttpRequestData): String =
    """{"error":{"code":"NOT_FOUND","message":"no stub for ${request.url.encodedPath}"}}"""

/**
 * A stub, the client over it, a token provider holding the same token, and the fan-out.
 */
class TestBackend(vararg routes: Route) {
    val backend = StubBackend(*routes)
    val api: SplitGoalApi = SplitGoalApi(
        config = SplitGoalConfig.LOCAL,
        httpClient = HttpClient(backend.engine) {
            expectSuccess = false
            install(ContentNegotiation) {
                json(SplitGoalApi.defaultJson)
            }
        },
        tokenProvider = StaticTokenProvider(TEST_TOKEN),
    )

    val events: SharedFlow<ServerEvent> get() = backend.events
    val lastRequest: HttpRequestData get() = backend.lastRequest
    val callCount: Int get() = backend.callCount
    val lastBody: String get() = backend.lastBody
    fun send(event: ServerEvent): Boolean = backend.send(event)
}

fun coupleJson(
    id: String = COUPLE_ID,
    name: String = "Us",
    status: String = "ACTIVE",
    streak: Int = 3,
    longestStreak: Int = 7,
    freezes: Int = 1,
    xp: Int = 120,
    myPoints: Int = 80,
    partnerPoints: Int = 60,
): String = """
{
  "id": "$id",
  "name": "$name",
  "timezone": "UTC",
  "couple_xp": $xp,
  "current_streak": $streak,
  "longest_streak": $longestStreak,
  "streak_freezes_available": $freezes,
  "status": "$status",
  "members": [
    {
      "user_id": "$ME_ID",
      "role": "CREATOR",
      "display_name": "Alice",
      "points_balance": $myPoints,
      "joined_at": "2026-01-01T00:00:00Z"
    },
    {
      "user_id": "$PARTNER_ID",
      "role": "PARTNER",
      "display_name": "Bob",
      "points_balance": $partnerPoints,
      "joined_at": "2026-01-01T00:00:00Z"
    }
  ],
  "created_at": "2026-01-01T00:00:00Z"
}
""".trimIndent()

fun taskJson(
    instanceId: String = "i1",
    templateId: String = "t1",
    title: String = "Evening walk",
    taskType: String = "SOLO",
    status: String = "PENDING",
    basePoints: Int = 10,
    pointsAwarded: Int = 0,
    completedCount: Int = 0,
    pointsToAward: Int = if (taskType == "DUO") (basePoints * 3) / 2 else basePoints,
    completedBy: List<String> = emptyList(),
): String {
    val completions = completedBy.joinToString(",") { uid ->
        """{"user_id":"$uid","completed_at":"2026-01-02T12:00:00Z"}"""
    }
    return """
    {
      "instance_id": "$instanceId",
      "template_id": "$templateId",
      "title": "$title",
      "task_type": "$taskType",
      "assignee_mode": "${if (taskType == "DUO") "BOTH" else "EITHER"}",
      "recurrence_type": "DAILY",
      "base_points": $basePoints,
      "status": "$status",
      "points_awarded": $pointsAwarded,
      "completions": [$completions],
      "completed_count": $completedCount,
      "points_to_award": $pointsToAward,
      "actionable_by_me": true
    }
    """.trimIndent()
}

fun dailyViewJson(
    date: String = "2026-01-02",
    tasks: List<String> = listOf(
        taskJson(instanceId = "i1", title = "Evening walk", taskType = "SOLO", basePoints = 10),
        taskJson(instanceId = "i2", title = "Cook dinner", taskType = "DUO", basePoints = 20),
    ),
): String = """{"date":"$date","tasks":[${tasks.joinToString(",")}]}"""

fun checkJson(
    kind: String,
    instanceId: String = "i1",
    points: Int = 0,
    completedCount: Int? = null,
): String = when (kind) {
    "ALREADY_COMPLETE" ->
        """{"instance_id":"$instanceId","status":"COMPLETED","points_awarded":0,"noop":true}"""
    "PARTIAL" ->
        """{"instance_id":"$instanceId","status":"PARTIAL","points_awarded":0,"completed_count":${completedCount ?: 1}}"""
    else ->
        """{"instance_id":"$instanceId","status":"COMPLETED","points_awarded":$points,"completed_count":${completedCount ?: 2}}"""
}

fun uncheckJson(instanceId: String = "i1", status: String = "PENDING"): String =
    """{"instance_id":"$instanceId","status":"$status"}"""

val STUB_PAIR: Array<Route> = arrayOf(
    Route("GET", "/v1/couples/me") { StubResponse.Json(coupleJson()) },
    Route("GET", "/v1/tasks/daily") { StubResponse.Json(dailyViewJson()) },
)
