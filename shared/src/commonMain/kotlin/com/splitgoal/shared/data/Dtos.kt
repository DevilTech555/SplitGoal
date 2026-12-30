data class CreateRewardRequest(val title: String, val cost_points: Int)

@Serializable
data class RedeemRewardRequest(val idempotency_key: String? = null)

/**
 * The check-off response, which is three shapes in one JSON object.
 *
 * Decoded from the raw [JsonObject] by [CheckResultParser] rather than as a
 * polymorphic type, because the backend does not tag it: `status` is COMPLETED or
 * PARTIAL, `completed_count` is present on one and absent on the other, and `noop`
 * is only on the third. `points_awarded` defaults to 0 because the PARTIAL and
 * noop branches both send it as 0 or omit it.
 */
@Serializable
data class CheckResponseDto(
    val instance_id: String,
    val status: String,
    val points_awarded: Int = 0,
    val completed_count: Int? = null,
    val noop: Boolean? = null,
    val current_streak: Int? = null,
    val longest_streak: Int? = null,
)

@Serializable
data class UncheckResponseDto(
    val instance_id: String,
    val status: String,
    val current_streak: Int,
    val longest_streak: Int,
)

/**
 * `GET /v1/health/auth` — TASK-002's gate: 401 without a token, 200 with one.
 *
 * `user_id` is the token's `sub`, so the client can confirm the two agree rather
 * than only that *a* token was accepted. [enforcing] and [anonymousAllowed] say how
 * the guard behaved rather than whether the process is up, which is the whole point
 * of an auth health check: `enforcing: false` with a 200 means the token was never
 * verified at all.
 */
@Serializable
data class HealthAuthDto(
    val status: String? = null,
    val user_id: String,
    val username: String? = null,
    val roles: List<String> = emptyList(),
    val enforcing: Boolean = false,
    val anonymous_allowed: Boolean = false,
)

// ------------------------------------------------------------ check parsing ---

/**
 * [CheckResponseDto] → [CheckResult].
 *
 * `noop` is tested before `status`: a duplicate check reports COMPLETED with 0
 * points, and a UI that read that as a fresh completion would fire the animation
 * and the points toast for a check that had already happened.
 */
object CheckResultParser {
    fun parse(dto: CheckResponseDto): CheckResult = when {
        dto.noop == true -> CheckResult.AlreadyComplete(
            instanceId = dto.instance_id,
            currentStreak = dto.current_streak,
            longestStreak = dto.longest_streak,
        )

        dto.status == "PARTIAL" -> CheckResult.Partial(