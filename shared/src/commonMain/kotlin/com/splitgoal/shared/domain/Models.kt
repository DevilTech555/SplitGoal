    val costPoints: Int,
    val isActive: Boolean,
    val createdAt: Instant,
)

data class Redemption(
    val id: String,
    val rewardId: String,
    val rewardTitle: String,
    val rewardCostPoints: Int,
    val redeemedBy: String,
    val status: RedemptionStatus,
    val redeemedAt: Instant,
    val fulfilledAt: Instant? = null,
)

/** The ledger. Append-only (CON-002); `delta` is signed. */
data class PointTransaction(
    val id: String,
    val userId: String,
    val delta: Int,
    val reason: PointReason,
    val referenceId: String? = null,
    val createdAt: Instant,
)