package com.splitgoal.app.features.pairing

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.splitgoal.app.network.ApiResult
import com.splitgoal.app.network.isNoCouple
import com.splitgoal.app.network.payloadOr
import com.splitgoal.app.network.tryApi
import com.splitgoal.app.ui.Snapshot
import com.splitgoal.app.ui.UiState
import com.splitgoal.app.ui.dataOrNull
import com.splitgoal.shared.data.CreateCoupleRequest
import com.splitgoal.shared.data.JoinCoupleRequest
import com.splitgoal.shared.data.map
import com.splitgoal.shared.domain.Couple
import com.splitgoal.shared.network.SplitGoalApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/**
 * TASK-013's state, and the one screen whose *shape* depends on the result.
 *
 * Every other screen has one happy path and a failure. This one has three successes:
 *
 *  - **404** — no couple at all, so there is a code to make and a field to type one into.
 *  - **PENDING** — a couple with one member, so there is a code to read out.
 *  - **ACTIVE** — two members, and a partner to name.
 *
 * The first of those is a 404, which is why `UiState` has a `Restore` case and why
 * [PairingScreen] branches on the payload and not on whether the state is `Failed`. A 404
 * from `myCouple()` is REQ-001's "not paired yet" and the backend cannot emit it any other
 * way; reading it out of the error and drawing a create card would work, and would mean
 * every other screen that ever sees a 404 has to ask whether it is one of these.
 *
 * [create] and [join] are the only two writes, and both are only reachable from `None`.
 */
class PairingViewModel(
    private val api: SplitGoalApi,
    private val meId: String,
) : ViewModel() {

    private val _state = MutableStateFlow<UiState<PairingState>>(UiState.Loading)
    val state: StateFlow<UiState<PairingState>> = _state.asStateFlow()

    /**
     * The code being typed, one level down from the screen state.
     *
     * A separate flow and not a field on [PairingState] because a draft is not domain
     * data: it does not come from the server, it does not survive a reload, and threading
     * it through the same `when` as the couple would mean a keystroke re-rendering the
     * invite code.
     */
    private val _draft = MutableStateFlow("")
    val draft: StateFlow<String> = _draft.asStateFlow()

    /** The name being typed for a new couple. Same argument as [draft]. */
    private val _nameDraft = MutableStateFlow("")
    val nameDraft: StateFlow<String> = _nameDraft.asStateFlow()

    private val baseline = Snapshot<PairingState>(PairingState.None)

    init {
        load()
    }

    /** The user's id, for `partner(meId)`. Read once at construction from the session. */
    fun meId(): String = meId

    fun load() {
        viewModelScope.launch {
            val current = _state.value
            val result = tryApi { api.myCouple().map() }
            _state.value = when {
                result.value != null -> {
                    val found = PairingState.Findings(result.value)
                    baseline.set(found)
                    UiState.Loaded(found)
                }
                result.error?.isNoCouple == true -> {
                    baseline.set(PairingState.None)
                    UiState.Loaded(PairingState.None)
                }
                else -> UiState.Failed(result.error!!, restore = current.payloadOr(PairingState.None))
            }
        }
    }

    fun onDraftChange(value: String) {
        // Uppercased here and not only in the field, because the code is compared and
        // displayed uppercased and a lowercase draft in the flow would be a second spelling.
        _draft.value = value.trim().uppercase()
    }

    fun onNameChange(value: String) {
        _nameDraft.value = value
    }

    /**
     * REQ-001's create side.
     *
     * **No timezone is sent.** `couples.timezone` is adopted from the user's `syncUser`
     * while the couple is still PENDING, and `CreateCoupleRequest.timezone` is optional —
     * so leaving it out keeps the device's IANA zone out of the client entirely, which is
     * CON-003's rule applied to the one call where it would otherwise be tempting.
     */
    fun create() {
        val name = _nameDraft.value.trim()
        if (name.isEmpty() || busy()) return
        setBusy(creating = true)
        viewModelScope.launch {
            val result = tryApi { api.createCouple(CreateCoupleRequest(name = name)).map() }
            settle(result)
        }
    }

    /**
     * REQ-001's join side. A 400 is an expired or unknown code and a 409 is a full couple;
     * both are `ApiException.Http` and both are a message the user can act on, so both land
     * in the same Snackbar rather than two paths.
     */
    fun join() {
        val code = _draft.value.trim()
        if (code.isEmpty() || busy()) return
        setBusy(joining = true)
        viewModelScope.launch {
            val result = tryApi { api.joinCouple(JoinCoupleRequest(invite_code = code)).map() }
            settle(result)
        }
    }

    /** The write's outcome, in one place because both writes end the same three ways. */
    private fun settle(result: ApiResult<Couple>) {
        setBusy(creating = false, joining = false)
        when {
            result.value != null -> {
                val found = PairingState.Findings(result.value)
                baseline.set(found)
                _state.value = UiState.Loaded(found)
                _draft.value = ""
                _nameDraft.value = ""
            }
            else -> _state.value = UiState.Failed(result.error!!, restore = baseline.get())
        }
    }

    private val _creating = MutableStateFlow(false)
    val creating: StateFlow<Boolean> = _creating.asStateFlow()

    private val _joining = MutableStateFlow(false)
    val joining: StateFlow<Boolean> = _joining.asStateFlow()

    private fun busy(): Boolean = _creating.value || _joining.value

    private fun setBusy(creating: Boolean = false, joining: Boolean = false) {
        _creating.value = creating
        _joining.value = joining
        val current = _state.value.dataOrNull as? PairingState.Findings ?: return
        _state.value = UiState.Loaded(
            current.copy(createBusy = creating, joinBusy = joining),
        )
    }
}

/**
 * What the screen found.
 *
 * [None] is a *finding* and not the absence of one, which is why it is a case here and not
 * a null the screen has to unwrap. The two busy flags ride along on [Findings] because they
 * are only ever true of a couple that exists.
 */
sealed interface PairingState {
    data object None : PairingState

    data class Findings(
        val couple: Couple,
        val createBusy: Boolean = false,
        val joinBusy: Boolean = false,
    ) : PairingState
}