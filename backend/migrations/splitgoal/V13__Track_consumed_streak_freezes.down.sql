-- The earned total is not recoverable: `available` and `spent` are one number
-- split in two, and only the split is dropped here. Restoring it would need the
-- purchase history, which lives in `point_transactions` as `STREAK_FREEZE` rows
-- with no link back to a particular freeze.
ALTER TABLE couples DROP COLUMN streak_freezes_spent;
