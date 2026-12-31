package com.splitgoal.app.features.daily_quests

import com.splitgoal.app.ME_ID
import com.splitgoal.app.PARTNER_ID
import com.splitgoal.app.Route
import com.splitgoal.app.STUB_PAIR
import com.splitgoal.app.StubResponse
import com.splitgoal.app.TestBackend
import com.splitgoal.app.checkJson
import com.splitgoal.app.coupleJson
import com.splitgoal.app.dailyViewJson
import com.splitgoal.app.taskJson
import com.splitgoal.app.ui.dataOrNull
import com.splitgoal.app.uncheckJson
import com.splitgoal.shared.domain.DailyTask
import com.splitgoal.shared.domain.InstanceStatus
import io.ktor.http.HttpStatusCode
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

@OptIn(ExperimentalCoroutinesApi::class)
class DailyQuestsViewModelTest {

    private val dispatcher = StandardTestDispatcher()

    @BeforeTest
    fun setUp() {
        Dispatchers.setMain(dispatcher)
    }

    @AfterTest
    fun tearDown() {
        Dispatchers.resetMain()
    }

    private fun DailyQuestsViewModel.row(instanceId: String): DailyTask =
        today.value.dataOrNull!!.tasks.first { it.instanceId == instanceId }

    private suspend fun awaitTodayLoaded(vm: DailyQuestsViewModel) {
        withContext(Dispatchers.Default) {
            withTimeout(2_000) {
                while (vm.today.value.dataOrNull == null) {
                    delay(5)
                }
            }
        }
    }

    private suspend fun awaitCalls(backend: TestBackend, count: Int) {
        withContext(Dispatchers.Default) {
            withTimeout(2_000) {
                while (backend.callCount < count) {
                    delay(5)
                }
            }
        }
    }

    @Test
    fun aCheckGoesToTheInstanceWithUuidIdempotencyKey() = runTest(dispatcher) {
        val backend = TestBackend(
            *STUB_PAIR,
            Route("POST", "i1/check") { StubResponse.Json(checkJson("COMPLETED", points = 15)) },
        )
        val vm = DailyQuestsViewModel(backend.api, ME_ID)
        runCurrent()
        awaitTodayLoaded(vm)

        vm.check(vm.row("i1"))
        awaitCalls(backend, 3)
        advanceUntilIdle()

        assertEquals("POST", backend.lastRequest.method.value)
        assertEquals("/v1/tasks/instances/i1/check", backend.lastRequest.url.encodedPath)

        val match = Regex(""""idempotency_key"\s*:\s*"([^"]+)"""").find(backend.lastBody)
        assertNotNull(match, "expected idempotency_key in request body: ${backend.lastBody}")
        val uuidV4 = Regex("^[0-9a-f]{8}-[0-9a-f]{4}-4[0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}$")
        assertTrue(uuidV4.matches(match.groupValues[1]), "expected UUID v4, got ${match.groupValues[1]}")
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
        awaitTodayLoaded(vm)

        vm.check(vm.row("i1"))
        vm.check(vm.row("i1"))
        awaitCalls(backend, 3)
        advanceUntilIdle()

        assertEquals(3, backend.callCount, "two reads and one check")
    }

    /** `AlreadyComplete` re-asserts the points and is **not** a failure. */
    @Test
    fun anAlreadyCompleteCheckShowsNoNotice() = runTest(dispatcher) {
        val backend = TestBackend(
            *STUB_PAIR,
            Route("POST", "i1/check") { StubResponse.Json(checkJson("ALREADY_COMPLETE")) },
        )
        val vm = DailyQuestsViewModel(backend.api, ME_ID)
        val notices = mutableListOf<String>()
        val collector = launch { vm.notices.collect { notices += it } }
        runCurrent()
        awaitTodayLoaded(vm)

        vm.check(vm.row("i1"))
        awaitCalls(backend, 3)
        advanceUntilIdle()

        assertEquals(InstanceStatus.COMPLETED, vm.row("i1").status)
        assertTrue(notices.isEmpty(), "expected no notice, got $notices")
        collector.cancel()
    }

    @Test
    fun checkingAPartialDuoTaskOptimisticallyCompletesWithTwoCompletions() = runTest(dispatcher) {
        val backend = TestBackend(
            Route("GET", "/v1/couples/me") { StubResponse.Json(coupleJson()) },
            Route("GET", "/v1/tasks/daily") {
                StubResponse.Json(
                    dailyViewJson(
                        tasks = listOf(
                            taskJson(
                                instanceId = "d1",
                                taskType = "DUO",
                                status = "PARTIAL",
                                basePoints = 20,
                                completedCount = 1,
                                completedBy = listOf(PARTNER_ID),
                            ),
                        ),
                    ),
                )
            },
            Route("POST", "d1/check") {
                StubResponse.Json(checkJson("COMPLETED", instanceId = "d1", points = 30, completedCount = 2))
            },
        )
        val vm = DailyQuestsViewModel(backend.api, ME_ID)
        runCurrent()
        awaitTodayLoaded(vm)

        vm.check(vm.row("d1"))
        val optimistic = vm.row("d1")
        assertEquals(InstanceStatus.COMPLETED, optimistic.status)
        assertEquals(2, optimistic.completedCount)
        assertEquals(30, optimistic.pointsAwarded)

        awaitCalls(backend, 3)
        advanceUntilIdle()
        assertEquals(InstanceStatus.COMPLETED, vm.row("d1").status)
        assertEquals(30, vm.row("d1").pointsAwarded)
    }

    @Test
    fun uncheckingACompletedDuoTaskRevertsToPartialWithOneCompletion() = runTest(dispatcher) {
        val backend = TestBackend(
            Route("GET", "/v1/couples/me") { StubResponse.Json(coupleJson()) },
            Route("GET", "/v1/tasks/daily") {
                StubResponse.Json(
                    dailyViewJson(
                        tasks = listOf(
                            taskJson(
                                instanceId = "d1",
                                taskType = "DUO",
                                status = "COMPLETED",
                                basePoints = 20,
                                pointsAwarded = 30,
                                completedCount = 2,
                                completedBy = listOf(PARTNER_ID, ME_ID),
                            ),
                        ),
                    ),
                )
            },
            Route("POST", "d1/uncheck") { StubResponse.Json(uncheckJson("d1", "PARTIAL")) },
        )
        val vm = DailyQuestsViewModel(backend.api, ME_ID)
        runCurrent()
        awaitTodayLoaded(vm)

        vm.uncheck(vm.row("d1"))
        awaitCalls(backend, 3)
        advanceUntilIdle()

        val after = vm.row("d1")
        assertEquals(InstanceStatus.PARTIAL, after.status)
        assertEquals(1, after.completedCount)
        assertEquals(0, after.pointsAwarded)
    }

    @Test
    fun aFailedCheckRollsBackOnlyTheTargetRow() = runTest(dispatcher) {
        val backend = TestBackend(
            *STUB_PAIR,
            Route("POST", "i1/check") {
                StubResponse.Error(
                    HttpStatusCode.InternalServerError,
                    """{"error":{"code":"BOOM","message":"server error"}}""",
                )
            },
            Route("POST", "i2/check") {
                StubResponse.Json(checkJson("PARTIAL", instanceId = "i2", completedCount = 1))
            },
        )
        val vm = DailyQuestsViewModel(backend.api, ME_ID)
        runCurrent()
        awaitTodayLoaded(vm)

        vm.check(vm.row("i2"))
        vm.check(vm.row("i1"))
        awaitCalls(backend, 4)
        advanceUntilIdle()

        assertEquals(InstanceStatus.PENDING, vm.row("i1").status)
        assertEquals(InstanceStatus.PARTIAL, vm.row("i2").status)
    }
}
