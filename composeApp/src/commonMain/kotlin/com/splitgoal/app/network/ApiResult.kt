package com.splitgoal.app.network

import com.splitgoal.app.ui.UiState
import com.splitgoal.shared.domain.Couple
import com.splitgoal.shared.domain.CoupleStatus
import com.splitgoal.shared.network.ApiException
import kotlinx.coroutines.CancellationException
import kotlin.time.Instant

/**
 * Outcome wrapper for suspending API calls inside ViewModels.
 */
data class ApiResult<T>(
    val value: T? = null,
    val error: ApiException? = null,
) {
    val isSuccess: Boolean get() = error == null
    val isFailure: Boolean get() = error != null
}

/**
 * Execute [block] and map failures to [ApiResult.error].
 *
 * Always rethrows [CancellationException] so structured concurrency is never broken.
 */
suspend fun <T> tryApi(block: suspend () -> T): ApiResult<T> = try {
    ApiResult(value = block())
} catch (cancellation: CancellationException) {
    throw cancellation
} catch (api: ApiException) {
    ApiResult(error = api)
} catch (failure: Throwable) {
    ApiResult(
        error = ApiException.Network(
            message = failure.message ?: "Unexpected error",
            cause = failure,
        ),
    )
}

/** Human-readable error text for Snackbars and [com.splitgoal.app.components.ErrorState]. */
fun ApiException.why(): String = when (this) {
    is ApiException.Http -> message.ifBlank { "Request failed ($statusCode)" }
    is ApiException.Network -> message.ifBlank { "Network error. Check your connection." }
}

/** True when the backend indicates the signed-in user does not belong to a couple yet. */
val ApiException.isNoCouple: Boolean
    get() = this is ApiException.Http &&
        (statusCode == 404 || code == "NO_COUPLE" || code == "COUPLE_NOT_FOUND")

/** Sentinel unpaired couple used when `myCouple()` returns 404 / `NO_COUPLE`. */
val NO_COUPLE: Couple = Couple(
    id = "",
    name = "",
    timezone = "UTC",
    coupleXp = 0,
    currentStreak = 0,
    longestStreak = 0,
    streakFreezesAvailable = 0,
    status = CoupleStatus.PENDING,
    members = emptyList(),
    createdAt = Instant.fromEpochSeconds(0),
)

/**
 * Extract the current payload from a [UiState], or fall back to [default].
 *
 * The cast on [UiState.Failed] mirrors [com.splitgoal.app.ui.dataOrNull]; every screen stores
 * its own `T` into `restore`, so this is where the type comes back.
 */
@Suppress("UNCHECKED_CAST")
internal fun <T> UiState<T>.payloadOr(default: T): T = when (this) {
    is UiState.Loaded -> data
    is UiState.Restore -> restore
    is UiState.Failed -> (restore as? T) ?: default
    UiState.Loading -> default
}
