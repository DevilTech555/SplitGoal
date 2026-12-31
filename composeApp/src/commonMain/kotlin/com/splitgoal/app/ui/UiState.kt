package com.splitgoal.app.ui

import com.splitgoal.shared.network.ApiException
import kotlin.concurrent.Volatile

/**
 * The four states of a screen's data load.
 *
 * [Restore] and [Failed.restore] both exist so a failing refresh still has the previous value
 * to show, and the two are only distinguishable if the old value survives into the new
 * state. A screen that ignores [restore] and draws a spinner is free to.
 */
sealed interface UiState<out T> {
    data object Loading : UiState<Nothing>
    data class Restore<out T>(val restore: T) : UiState<T>
    data class Loaded<out T>(val data: T) : UiState<T>
    data class Failed(
        val error: ApiException,
        val restore: Any? = null,
    ) : UiState<Nothing>
}

/**
 * The payload, or null in the two states that have none.
 *
 * The cast on the [UiState.Failed] arm is unchecked and cannot be made checked: that case
 * is shared by every screen and types its `restore` as `Any?`, because only some of them
 * have a payload worth keeping. The cast is the price of one `dataOrNull` reading all four
 * states, and it is safe by construction — every screen puts its own `T` in.
 */
@Suppress("UNCHECKED_CAST")
val <T> UiState<T>.dataOrNull: T?
    get() = when (this) {
        is UiState.Loaded -> data
        is UiState.Restore -> restore
        is UiState.Failed -> (restore as? T)
        UiState.Loading -> null
    }

/**
 * The payload to *draw*, treating a refresh as "keep drawing what is there".
 *
 * [UiState.Restore] and [UiState.Failed] both resolve to their [restore], which is why
 * a screen can write `state.dataOrNull` in one place and get both right.
 */
val <T> UiState<T>.content: T?
    get() = dataOrNull

/** The error, if this state is a failure. What a Snackbar is built from. */
val <T> UiState<T>.errorOrNull: ApiException?
    get() = (this as? UiState.Failed)?.error

/**
 * The last good value, kept by the screens that write optimistically.
 *
 * Distinct from the `StateFlow` so a ViewModel can mutate the visible state optimistically
 * without losing the last server-confirmed baseline.
 */
class Snapshot<T>(initial: T) {
    @Volatile
    private var current: T = initial

    fun get(): T = current

    fun set(value: T) {
        current = value
    }
}
