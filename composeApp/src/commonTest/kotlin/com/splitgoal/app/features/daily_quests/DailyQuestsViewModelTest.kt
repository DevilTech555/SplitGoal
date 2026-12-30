    @Test
    fun aCheckGoesToTheInstance() = runTest(dispatcher) {
        val backend = TestBackend(
            *STUB_PAIR,
            Route("POST", "i1/check") { StubResponse.Json(checkJson("COMPLETED", points = 15)) },
        )
        val vm = DailyQuestsViewModel(backend.api, ME_ID)
        runCurrent()
        advanceUntilIdle()
        runCurrent()


        vm.check(vm.row("i1"))
        advanceUntilIdle()
        runCurrent()

        assertEquals("POST", backend.lastRequest.method.value)
        assertEquals("/api/tasks/instances/i1/check", backend.lastRequest.url.encodedPath)
    }

    /** The `inFlight` guard: a double tap is two `check`s before the first has answered. */
    @Test
    fun aDoubleTapSendsOneRequest() = runTest(dispatcher) {
        val backend = TestBackend(
            *STUB_PAIR,
            Route("POST", "i1/check") { StubResponse.Json(checkJson("COMPLETED", points = 15)) },
        )
        val vm = DailyQuestsViewModel(backend.api, ME_ID)
        runCurrent()

        vm.check(vm.row("i1"))
        vm.check(vm.row("i1"))
        runCurrent()

        assertEquals(3, backend.callCount, "two reads and one check")
    }

    /** `AlreadyComplete` re-asserts the points and is **not** a failure. */
    @Test
    fun anAlreadyCompleteCheckShowsNoNotice() = runTest(dispatcher) {
        lateinit var vm: DailyQuestsViewModel
        val backend = TestBackend(
            *STUB_PAIR,
            Route("POST", "i1/check") { StubResponse.Json(checkJson("ALREADY_COMPLETE")) },
        )