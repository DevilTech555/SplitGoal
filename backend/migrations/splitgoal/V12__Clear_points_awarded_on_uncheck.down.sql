-- Dropping the column drops its owned identity sequence with it. The backfilled
-- `points_awarded = 0` rows are not restored: the value is derived, and the only
-- source it could be re-derived from is the ledger whose offsetting entry is what
-- made it wrong. A down migration that recomputed 60 would be undoing the fix.
ALTER TABLE point_transactions DROP COLUMN seq;
