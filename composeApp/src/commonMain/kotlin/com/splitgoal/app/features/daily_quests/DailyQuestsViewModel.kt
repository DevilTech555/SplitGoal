package com.splitgoal.app.features.daily_quests

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.splitgoal.app.components.newIdempotencyKey
import com.splitgoal.app.network.EventHandlers
import com.splitgoal.app.network.EventSubscriptions
import com.splitgoal.app.network.collectEvents
import com.splitgoal.app.network.NO_COUPLE
import com.splitgoal.app.network.isNoCouple
import com.splitgoal.app.network.payloadOr
import com.splitgoal.app.network.tryApi
import com.splitgoal.app.network.why
import com.splitgoal.app.ui.Snapshot
import com.splitgoal.app.ui.UiState
import com.splitgoal.shared.data.CheckInstanceRequest
import com.splitgoal.shared.data.CreateTemplateRequest
import com.splitgoal.shared.data.map
import com.splitgoal.shared.domain.CheckResult
import com.splitgoal.shared.domain.Couple
import com.splitgoal.shared.domain.DailyTask
import com.splitgoal.shared.domain.DailyView
import com.splitgoal.shared.domain.InstanceStatus
import com.splitgoal.shared.domain.RecurrenceType
import com.splitgoal.shared.domain.TaskType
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

/**
 * TASK-014. Two loads and one optimistic write, and the write is the reason the class is
 * this shape.
 *
 * The screen shows two things that come from two endpoints: the couple, from `myCouple()`,
 * and today's instances, from `dailyView()`. They are two flows and not one, because a
 * couple can exist while the day has nothing in it — every template archived is a couple
 * with an empty list, and that is not a failure.
 *
 * [check] is the interesting one. The tap moves the row before the request leaves, and the
 * request either confirms it or [baseline] puts it back. The alternative — disabling the row
 * until the response — is correct and feels broken on a 400ms round trip, which is what a
 * phone on wifi looks like from here.
 *
 * **The rollback is a [Snapshot] and not a recomputation.** [baseline] holds the last list
 * the server sent, so a failed check restores exactly that rather than re-issuing
 * `dailyView()` and hoping it agrees. Re-fetching would also throw away the writes that are
 * still in flight beside it, which the snapshot does not.
 *
 * **`dailyView()` takes no date.** CON-003 is the reason: the day boundary belongs to
 * `couples.timezone`, so it is the *server* that decides which instances exist today, and a
 * client that passed its own `LocalDate.now()` would be re-deriving a number the server
 * already knows better. The one caller that does pass a date is the calendar backfill.
 */
class DailyQuestsViewModel(
    private val api: SplitGoalApi,
    private val meId: String,
) : ViewModel() {

    private val _couple = MutableStateFlow<UiState<Couple>>(UiState.Loading)
    val couple: StateFlow<UiState<Couple>> = _couple.asStateFlow()

    private val _today = MutableStateFlow<UiState<DailyView>>(UiState.Loading)
    val today: StateFlow<UiState<DailyView>> = _today.asStateFlow()

    /**
     * One Snackbar's worth of "the last write went wrong".
     *
     * A [SharedFlow] with no replay and not a `StateFlow`, because a message is not a state.
     * A `StateFlow` would re-emit the same failure to a collector that re-subscribed, and —
     * worse — would *swallow* the same failure twice in a row, since two identical values
     * through a conflated flow are one value. Tapping a task that fails twice in a row and
     * hearing about it once is the bug this avoids.
     */
    private val _notices = MutableSharedFlow<String>(extraBufferCapacity = 4)
    val notices: SharedFlow<String> = _notices.asSharedFlow()

    /**
     * The last list the server sent. What a failed check is rolled back to.
     *
     * Seeded with a [DailyView] and not with a nullable one, because [DailyView.date] is a
     * required `LocalDate` and the seed is never drawn: the first `dailyView()` replaces it,
     * and nothing reads the baseline before then.
     */
    private val baseline = Snapshot(DailyView(date = SEED_DATE, tasks = emptyList()))

    /** The instances a write is in flight on, so a double tap is a no-op and not a race. */
    private val inFlight = mutableSetOf<String>()

    /** The dialog's draft, held here and not in `remember` so a rotation keeps it. */
    private val _composer = MutableStateFlow(NewQuestDraft())
    val composer: StateFlow<NewQuestDraft> = _composer.asStateFlow()

    /**
     * Whether the dialog is on screen.
     *
     * A second flow and not a field on [NewQuestDraft]. The draft is a *form* — a blank one
     * is both "nothing is being composed" and "the composer is open with nothing typed in
     * it yet", and a flag that lived inside the form would have to be reset by every edit
     * that resets the form. Keeping it out means [openComposer] and [closeComposer] are the
     * only two writers of it, and a failed submit restores the draft's `busy` flag without
     * ever touching it.
     */
    private val _composerOpen = MutableStateFlow(false)
    val composerOpen: StateFlow<Boolean> = _composerOpen.asStateFlow()

    init {
        loadCouple()
        loadToday()
    }

    fun loadCouple() {
        viewModelScope.launch {
            val current = _couple.value
            val result = tryApi { api.myCouple().map() }
            _couple.value = when {
                result.value != null -> UiState.Loaded(result.value)
                // REQ-001's "no couple yet". A 404 here is the pairing screen and not an
                // error, so it becomes a [Loaded] couple that `isPaired()` rejects.
                result.error?.isNoCouple == true -> UiState.Loaded(NO_COUPLE)
                else -> UiState.Failed(result.error!!, restore = current.payloadOr(NO_COUPLE))
            }
        }
    }

    fun loadToday() {
        viewModelScope.launch {
            val current = _today.value
            val result = tryApi { api.dailyView().map() }
            val found = result.value
            if (found != null) {
                baseline.set(found)
                _today.value = UiState.Loaded(found)
            } else {
                // A couple with no templates still answers 200 with an empty list, so a
                // failure here is a real failure and not the unpaired case.
                _today.value = UiState.Failed(result.error!!, restore = current.payloadOr(baseline.get()))
            }
        }
    }

    /** Pull both. The tab's retry, and what a returned-from-background pull would call. */
    fun refresh() {
        loadCouple()
        loadToday()
    }

    /**
     * REQ-002/003. Optimistic, with a fresh idempotency key per attempt.
     *
     * The key is minted **per call** and not per row, because CON-004 is about the same
     * intent arriving twice — a retry of *this* call — and not about the same task being
     * checked on Tuesday and on Wednesday. A key cached per row would make a deliberate
     * uncheck-then-recheck a no-op.
     *
     * The optimistic row is written from the tap and the confirmed row from the
     * [CheckResult], so the two can disagree and the server wins. That is the whole reason
     * `Completed` carries `pointsAwarded` and `Partial` carries `completedCount`: the client
     * guesses `PENDING → COMPLETED`, and a duo task is really `PENDING → PARTIAL (1/2)`.
     */
    fun check(task: DailyTask) {
        if (task.instanceId in inFlight) return
        inFlight += task.instanceId
        val beforeRow = _today.value.payloadOr(baseline.get()).tasks.firstOrNull { it.instanceId == task.instanceId } ?: task
        applyOptimistic(task)

        viewModelScope.launch {
            val result = tryApi {
                api.checkInstance(
                    instanceId = task.instanceId,
                    request = CheckInstanceRequest(idempotency_key = newIdempotencyKey("check")),
                )
            }
            inFlight -= task.instanceId
            val outcome = result.value
            if (outcome != null) {
                applyConfirmed(task, outcome)
            } else {
                // Roll back only the targeted row so concurrent updates to other tasks are preserved.
                val latest = _today.value.payloadOr(baseline.get())
                val rolledBack = latest.replace(task.instanceId) { beforeRow }
                _today.value = UiState.Failed(result.error!!, restore = rolledBack)
                _notices.emit(result.error.why())
            }
        }
    }

    /**
     * The other half, and deliberately **not** optimistic.
     *
     * Unchecking is the rarer and less urgent direction, and an optimistic uncheck would
     * mean the row flickers back on a 409 — whereas a check that fails has already told the
     * user something they can act on. It also keeps one code path here that does not have
     * to guess at a status.
     */
    fun uncheck(task: DailyTask) {
        if (task.instanceId in inFlight) return
        inFlight += task.instanceId
        val beforeRow = _today.value.payloadOr(baseline.get()).tasks.firstOrNull { it.instanceId == task.instanceId } ?: task

        viewModelScope.launch {
            val result = tryApi { api.uncheckInstance(task.instanceId) }
            inFlight -= task.instanceId
            if (result.error == null) {
                // Update only the targeted row in the latest list to avoid clobbering concurrent updates.
                val latest = _today.value.payloadOr(baseline.get())
                val next = latest.replace(task.instanceId) { row ->
                    if (row.taskType == TaskType.DUO && row.status == InstanceStatus.COMPLETED) {
                        row.copy(
                            status = InstanceStatus.PARTIAL,
                            completedCount = 1,
                            pointsAwarded = 0,
                            completedAt = null,
                        )
                    } else {
                        row.copy(
                            status = InstanceStatus.PENDING,
                            completedCount = 0,
                            pointsAwarded = 0,
                            completedAt = null,
                        )
                    }
                }
                _today.value = UiState.Loaded(next)
                baseline.set(next)
            } else {
                val latest = _today.value.payloadOr(baseline.get())
                val rolledBack = latest.replace(task.instanceId) { beforeRow }
                // No `!!` on either line. `if (result.error == null)` has already narrowed
                // it in the else branch, and a val's smart cast survives to the next line.
                _today.value = UiState.Failed(result.error, restore = rolledBack)
                _notices.emit(result.error.why())
            }
        }
    }

    /**
     * REQ-008. The `409 NUDGE_TOO_SOON` cooldown response carries the retry explanation in its
     * message, so it is surfaced through the same Snackbar as any other failure rather than
     * being swallowed.
     */
    fun nudge(task: DailyTask) {
        if (task.instanceId in inFlight) return
        inFlight += task.instanceId
        viewModelScope.launch {
            val result = tryApi { api.nudgeInstance(task.instanceId) }
            inFlight -= task.instanceId
            if (result.error != null) _notices.emit(result.error.why())
        }
    }

    /**
     * Who is looking at the screen.
     *
     * An accessor and not a public field, because `meId` is a constructor parameter of a
     * class and the UI would otherwise be reading the constructor's shape. [PairingViewModel]
     * exposes it the same way, and the two are given the same value by the navigation graph.
     */
    fun meId(): String = meId

    // ------------------------------------------------------------ the composer --

    /**
     * Open with a blank form.
     *
     * Both open and close clear the draft, so the two are not the same function: a closed
     * composer holds nothing either, and clearing on the way out is what makes reopening show
     * an empty field rather than the quest that was just created.
     */
    fun openComposer() {
        _composer.value = NewQuestDraft()
        _composerOpen.value = true
    }

    fun closeComposer() {
        _composer.value = NewQuestDraft()
        _composerOpen.value = false
    }

    // ----------------------------------------------------------------- events --

    /**
     * TASK-017's subscription. Called once from the navigation graph, which owns the one
     * connection.
     *
     * The [Job] is returned and not held, because the collector's whole life is the
     * `LaunchedEffect` that started it and the scope that cancels it. Storing it here would be
     * a field nothing reads — a `viewModelScope` collector does not need to be cancelled by
     * hand, it is cancelled with the ViewModel.
     *
     * **A nudge is both shown and re-read, and the two are not redundant.** REQ-008 is the
     * reason: a nudge is only accepted against a `PARTIAL` duo task, so a nudge is always a
     * report that *one of the two has now done it*. The row is `1/2` on this screen and the
     * partner is asking for the second half, so the re-read is what finds out whether they
     * already got there — the same question
     * [ServerEvent.DuoCompleted] answers, from an event that says less. The notice names the
     * task, which is the one thing the re-read cannot say.
     *
     * [MutableSharedFlow.tryEmit] and not `emit` for the same reason it is one in
     * [com.splitgoal.shared.network.SplitGoalEventStream]: the handler is not a suspend
     * function, and a notice that has to wait behind a suspending emit is a notice that can
     * be lost to a collector that is between subscriptions. The buffer is four, as it is
     * everywhere else, and a fifth notice is dropped rather than queued.
     */
    fun subscribe(events: SharedFlow<ServerEvent>, subscriptions: EventSubscriptions): Job =
        collectEvents(
            scope = viewModelScope,
            events = events,
            subscriptions = subscriptions,
            handlers = object : EventHandlers {
                override fun onPartnerTask(event: ServerEvent.TaskChecked) {
                    loadToday()
                }

                /**
                 * The duo payout lands. Both reads, because a duo completion moves the points
                 * *and* the day: the row it completes is on this list and the streak it awards
                 * is on the pairing card.
                 */
                override fun onDuoCompleted(event: ServerEvent.DuoCompleted) {
                    loadCouple()
                    loadToday()
                }

                override fun onNudge(event: ServerEvent.PartnerNudge) {
                    _notices.tryEmit(nudgeText(event))
                    loadToday()
                }

                override fun onResync(event: ServerEvent.Resync) {
                    refresh()
                }
            },
        )

    fun onTitleChange(value: String) { _composer.value = _composer.value.copy(title = value) }
    fun onTaskTypeChange(value: TaskType) { _composer.value = _composer.value.copy(taskType = value) }

    fun onRecurrenceChange(value: RecurrenceType) {
        _composer.value = _composer.value.copy(recurrenceType = value)
    }

    /**
     * The stepper, in points.
     *
     * A delta's worth at a time and clamped here and not at the call site, because both
     * buttons compute it and a floor of one point is a domain fact: a zero-point quest would
     * make REQ-003's `base_points * 1.5` round to nothing for both partners.
     */
    fun onBasePointsChange(value: Int) {
        _composer.value = _composer.value.copy(basePoints = value.coerceIn(1, 1000))
    }

    /**
     * REQ-004's weekly days, toggled rather than set.
     *
     * Sorted on the way in so that `recurrence_days` is in a stable order no matter which
     * chip was tapped last, and so that the server's own ordering and the client's agree in
     * the logs. Empty is allowed — a weekly template with no days is the backend's 422 and
     * not the client's, and disabling Create on it would hide the reason.
     */
    fun onRecurrenceDayToggle(day: Int) {
        val draft = _composer.value
        val days = if (day in draft.recurrenceDays) {
            draft.recurrenceDays - day
        } else {
            draft.recurrenceDays + day
        }
        _composer.value = draft.copy(recurrenceDays = days.sorted())
    }

    /**
     * TASK-007's create side.
     *
     * A new template does not produce an instance until the materializer runs for it, which
     * for a `DAILY` template is the *next* `dailyView()` — so the list is reloaded and not
     * patched, and a task that is not there yet is the server's answer and not a dropped
     * write.
     */
    fun submitTemplate() {
        val draft = _composer.value
        val title = draft.title.trim()
        if (title.isEmpty() || draft.busy) return
        _composer.value = draft.copy(busy = true)
        viewModelScope.launch {
            val result = tryApi {
                api.createTemplate(
                    CreateTemplateRequest(
                        title = title,
                        task_type = draft.taskType,
                        recurrence_type = draft.recurrenceType,
                        // Sent for every recurrence and not only for `WEEKLY`. The backend
                        // ignores the column unless the type is `WEEKLY`, and a null here
                        // would be a second representation of "no days" next to the empty
                        // list the draft already holds.
                        recurrence_days = draft.recurrenceDays,
                        base_points = draft.basePoints,
                    ),
                ).map()
            }
            if (result.value != null) {
                closeComposer()
                loadToday()
            } else {
                _composer.value = draft.copy(busy = false)
                _notices.emit(result.error!!.why())
            }
        }
    }

    // ---------------------------------------------------------------- internals --

    /**
     * The nudge's Snackbar text.
     *
     * Resolved against the *drawn* list and not the event's own payload, which carries only an
     * [ServerEvent.PartnerNudge.instanceId] and no title. A task the user has scrolled past or
     * that was archived between the tap and the event still gets a notice — the fallback is the
     * task's own id and not silence, because a nudge that arrives and says nothing is the one
     * outcome the user cannot act on.
     *
     * The partner's message, when they typed one, wins over the bare "nudged you" line: it is
     * the only part of a nudge that is not derivable, and dropping it would be throwing away
     * the one thing the user meant to say.
     */
    private fun nudgeText(event: ServerEvent.PartnerNudge): String {
        val drawn = _today.value.payloadOr(baseline.get())
        val title = drawn.tasks.firstOrNull { it.instanceId == event.instanceId }?.title
        val said = event.message?.trim().orEmpty()
        return when {
            said.isNotEmpty() -> "$NUDGE_FROM said \"$said\""
            title != null -> "$title — $NUDGE_FROM nudged you"
            else -> "$NUDGE_FROM nudged you"
        }
    }

    /** Swap one row out. The list is a day's worth, so identity is enough. */
    private fun applyOptimistic(task: DailyTask) {
        val current = _today.value.payloadOr(baseline.get())
        _today.value = UiState.Loaded(
            current.replace(task.instanceId) { row ->
                if (row.taskType == TaskType.DUO) {
                    if (row.status == InstanceStatus.PARTIAL) {
                        // Second partner completing a PARTIAL duo task moves it to COMPLETED (2/2).
                        row.copy(
                            status = InstanceStatus.COMPLETED,
                            completedCount = 2,
                            pointsAwarded = row.pointsToAward,
                        )
                    } else {
                        // A duo task cannot be completed by one person. `PARTIAL (1/2)` is what
                        // REQ-003 says it becomes, and guessing `COMPLETED` here would light up
                        // 1.5× points the couple has not earned.
                        row.copy(status = InstanceStatus.PARTIAL, completedCount = 1)
                    }
                } else {
                    row.copy(status = InstanceStatus.COMPLETED, pointsAwarded = row.basePoints)
                }
            },
        )
    }

    /** The server's word, written over the guess. */
    private fun applyConfirmed(task: DailyTask, result: CheckResult) {
        val current = _today.value.payloadOr(baseline.get())
        val next = current.replace(task.instanceId) { row ->
            when (result) {
                is CheckResult.Completed -> row.copy(
                    status = InstanceStatus.COMPLETED,
                    pointsAwarded = result.pointsAwarded,
                )

                is CheckResult.Partial -> row.copy(
                    status = InstanceStatus.PARTIAL,
                    completedCount = result.completedCount,
                )

                // Already complete: the partner got there first, or a retry landed on a
                // write that had gone through. The row is already right, so only the points
                // are re-asserted and no notice is shown — this is not a failure.
                is CheckResult.AlreadyComplete -> row.copy(
                    status = InstanceStatus.COMPLETED,
                    pointsAwarded = row.pointsAwarded,
                )
            }
        }
        _today.value = UiState.Loaded(next)
        baseline.set(next)
    }
}

/**
 * One row, replaced by instance id.
 *
 * An extension here and not a method on [DailyView] because it is a UI concern: the domain
 * type is the same one the calendar and the tests read, and neither of them edits a row.
 */
private fun DailyView.replace(instanceId: String, transform: (DailyTask) -> DailyTask): DailyView =
    copy(tasks = tasks.map { if (it.instanceId == instanceId) transform(it) else it })

private val SEED_DATE: LocalDate = LocalDate(1970, 1, 1)

/**
 * How a nudge names its sender, in the one place that has to.
 *
 * A constant and not a literal in [DailyQuestsViewModel.nudgeText], because the string is the
 * only copy of the wording and the three branches above all end in it. "Your partner" and not a
 * name: [ServerEvent.PartnerNudge] carries `nudged_by` as an id and the couple's member list
 * would have to be searched for a display name, which is a lookup to make a Snackbar friendlier
 * and the id is already what the tap-through needs.
 */
private const val NUDGE_FROM = "Your partner"

/**
 * What the "new quest" dialog is holding.
 *
 * One data class and not three flows, because the dialog is one thing the user is doing and
 * a rotation should not restore half of it.
 */
data class NewQuestDraft(
    val title: String = "",
    val taskType: TaskType = TaskType.SOLO,
    val recurrenceType: RecurrenceType = RecurrenceType.DAILY,
    /** REQ-004's weekdays, `0 = Monday .. 6 = Sunday` (matching backend `iso_weekday`). Only read when [recurrenceType] is `WEEKLY`. */
    val recurrenceDays: List<Int> = listOf(0, 1, 2, 3, 4),
    val basePoints: Int = 10,
    val busy: Boolean = false,
)