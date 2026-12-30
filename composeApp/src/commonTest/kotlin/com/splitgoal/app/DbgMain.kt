package com.splitgoal.app

import com.splitgoal.app.features.daily_quests.DailyQuestsViewModel
import com.splitgoal.app.ui.content
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals

class DbgMain {
    private val dispatcher: TestDispatcher = StandardTestDispatcher()

    @BeforeTest fun setUp() = Dispatchers.setMain(dispatcher)
    @AfterTest fun tearDown() = Dispatchers.resetMain()

    private val pair: Array<Route> = arrayOf(
        Route("GET", "couples/me", COUPLE_JSON),
        Route("GET", "tasks/daily", DAILY_JSON),
    )

    private fun DailyQuestsViewModel.row2(id: String) =
        today.value.content!!.tasks.first { it.instanceId == id }

    @Test
    fun v1_main_then_runCurrent() = runTest(dispatcher) {
        var cr = "none"
        launch(Dispatchers.Main) { cr = "ran" }
        runCurrent()
        assertEquals("v1=$cr", "x")
    }

    @Test
    fun v2_main_then_advance() = runTest(dispatcher) {
        var cr = "none"
        launch(Dispatchers.Main) { cr = "ran" }
        advanceUntilIdle()
        assertEquals("v2=$cr", "x")
    }

    @Test
    fun v3_explicitDispatcher_then_advance() = runTest(dispatcher) {
        var cr = "none"
        launch(dispatcher) { cr = "ran" }
        advanceUntilIdle()
        assertEquals("v3=$cr", "x")
    }

    @Test
    fun v4_testScope_then_advance() = runTest(dispatcher) {
        var cr = "none"
        launch { cr = "ran" }
        advanceUntilIdle()
        assertEquals("v4=$cr", "x")
    }

    @Test
    fun v5_main_immediate_then_advance() = runTest(dispatcher) {
        var cr = "none"
        launch(Dispatchers.Main.immediate) { cr = "ran" }
        advanceUntilIdle()
        assertEquals("v5=$cr", "x")
    }

    @Test
    fun v6_api_main_then_runCurrent() = runTest(dispatcher) {
        val backend =
            TestBackend(Route("POST", "i1/check") { StubResponse.Json(checkJson("COMPLETED", points = 15)) })
        var cr = "none"
        launch(Dispatchers.Main) {
            cr = runCatching { backend.api.checkInstance("i1") }.fold({ "ok $it" }, { "threw $it" })
        }
        runCurrent()
        advanceUntilIdle()
        assertEquals("v6=$cr calls=${backend.callCount}", "x")
    }

    @Test
    fun v7_vmScope_check() = runTest(dispatcher) {
        val backend = TestBackend(
            *pair,
            Route("POST", "i1/check") { StubResponse.Json(checkJson("COMPLETED", points = 15)) },
        )
        val vm = DailyQuestsViewModel(backend.api, ME_ID)
        runCurrent()
        val before = vm.today.value
        vm.check(vm.row2("i1"))
        val afterDispatch = backend.callCount
        runCurrent()
        advanceUntilIdle()
        runCurrent()
        assertEquals(
            "before=$before afterDispatch=$afterDispatch calls=${backend.callCount} " +
                "row=${vm.row2("i1").status}/${vm.row2("i1").pointsAwarded}",
            "x",
        )
    }

    @Test
    fun v8_manual_load_in_scope() = runTest(dispatcher) {
        val backend = TestBackend(*pair)
        var cr = "none"
        val vm = DailyQuestsViewModel(backend.api, ME_ID)
        runCurrent()
        launch(Dispatchers.Main) {
            cr = runCatching { backend.api.dailyView() }.fold({ "ok" }, { "threw $it" })
        }
        runCurrent()
        advanceUntilIdle()
        assertEquals("v8=$cr calls=${backend.callCount} today=${vm.today.value}", "x")
    }
}