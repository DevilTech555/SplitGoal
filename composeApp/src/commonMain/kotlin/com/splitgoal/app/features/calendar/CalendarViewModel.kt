package com.splitgoal.app.features.calendar

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.splitgoal.app.network.EventHandlers
import com.splitgoal.app.network.EventSubscriptions
import com.splitgoal.app.network.collectEvents
import com.splitgoal.app.network.payloadOr
import com.splitgoal.app.network.tryApi
import com.splitgoal.app.ui.UiState
import com.splitgoal.shared.data.map
import com.splitgoal.shared.domain.CalendarSummary
import com.splitgoal.shared.network.ServerEvent
import com.splitgoal.shared.network.SplitGoalApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.datetime.isoDayNumber
import kotlinx.datetime.number
import kotlinx.datetime.toLocalDateTime
import kotlin.time.Clock

class CalendarViewModel(
    private val api: SplitGoalApi,
    private val meId: String,
) : ViewModel() {

    private val _month = MutableStateFlow(monthKey(today()))
    val month: StateFlow<String> = _month.asStateFlow()

    private val _summary = MutableStateFlow<UiState<CalendarSummary>>(UiState.Loading)
    val summary: StateFlow<UiState<CalendarSummary>> = _summary.asStateFlow()

    /**
     * The day the detail strip is drawn for.
     *
     * Nullable and not defaulted to today: opening the month shows the grid with no day
     * selected until the user taps one.
     */
    private val _selected = MutableStateFlow<LocalDate?>(null)
    val selected: StateFlow<LocalDate?> = _selected.asStateFlow()

    /** Every month that has answered, keyed like [month]. The in-memory cache. */
    private val cache = mutableMapOf<String, CalendarSummary>()

    private val _notices = MutableSharedFlow<String>(extraBufferCapacity = 4)
    val notices: SharedFlow<String> = _notices.asSharedFlow()

    init {
        load()
    }

    fun meId(): String = meId

    fun isCurrentMonth(): Boolean = _month.value == monthKey(today())

    fun select(date: LocalDate) {
        _selected.value = if (_selected.value == date) null else date
    }

    fun previousMonth() = back()

    fun nextMonth() = forward()

    fun back() {
        _month.value = shiftMonth(_month.value, -1)
        load()
    }

    fun forward() {
        if (isCurrentMonth()) return
        _month.value = shiftMonth(_month.value, +1)
        load()
    }

    // ----------------------------------------------------------------- events --

    /**
     * TASK-017 subscription. Only the viewed month and current month are evicted from [cache]
     * on partner activity, leaving historical months intact.
     */
    fun subscribe(events: SharedFlow<ServerEvent>, subscriptions: EventSubscriptions): Job =
        collectEvents(
            scope = viewModelScope,
            events = events,
            subscriptions = subscriptions,
            handlers = object : EventHandlers {
                override fun onPartnerTask(event: ServerEvent.TaskChecked) {
                    invalidate()
                }

                override fun onDuoCompleted(event: ServerEvent.DuoCompleted) {
                    invalidate()
                }

                override fun onResync(event: ServerEvent.Resync) {
                    invalidate()
                }
            },
        )

    /**
     * Evict the active month (and today's month, in case the user is browsing a past month)
     * from [cache] and immediately re-fetch the viewed month. Historical months remain cached,
     * and [_selected] is left alone so any open detail strip stays visible.
     */
    private fun invalidate() {
        cache.remove(_month.value)
        cache.remove(monthKey(today()))
        _notices.tryEmit(PARTNER_MOVED)
        load()
    }

    /**
     * Draw [month], fetching it if it is not already in [cache].
     *
     * A cache hit updates [_summary] synchronously so revisiting a month never flashes a spinner.
     */
    fun load() {
        val key = _month.value
        val known = cache[key]
        if (known != null) {
            _summary.value = UiState.Loaded(known)
            return
        }
        viewModelScope.launch {
            val previous = _summary.value.payloadOr(CalendarSummary(month = key, days = emptyList()))
            val result = tryApi { api.calendarSummary(month = key).map() }
            val found = result.value
            if (found != null) {
                cache[key] = found
                if (_month.value == key) {
                    _summary.value = UiState.Loaded(found)
                }
            } else if (_month.value == key) {
                _summary.value = UiState.Failed(result.error!!, restore = previous)
            }
        }
    }

    companion object {
        private const val PARTNER_MOVED = "Your partner updated today's progress."

        fun today(): LocalDate =
            Clock.System.now().toLocalDateTime(TimeZone.currentSystemDefault()).date
    }
}

internal fun monthKey(date: LocalDate): String =
    "${date.year.toString().padStart(4, '0')}-${date.month.number.toString().padStart(2, '0')}"

internal fun shiftMonth(key: String, deltaMonths: Int): String {
    val parts = key.split('-')
    val year = parts.getOrNull(0)?.toIntOrNull() ?: return key
    val month = parts.getOrNull(1)?.toIntOrNull() ?: return key
    val total = (year * 12 + (month - 1)) + deltaMonths
    val nextYear = total.floorDiv(12)
    val nextMonth = total.mod(12) + 1
    return "${nextYear.toString().padStart(4, '0')}-${nextMonth.toString().padStart(2, '0')}"
}

internal fun monthLabel(key: String): String {
    val parts = key.split('-')
    val year = parts.getOrNull(0)?.toIntOrNull() ?: return key
    val month = parts.getOrNull(1)?.toIntOrNull() ?: return key
    val name = MONTH_NAMES.getOrNull(month - 1) ?: return key
    return "$name $year"
}

/** Leading blank cells before [first] so columns align with `["S", "M", "T", "W", "T", "F", "S"]`. */
internal fun leadingBlanks(first: LocalDate): Int = first.dayOfWeek.isoDayNumber % 7

internal fun daysOfMonth(first: LocalDate): List<LocalDate> {
    val count = lengthOfMonth(first.year, first.month.number)
    return (1..count).map { day -> LocalDate(first.year, first.month.number, day) }
}

private fun lengthOfMonth(year: Int, month: Int): Int = when (month) {
    1, 3, 5, 7, 8, 10, 12 -> 31
    4, 6, 9, 11 -> 30
    2 -> if (isLeapYear(year)) 29 else 28
    else -> 30
}

private fun isLeapYear(year: Int): Boolean =
    (year % 4 == 0 && year % 100 != 0) || (year % 400 == 0)

private val MONTH_NAMES: List<String> = listOf(
    "January", "February", "March", "April", "May", "June",
    "July", "August", "September", "October", "November", "December",
)
