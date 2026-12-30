private class CoupleHolder(private val api: SplitGoalApi) {

    private val _state = MutableStateFlow<UiState<Couple>>(UiState.Loading)
    val state: StateFlow<UiState<Couple>> = _state.asStateFlow()

    private val _events = MutableSharedFlow<Unit>(replay = 1)
    val events: SharedFlow<Unit> = _events.asSharedFlow()

    fun load(scope: CoroutineScope) {
        scope.launch {
            val result = tryApi { api.myCouple() }
            val before = _state.value.dataOrNull
            _state.value = when {
                result.isSuccess -> UiState.Loaded(result.value!!.map())