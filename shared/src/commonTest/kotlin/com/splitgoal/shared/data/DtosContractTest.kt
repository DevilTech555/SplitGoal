package com.splitgoal.shared.data

import com.splitgoal.shared.ALICE_ID
import com.splitgoal.shared.BOB_ID
import com.splitgoal.shared.COUPLE_ID
import com.splitgoal.shared.Route
import com.splitgoal.shared.StubApi
import com.splitgoal.shared.domain.AssigneeMode
import com.splitgoal.shared.domain.CheckResult
import com.splitgoal.shared.domain.CoupleStatus
import com.splitgoal.shared.domain.DayStatus
import com.splitgoal.shared.domain.InstanceStatus
import com.splitgoal.shared.domain.MemberRole
import com.splitgoal.shared.domain.PointReason
import com.splitgoal.shared.domain.RecurrenceType
import com.splitgoal.shared.domain.RedemptionStatus
import com.splitgoal.shared.domain.TaskType
import com.splitgoal.shared.network.SplitGoalApi
import kotlinx.coroutines.test.runTest
import kotlinx.datetime.number
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

class DtosContractTest {

    private val json = SplitGoalApi.defaultJson

    @Test
    fun unknownFutureKeysAreIgnored() = runTest {
        val grown = """
            {"id":"$ALICE_ID","display_name":"Alice","avatar_url":null,"push_token":null,
             "created_at":"2026-01-01T00:00:00Z","updated_at":"2026-01-01T00:00:00Z",
             "streak_freeze_cost":50,"some_future_thing":{"a":[1,2]}}
        """.trimIndent()
        val stub = StubApi(Route("GET", "/v1/users/me", grown))
        assertEquals(ALICE_ID, stub.api.currentUser().map().id)
    }

    /** A date the client cannot parse degrades to the 1st rather than dropping the day. */
    @Test
    fun unparseableDateDegradesToTheFirst() {
        assertEquals(1970, parseDate("not-a-date").year)
        // The one that would have been wrong: a two-digit month, misread as one digit.
        assertEquals(2026, parseDate("2026-13-45").year)
        assertEquals(12, parseDate("2026-12-30garbage").month.number)
        // The day is *not* salvaged — the contract is "the first of that month".
        assertEquals(1, parseDate("2026-12-30garbage").day)
        assertEquals(12, parseDate("2026-12").month.number, "a truncated date still has its month")
        assertEquals(1970, parseDate("99999-01-01").year, "extreme years fall back safely")
        assertEquals(1970, parseDate("0000-01-01").year, "year 0 falls back safely")
    }

    @Test
    fun unknownDayStatusMapsToNone() {
        assertEquals(DayStatus.PERFECT, "PERFECT".toDayStatus())
        assertEquals(DayStatus.PARTIAL, "PARTIAL".toDayStatus())
        assertEquals(DayStatus.MISSED, "MISSED".toDayStatus())
        assertEquals(DayStatus.NONE, "NONE".toDayStatus())
        assertEquals(DayStatus.NONE, "FROZEN_FUTURE_STATUS".toDayStatus())
    }

    // ------------------------------------------------------------ request path ---

    /**
     * `explicitNulls`, and why it is not the default.
     *
     * The backend's `SyncUserRequest` distinguishes an omitted field from an explicit
     * `null` (double-option) so the client can intentionally clear `avatar_url` or
     * `push_token`. Encoding nulls preserves that intent on the wire.
     */
    @Test
    fun syncUserRequestEncodesExplicitNulls() {
        val encoded = json.encodeToString(
            SyncUserRequest(display_name = "Alice", avatar_url = null, push_token = null, timezone = "UTC"),
        )
        val obj: JsonObject = json.parseToJsonElement(encoded).jsonObject
        assertTrue(obj.containsKey("avatar_url"), "avatar_url must be present on the wire")
        assertEquals(JsonNull, obj["avatar_url"])
        assertTrue(obj.containsKey("push_token"), "push_token must be present on the wire")
        assertEquals(JsonNull, obj["push_token"])
    }

    @Test
    fun snakeCaseRoundTripsMatchBackendContracts() {
        val coupleJson = """
            {
              "id": "$COUPLE_ID",
              "name": "Alice & Bob",
              "timezone": "America/New_York",
              "couple_xp": 250,
              "current_streak": 7,
              "longest_streak": 14,
              "streak_freezes_available": 2,
              "status": "ACTIVE",
              "members": [
                {
                  "user_id": "$ALICE_ID",
                  "role": "CREATOR",
                  "display_name": "Alice",
                  "points_balance": 120,
                  "joined_at": "2026-01-01T00:00:00Z"
                },
                {
                  "user_id": "$BOB_ID",
                  "role": "PARTNER",
                  "display_name": "Bob",
                  "avatar_url": "https://example.com/bob.png",
                  "points_balance": 90,
                  "joined_at": "2026-01-02T00:00:00Z"
                }
              ],
              "created_at": "2026-01-01T00:00:00Z"
            }
        """.trimIndent()
        val couple = json.decodeFromString<CoupleDto>(coupleJson).map()
        assertEquals(CoupleStatus.ACTIVE, couple.status)
        assertEquals(2, couple.members.size)
        assertEquals(MemberRole.CREATOR, couple.members[0].role)
        assertTrue(couple.isPaired())
        assertEquals(BOB_ID, couple.partner(ALICE_ID)?.userId)

        val dailyJson = """
            {
              "date": "2026-01-15",
              "tasks": [
                {
                  "instance_id": "inst-1",
                  "template_id": "tmpl-1",
                  "title": "Hydrate",
                  "task_type": "DUO",
                  "assignee_mode": "BOTH",
                  "recurrence_type": "DAILY",
                  "base_points": 10,
                  "status": "PARTIAL",
                  "points_awarded": 0,
                  "completions": [
                    {"user_id": "$ALICE_ID", "completed_at": "2026-01-15T08:00:00Z"}
                  ],
                  "completed_count": 1,
                  "points_to_award": 15,
                  "actionable_by_me": true
                }
              ]
            }
        """.trimIndent()
        val daily = json.decodeFromString<DailyViewDto>(dailyJson).map()
        assertEquals(1, daily.tasks.size)
        assertEquals(TaskType.DUO, daily.tasks[0].taskType)
        assertEquals(AssigneeMode.BOTH, daily.tasks[0].assigneeMode)
        assertEquals(RecurrenceType.DAILY, daily.tasks[0].recurrenceType)
        assertEquals(InstanceStatus.PARTIAL, daily.tasks[0].status)
        assertEquals(15, daily.tasks[0].pointsToAward)

        val freezeJson = """
            {"points_balance":70,"freeze_cost":50,"streak_freezes_available":1,"current_streak":7,"longest_streak":14}
        """.trimIndent()
        val freeze = json.decodeFromString<StreakFreezeDto>(freezeJson).map()
        assertEquals(70, freeze.pointsBalance)
        assertEquals(50, freeze.freezeCost)
        assertEquals(1, freeze.streakFreezesAvailable)

        val rewardJson = """
            {"id":"r1","couple_id":"$COUPLE_ID","created_by":"$ALICE_ID","title":"Movie Night","cost_points":100,"is_active":true,"created_at":"2026-01-01T00:00:00Z"}
        """.trimIndent()
        val reward = json.decodeFromString<RewardDto>(rewardJson).map()
        assertEquals(100, reward.costPoints)

        val redemptionJson = """
            {"id":"red1","reward_id":"r1","reward_title":"Movie Night","reward_cost_points":100,"redeemed_by":"$BOB_ID","status":"PENDING","redeemed_at":"2026-01-05T00:00:00Z"}
        """.trimIndent()
        val redemption = json.decodeFromString<RedemptionDto>(redemptionJson).map()
        assertEquals(RedemptionStatus.PENDING, redemption.status)

        val txJson = """
            {"id":"tx1","user_id":"$ALICE_ID","delta":15,"reason":"DUO_TASK","reference_id":"inst-1","created_at":"2026-01-05T00:00:00Z"}
        """.trimIndent()
        val tx = json.decodeFromString<PointTransactionDto>(txJson).map()
        assertEquals(PointReason.DUO_TASK, tx.reason)
        assertEquals(15, tx.delta)
    }

    @Test
    fun checkResultParserHandlesAllThreeShapes() {
        val completed = CheckResultParser.parse(
            CheckResponseDto(
                instance_id = "i1",
                status = "COMPLETED",
                points_awarded = 15,
                current_streak = 3,
                longest_streak = 5,
            ),
        )
        assertIs<CheckResult.Completed>(completed)
        assertEquals(15, completed.pointsAwarded)
        assertEquals(3, completed.currentStreak)

        val partial = CheckResultParser.parse(
            CheckResponseDto(
                instance_id = "i1",
                status = "PARTIAL",
                completed_count = 1,
                points_awarded = 0,
            ),
        )
        assertIs<CheckResult.Partial>(partial)
        assertEquals(1, partial.completedCount)

        val noop = CheckResultParser.parse(
            CheckResponseDto(
                instance_id = "i1",
                status = "COMPLETED",
                points_awarded = 0,
                noop = true,
            ),
        )
        assertIs<CheckResult.AlreadyComplete>(noop)
    }
}
