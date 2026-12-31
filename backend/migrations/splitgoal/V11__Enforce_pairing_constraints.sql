-- REQ-001 "max 2 active members" pushed into the schema, because the count-then-
-- insert in the join handler is a race that needs SERIALIZABLE or FOR UPDATE to
-- close, and the application layer is the thing most likely to get it wrong.
--
-- A statement-level AFTER INSERT trigger fires after the row exists, so it sees
-- the new member in the count.
--
-- It only guards the pair-complete (ACTIVE) path, which is the only one that can
-- go wrong:
--
--   * A PENDING couple is the single-creator state. The creator joins their own
--     couple as the second member (REQ-001: join by code or deep link), and both
--     INSERTs arrive while the couple is still PENDING. A count check here would
--     reject the creator.
--   * The join handler promotes PENDING -> ACTIVE in the *same* transaction as
--     the partner's INSERT. Statement-level AFTER INSERT triggers queue to the
--     end of the statement list, so the trigger observes the promotion and sees a
--     genuine 2-member ACTIVE couple.
--
-- So: PENDING is unconstrained (by design, 1 or 2 members), ACTIVE is hard-capped
-- at 2 even under concurrent joins.
--
-- A self-join is rejected by the application, not here — a trigger cannot cheaply
-- know which couple the caller was *in* before the INSERT, and the handler already
-- checks it.

CREATE OR REPLACE FUNCTION couple_member_active_cap() RETURNS TRIGGER AS $$
DECLARE
    member_count INTEGER;
    couple_row   RECORD;
BEGIN
    FOR couple_row IN
        SELECT DISTINCT c.id, c.status
          FROM new_rows nr
          JOIN couples c ON c.id = nr.couple_id
    LOOP
        IF couple_row.status <> 'ACTIVE' THEN
            CONTINUE;
        END IF;

        SELECT COUNT(*) INTO member_count
          FROM couple_members
         WHERE couple_id = couple_row.id;

        IF member_count > 2 THEN
            RAISE EXCEPTION 'Couple already has 2 active members'
                USING ERRCODE = '23514', HINT = 'REQ-001: max 2 members per couple';
        END IF;
    END LOOP;

    RETURN NULL;
END;
$$ LANGUAGE plpgsql;

CREATE TRIGGER trg_couple_member_active_cap
    AFTER INSERT ON couple_members
    REFERENCING NEW TABLE AS new_rows
    FOR EACH STATEMENT EXECUTE FUNCTION couple_member_active_cap();
