}

/**
 * CON-004's idempotency key.
 *
 * Minted at the call site and not inside [com.splitgoal.shared.network.SplitGoalApi],
 * which is the only reason a retry of a dropped response is a no-op and not a second
 * deduction.
 *
 * A seed and a counter rather than a clock or a UUID. Two reasons: the key only has to
 * be stable across retries of one action and unique within a process, and a seed means
 * two devices never collide without either `kotlin.uuid.Uuid` (still an opt-in, and a
 * second thing to keep in step with the compiler) or `kotlin.time.Clock` — which
 * [com.splitgoal.shared.auth.currentEpochSeconds] already exists to abstract.
 */
private val keySeed: Long = Random.Default.nextLong()
private var keyCounter: Long = 0L

fun newIdempotencyKey(prefix: String = "client"): String =
    "$prefix-$keySeed-${keyCounter++}"

/** A square swatch, used by the calendar legend and the duo progress dots. */
@Composable
fun Swatch(color: Color, size: Dp = 10.dp) {
    Box(