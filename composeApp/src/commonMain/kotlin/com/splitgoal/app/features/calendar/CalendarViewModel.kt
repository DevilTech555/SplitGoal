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
     * Nullable and not defaulted to today, because "today" is a fact about the clock and the
     * strip is a fact about a tap. Opening the app on a month with nothing selected shows the
     * grid and no detail, which is the truth; pre-selecting today would draw a detail for a day
     * nobody chose.
     */
    private val _selected = MutableStateFlow<LocalDate?>(null)
    val selected: StateFlow<LocalDate?> = _selected.asStateFlow()

    /** Every month that has answered, keyed like [month]. The in-memory cache. */
    private val cache = mutableMapOf<String, CalendarSummary>()

    /**
     * The one Snackbar's worth of "your partner just did something".
     *
     * A [SharedFlow] and not a `StateFlow`, for the reason it is one on the other two screens: a
     * notice is not a state. It is the only screen of the three that raises one from an event
     * rather than from a failed write, which is also why it has one at all.
     */
    private val _notices = MutableSharedFlow<String>(extraBufferCapacity = 4)
    val notices: SharedFlow<String> = _notices.asSharedFlow()

    init {
        load()
    }

    // ----------------------------------------------------------------- events --

    /**
     * TASK-017's subscription. Called once from the navigation graph, which owns the one
     * connection.
     *
     * **The cache is invalidated, and that is the whole handler.** [load] returns the cached
     * grid without a request when the month has been drawn before, which is correct for a
     * re-visit and wrong for an event: the event says the day changed and the cache is the thing
     * that would keep drawing the day as it was. Clearing it is what makes the [load] that
     * follows a request rather than a redraw.
     *
     * [cache] is emptied and not evicted by key, because the only key that can be stale is the
     * one on screen and the others are a history of months whose days are not moving. A
     * `DUO_COMPLETED` or a partner's `TASK_CHECKED` changes today; nothing else in the app
     * changes a past day, so the rest of the cache is correct to keep.
     *
     * **A nudge and a redemption are ignored.** Neither changes a day: a nudge is a request
     * against a `PARTIAL` task that is still `PARTIAL` on the grid, and a redemption is points.
     * The own-user filter is [EventSubscriptions]'s, and it is what keeps this screen quiet
     * about a check-off the user just made themselves — the grid the user is looking at already
     * says so, and the notice would be about their own tap.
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

                // Deliberately no `onNudge`. A nudge is a request against a `PARTIAL` task,
                // and a `PARTIAL` task is still `PARTIAL` on the grid — nothing a nudge does is
                // visible from a month, so a notice here would be the one event's worth of
                // noise on the one screen that has no row to point at.
            },
        )

    /**
     * Forget every drawn month, so the next [load] is a request.
     *
     * The current month is re-drawn immediately and the selection is left alone. A day the user
     * tapped is still the day they tapped; only the grid behind it is stale, and clearing
     * [_selected] here would close the detail strip under a grid that is about to be replaced.
     */
    private fun invalidate() {
        cache.clear()
        _notices.tryEmit(PARTNER_MOVED)
        load()
    }

    /**
     * Draw [month], fetching it if it has not been drawn before.
     *
     * The cache hit is synchronous and returns before any coroutine starts, so a month that
     * has been visited is never a spinner.
     */
    fun load() {
        val key = _month.value
        val known = cache[key]
        if (known != null) {
            _summary.value = UiState.Loaded(known)
            return
        }
        viewModelScope.launch {