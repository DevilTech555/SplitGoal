    }

    /** A no-op means no crash: an empty handler set must be enough to dispatch through. */
    @Test
    fun theDefaultHandlersAreEnough() {
        val subscriptions = EventSubscriptions(ME_ID)
        subscriptions.dispatch(byPartner, object : EventHandlers {})
        subscriptions.dispatch(duo(), object : EventHandlers {})
        subscriptions.dispatch(nudge(), object : EventHandlers {})
        subscriptions.dispatch(redeemed(), object : EventHandlers {})
    }

    // ------------------------------------------------------------------ collectEvents --

    @Test
    fun collectEventsBridgesTheFlowToTheHandlers() = runTest {
        val events = MutableSharedFlow<ServerEvent>()
        val recorder = Recorder()
        collectEvents(this, events, EventSubscriptions(ME_ID).forMe(), recorder)

        events.emit(byPartner)
        events.emit(byMe)
        advanceUntilIdle()

        assertEquals(1, recorder.tasks.size)
    }

    /**
     * An event sent before the collector starts is dropped, not queued.
     *
     * Zero replay is `SplitGoalEventStream`'s contract and this is where it becomes visible: a
     * subscription that attaches late does not get a burst of everything it missed, which is
     * why every `subscribe` is paired with a `load()` rather than relying on a replay.
     */
    @Test
    fun anEventSentBeforeTheCollectorStartsIsDropped() = runTest {
        val events = MutableSharedFlow<ServerEvent>()
        val recorder = Recorder()

        events.emit(byPartner)
        advanceUntilIdle()

        collectEvents(this, events, EventSubscriptions(ME_ID).forMe(), recorder)
        advanceUntilIdle()

        assertEquals(0, recorder.calls)
    }

    @Test
    fun cancellingTheCollectorStopsTheDispatch() = runTest {