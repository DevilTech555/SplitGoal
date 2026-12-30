-- TASK-009: two corrections the uncheck path owed.
--
-- 1. A sequence column, because an append-only ledger with no order is a ledger
--    you cannot paginate. `created_at` is `now()`, which is transaction-stable,
--    so every row from one transaction shares it; `id` is `gen_random_uuid()`,
--    which is unordered. Ties therefore resolved arbitrarily, and any query that
--    wanted "newest first" — the balance history, an audit of one task's awards —
--    had nothing to break them with. `seq` is assigned at insert, so it is total.
--
-- 2. `points_awarded` on instances whose completions were removed. `uncheck`
--    undid the ledger and the status but never the award, so a duo that had been
--    completed and then taken back still read
--
--        status = 'PARTIAL', points_awarded = 60
--
--    which is 30 to each of two completers, one of whom had just been refunded.
--    The balances were right — CON-002 held, the offsetting entry was written —
--    so only the row a screen renders straight from was wrong. `check_off`'s
--    PARTIAL branch and the PENDING reset both already write 0, so 0 is an
--    established value for "not yet paid", not a new convention.
--
-- The backfill catches rows already in that state. The only path that writes a
-- non-zero `points_awarded` is check_off reaching the required count, so a
-- PENDING or PARTIAL instance with an award is by definition one that was taken
-- back, and a PARTIAL or PENDING instance with no completions is the same thing.
ALTER TABLE point_transactions ADD COLUMN seq BIGINT GENERATED ALWAYS AS IDENTITY;

UPDATE task_instances i
   SET points_awarded = 0
 WHERE i.points_awarded <> 0
   AND i.status IN ('PENDING', 'PARTIAL')
   AND NOT EXISTS (SELECT 1 FROM task_completions c WHERE c.instance_id = i.id);
