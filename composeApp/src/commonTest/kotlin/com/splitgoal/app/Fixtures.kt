 * the bridge would have to be re-built by hand at every call site. Same `tryEmit`, no
 * detour. It also inherits the real thing's one sharp edge: with no subscriber and no
 * replay, an event sent before a subscription attaches is *dropped*, `send` still returns
 * true, and nothing says so.
 */
class StubBackend(vararg routes: Route) {
    private val all = routes.toMutableList()
    val requests = mutableListOf<HttpRequestData>()

    private val eventFlow = MutableSharedFlow<ServerEvent>(extraBufferCapacity = BUFFER)

    /** The fan-out a subscription collects. See the class KDoc. */
    val events: SharedFlow<ServerEvent> get() = eventFlow

    /** Pushes one event at every subscriber. Always true — see the class KDoc's last note. */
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

/**
 * The unmatched-route 404, with the path in the message.
 *
 * The alternative is a `NoSuchElementError` out of `first()`, which says the stub was
 * missing and nothing about which route was asked for.
 */
private fun notFound(request: HttpRequestData): String =
    """{"error":{"code":"NOT_FOUND","message":"no stub for ${request.url.encodedPath}"}}"""

/**
 * A stub, the client over it, a session that holds the same token, and the fan-out.
 *
 * The four are built together and not by four factories, because a ViewModel takes all four
 * and a test that built them separately would have three chances to give the client a
 * different token from the session's.
 */
class TestBackend(vararg routes: Route) {
    val backend = StubBackend(*routes)
    val api: SplitGoalApi = SplitGoalApi(
        config = SplitGoalConfig.LOCAL,
        httpClient = HttpClient(backend.engine) {
            expectSuccess = false