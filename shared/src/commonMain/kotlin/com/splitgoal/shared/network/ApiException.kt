package com.splitgoal.shared.network

/**
 * A non-2xx response, or a transport that never answered.
 *
 * The [code] is the backend's `error.code`, which is the part worth branching on:
 * `DUPLICATE_REDEMPTION` is a "someone got there first" the UI can explain, while
 * `ALREADY_COMPLETED` is a no-op, and both arrive as the same 409 or 200. It is
 * read from the response *body* first and the `x-error-code` header second, because
 * the body is the documented shape and the header is the same value duplicated for
 * clients that cannot parse a body they did not ask for.
 *
 * [ApiErrorCode] is a `String` typealias, not an enum. The backend's code list
 * grows when a route does, and an enum on the client would turn every new code into
 * a compile error in a file that has nothing else to do with that route — a
 * `NO_COUPLE` a client has never heard of would fail to decode the whole envelope
 * rather than arrive as an unrecognized code to be shown as a generic failure.
 */
typealias ApiErrorCode = String

sealed class ApiException : Exception() {

    /**
     * The server answered, and answered badly.
     *
     * [statusCode] is the HTTP status; [code] is the domain code, or null when the
     * body was not the envelope (a proxy's HTML error page, say).
     *
     * `message` is redeclared `override` on each subclass because a `data class`
     * cannot override an inherited `open val` and still generate its own
     * `componentN`/`copy`/`equals` for it — `Exception.message` is open, but an
     * override in the base is what lets both subclasses be data classes.
     */
    data class Http(
        val statusCode: Int,
        val code: ApiErrorCode?,
        override val message: String,
        /** The raw body, for the log. Truncated by the caller, not here. */
        val body: String? = null,
    ) : ApiException() {
        val isUnauthorized: Boolean get() = statusCode == 401
        val isNotFound: Boolean get() = statusCode == 404
        val isConflict: Boolean get() = statusCode == 409
    }

    /**
     * No answer at all — DNS, connection refused, timeout, or a body that was
     * truncated mid-flight.
     *
     * Separate from [Http] because the two call for different UI. A 503 is a
     * statement about the server; this is a statement about the connection, and
     * only this one is worth retrying on its own.
     */
    data class Network(
        override val message: String,
        /**
         * What the transport threw.
         *
         * `override` because `Throwable` already declares an open `cause`, and it is
         * passed to `super` as well — a caught `ApiException.Network` that is later
         * rethrown still carries its cause to the log.
         */
        override val cause: Throwable? = null,
    ) : ApiException()
}

/**
 * Map a status and body to an [ApiException].
 *
 * Kept as a function rather than a companion factory so the API client's error path
 * is one line, and so the body-parsing is testable without a client.
 */
internal fun apiException(statusCode: Int, code: ApiErrorCode?, message: String?, body: String?): ApiException =
    ApiException.Http(
        statusCode = statusCode,
        code = code,
        message = message?.takeIf { it.isNotBlank() } ?: defaultFor(statusCode),
        body = body,
    )

private fun defaultFor(statusCode: Int): String = when (statusCode) {
    401 -> "Not authenticated. The access token is missing or expired."
    403 -> "Not authorized for this resource."
    404 -> "Not found."
    409 -> "Conflict."
    422 -> "Validation failed."
    in 500..599 -> "Server error ($statusCode)."
    else -> "Request failed with status $statusCode."
}