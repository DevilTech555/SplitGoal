//! REQ-001: pairing.
//!
//! Six-char alphanumeric invite code, 48h TTL, max 2 active members. The code is
//! retried on collision because `invite_code` is UNIQUE and two couples can
//! transiently draw the same string.
//!
//! The creator joins their own couple as the *second* member — REQ-001 says join
//! "via code or deep link", and the deep link points at the same code the creator
//! sees. That is why [`join_by_code`] accepts a couple the caller already created
//! but is not yet a member of, and why the V11 trigger only caps ACTIVE couples.

use crate::error::ApiError;
use crate::models::*;
use rand::Rng;
use sqlx::Connection;
use sqlx::PgConnection;
use uuid::Uuid;

/// Unambiguous alphabet: no `0`/`O`/`1`/`I`, so a code read off a partner's screen
/// or typed by hand cannot be misread.
const CODE_ALPHABET: &[u8] = b"ABCDEFGHJKLMNPQRSTUVWXYZ23456789";
pub const CODE_LENGTH: usize = 6;

pub fn generate_invite_code() -> String {
    let mut rng = rand::thread_rng();
    (0..CODE_LENGTH).map(|_| CODE_ALPHABET[rng.gen_range(0..CODE_ALPHABET.len())] as char).collect()
}

/// A couple with its membership already loaded.
#[derive(Debug, Clone)]
pub struct PairingView {
    pub couple: CoupleRow,
    pub members: Vec<CoupleMemberRow>,
}

/// `POST /v1/couples` — create a PENDING couple and make the creator its first
/// member.
pub async fn create_couple(
    conn: &mut PgConnection,
    creator_id: Uuid,
    name: &str,
    timezone: Option<&str>,
    invite_ttl_hours: i64,
    default_timezone: &str,
) -> Result<PairingView, ApiError> {
    const MAX_CODE_ATTEMPTS: usize = 5;
    let tz = resolve_timezone(conn, timezone, default_timezone).await?;

    for attempt in 0..MAX_CODE_ATTEMPTS {
        let code = unique_invite_code(conn).await?;

        let mut tx = conn.begin().await?;

        // Reject creators already belonging to any PENDING or ACTIVE couple.
        let existing_couple = sqlx::query_scalar::<_, Uuid>(
            r#"
            SELECT m.couple_id
              FROM couple_members m
              JOIN couples c ON c.id = m.couple_id
             WHERE m.user_id = $1
               AND c.status IN ('PENDING', 'ACTIVE')
             LIMIT 1
            "#,
        )
        .bind(creator_id)
        .fetch_optional(&mut *tx)
        .await?;

        if let Some(other) = existing_couple {
            return Err(ApiError::conflict(
                "ALREADY_IN_COUPLE",
                format!("You are already a member of another couple ({other})"),
            ));
        }

        let insert = sqlx::query_as::<_, CoupleRow>(
            r#"
            INSERT INTO couples (name, invite_code, invite_expires_at, timezone, status)
            VALUES ($1, $2, now() + ($3 || ' hours')::INTERVAL, $4, 'PENDING')
            RETURNING id, name, invite_code, invite_expires_at, timezone, couple_xp,
                      current_streak, longest_streak, streak_freezes_available, streak_freezes_spent, status, created_at
            "#,
        )
        .bind(name)
        .bind(&code)
        .bind(invite_ttl_hours)
        .bind(&tz)
        .fetch_one(&mut *tx)
        .await;

        let couple = match insert {
            Ok(c) => c,
            Err(sqlx::Error::Database(ref d))
                if d.code().as_deref() == Some("23505")
                    && d.constraint().is_some_and(|c| c.contains("invite_code"))
                    && attempt + 1 < MAX_CODE_ATTEMPTS =>
            {
                let _ = tx.rollback().await;
                continue;
            }
            Err(e) => return Err(ApiError::from_pg(e)),
        };

        add_member(&mut *tx, couple.id, creator_id, MemberRole::Creator).await?;

        tx.commit().await?;

        return Ok(view(conn, couple).await?);
    }

    Err(ApiError::internal(
        "CODE_EXHAUSTED",
        "Could not allocate a unique invite code after retries",
    ))
}

/// `POST /v1/couples/join` — consume a code.
///
/// Idempotent for the creator: joining a couple you already belong to is a no-op
/// that returns the couple, which is what makes the deep-link flow safe to retry.
pub async fn join_by_code(
    conn: &mut PgConnection,
    user_id: Uuid,
    code: &str,
) -> Result<PairingView, ApiError> {
    let normalized = code.trim().to_uppercase();

    let mut tx = conn.begin().await?;

    // FOR UPDATE, not FOR SHARE. This lock is the whole reason the 2-member cap
    // holds under a concurrent join, and the V11 trigger cannot substitute for it:
    //
    //   * Under FOR SHARE both joiners read the code, both see count = 1, and both
    //     insert. Each one's AFTER ROW trigger counts only its *own* transaction's
    //     writes — the other's insert is uncommitted and invisible under READ
    //     COMMITTED — so each sees 2 and each passes. Three members.
    //   * Under FOR UPDATE the second joiner blocks on this row until the first
    //     commits, then re-reads and sees count = 2, and gets the clean 409 below.
    //
    // (The trigger still earns its place: it catches a 3rd member arriving by a
    // path that does not take this lock. It is the backstop, not the gate.)
    let couple = sqlx::query_as::<_, CoupleRow>(
        r#"
        SELECT id, name, invite_code, invite_expires_at, timezone, couple_xp,
               current_streak, longest_streak, streak_freezes_available, streak_freezes_spent, status, created_at
          FROM couples
         WHERE invite_code = $1
         FOR UPDATE
        "#,
    )
    .bind(&normalized)
    .fetch_optional(&mut *tx)
    .await?
    .ok_or_else(|| ApiError::not_found("INVITE_NOT_FOUND", "No couple matches that invite code"))?;

    // REQ-001: 48h TTL.
    if let Some(exp) = couple.invite_expires_at {
        if exp < chrono::Utc::now() {
            return Err(ApiError::unprocessable(
                "INVITE_EXPIRED",
                format!("Invite code expired at {}", exp.to_rfc3339()),
            ));
        }
    }

    let existing = sqlx::query_scalar::<_, Uuid>(
        "SELECT user_id FROM couple_members WHERE couple_id = $1 AND user_id = $2",
    )
    .bind(couple.id)
    .bind(user_id)
    .fetch_optional(&mut *tx)
    .await?;

    if existing.is_some() {
        // Self-join: the creator following their own deep link. Not an error.
        tx.commit().await?;
        return Ok(view(conn, couple).await?);
    }

    // REQ-001: the code points at a couple the caller is *already* in, via a
    // different couple. Rejected rather than silently paired.
    //
    // The check is deliberately NOT limited to ACTIVE couples. A user who is a
    // member of another PENDING couple is still that couple's creator; letting
    // them join a second one would strand the first and give the user two
    // half-formed couples, which is the unpaired-deadlock shape CON-005 is about.
    // (The same-couple case is handled above and returns early.)
    let in_other = sqlx::query_scalar::<_, Option<Uuid>>(
        r#"
        SELECT m.couple_id FROM couple_members m
         WHERE m.user_id = $1 AND m.couple_id <> $2
         LIMIT 1
        "#,
    )
    .bind(user_id)
    .bind(couple.id)
    .fetch_optional(&mut *tx)
    .await?
    .flatten();

    if let Some(other) = in_other {
        return Err(ApiError::unprocessable(
            "ALREADY_IN_COUPLE",
            format!("You are already a member of another couple ({other})"),
        ));
    }

    // Count check before the insert. The V11 trigger is the backstop for the race;
    // this is the check that produces a clean 409 rather than a 23514.
    //
    // Rarely reached in practice, and worth knowing why before it looks dead:
    // promotion NULLs `invite_code`, so a full couple normally has no code to join
    // by and the third joiner is stopped earlier by INVITE_NOT_FOUND. This fires
    // when a code outlives the pairing — a code still live on a 2-member couple,
    // which is what a re-invite flow would produce. Verified both ways by hand:
    // the natural path 404s, the forced one 409s here.
    let count = sqlx::query_scalar::<_, i64>("SELECT COUNT(*) FROM couple_members WHERE couple_id = $1")
        .bind(couple.id)
        .fetch_one(&mut *tx)
        .await?;

    if count >= 2 {
        return Err(ApiError::conflict("COUPLE_FULL", "Couple already has 2 active members"));
    }

    add_member(&mut tx, couple.id, user_id, MemberRole::Partner).await?;

    // The second member promotes PENDING -> ACTIVE. This is what makes the
    // couple pair-complete and the trigger's cap apply.
    sqlx::query(
        r#"
        UPDATE couples
           SET status = 'ACTIVE',
               invite_code = NULL,
               invite_expires_at = NULL
         WHERE id = $1 AND status = 'PENDING'
        "#,
    )
    .bind(couple.id)
    .execute(&mut *tx)
    .await?;

    tx.commit().await?;

    let couple = sqlx::query_as::<_, CoupleRow>(
        "SELECT id, name, invite_code, invite_expires_at, timezone, couple_xp, current_streak, longest_streak, streak_freezes_available, streak_freezes_spent, status, created_at FROM couples WHERE id = $1",
    )
    .bind(couple.id)
    .fetch_one(&mut *conn)
    .await
    .map_err(ApiError::from_pg)?;

    Ok(view(conn, couple).await?)
}

/// `PATCH /v1/couples/me`.
pub async fn update_couple(
    conn: &mut PgConnection,
    couple_id: Uuid,
    user_id: Uuid,
    name: Option<&str>,
    timezone: Option<&str>,
    default_timezone: &str,
) -> Result<CoupleRow, ApiError> {
    require_member(conn, couple_id, user_id).await?;

    let tz = match timezone {
        Some(t) => Some(resolve_timezone(conn, Some(t), default_timezone).await?),
        None => None,
    };

    sqlx::query(
        r#"
        UPDATE couples
           SET name = COALESCE($2, name),
               timezone = COALESCE($3, timezone)
         WHERE id = $1
        "#,
    )
    .bind(couple_id)
    .bind(name)
    .bind(tz.as_deref())
    .execute(&mut *conn)
    .await?;

    sqlx::query_as::<_, CoupleRow>(
        "SELECT id, name, invite_code, invite_expires_at, timezone, couple_xp, current_streak, longest_streak, streak_freezes_available, streak_freezes_spent, status, created_at FROM couples WHERE id = $1",
    )
    .bind(couple_id)
    .fetch_one(&mut *conn)
    .await
    .map_err(ApiError::from_pg)
}

/// Validates an IANA zone and falls back to the configured default.
async fn resolve_timezone(
    _conn: &mut PgConnection,
    requested: Option<&str>,
    default_timezone: &str,
) -> Result<String, ApiError> {
    let raw = match requested {
        Some(t) if !t.trim().is_empty() => t.trim(),
        _ => default_timezone,
    };

    // Validate by parsing. `chrono_tz` covers the full IANA set, so this is the
    // check that turns "invalid timezone -> 400" from a doc claim into a test.
    raw.parse::<chrono_tz::Tz>()
        .map(|_| raw.to_string())
        .map_err(|_| ApiError::bad_request("INVALID_TIMEZONE", format!("`{raw}` is not a valid IANA timezone")))
}

async fn unique_invite_code(conn: &mut PgConnection) -> Result<String, ApiError> {
    for _ in 0..10 {
        let code = generate_invite_code();
        let taken = sqlx::query_scalar::<_, bool>("SELECT EXISTS (SELECT 1 FROM couples WHERE invite_code = $1)")
            .bind(&code)
            .fetch_one(&mut *conn)
            .await?;
        if !taken {
            return Ok(code);
        }
    }
    Err(ApiError::internal("CODE_EXHAUSTED", "Could not generate a unique invite code"))
}

/// `add_member` and `load_members` both take a plain connection rather than a
/// `Transaction` because `&mut Transaction` does not itself implement
/// `Executor`; callers hand them `&mut *tx` while a transaction is open.
async fn add_member(
    conn: &mut PgConnection,
    couple_id: Uuid,
    user_id: Uuid,
    role: MemberRole,
) -> Result<(), ApiError> {
    sqlx::query(
        r#"
        INSERT INTO couple_members (couple_id, user_id, role)
        VALUES ($1, $2, $3)
        ON CONFLICT (couple_id, user_id) DO NOTHING
        "#,
    )
    .bind(couple_id)
    .bind(user_id)
    .bind(role)
    .execute(&mut *conn)
    .await?;
    Ok(())
}

/// Loads the members for `couple` and moves it into the response.
///
/// Exists because `couple` is both the key for the members lookup and the value
/// being returned; inlining `load_members(conn, couple.id)` into the struct
/// literal reads the field after the move.
async fn view(conn: &mut PgConnection, couple: CoupleRow) -> Result<PairingView, ApiError> {
    let members = load_members(conn, couple.id).await?;
    Ok(PairingView { couple, members })
}

async fn load_members(conn: &mut PgConnection, couple_id: Uuid) -> Result<Vec<CoupleMemberRow>, ApiError> {
    sqlx::query_as::<_, CoupleMemberRow>(
        r#"
        SELECT m.couple_id, m.user_id, m.role, m.points_balance, m.joined_at,
               u.display_name, u.avatar_url
          FROM couple_members m
          JOIN users u ON u.id = m.user_id
         WHERE m.couple_id = $1
         ORDER BY m.joined_at
        "#,
    )
    .bind(couple_id)
    .fetch_all(&mut *conn)
    .await
    .map_err(ApiError::from_pg)
}

pub async fn require_member(conn: &mut PgConnection, couple_id: Uuid, user_id: Uuid) -> Result<CoupleMemberRow, ApiError> {
    sqlx::query_as::<_, CoupleMemberRow>(
        r#"
        SELECT m.couple_id, m.user_id, m.role, m.points_balance, m.joined_at,
               u.display_name, u.avatar_url
          FROM couple_members m
          JOIN users u ON u.id = m.user_id
         WHERE m.couple_id = $1 AND m.user_id = $2
        "#,
    )
    .bind(couple_id)
    .bind(user_id)
    .fetch_optional(&mut *conn)
    .await
    .map_err(ApiError::from_pg)?
    .ok_or_else(|| ApiError::forbidden("NOT_A_MEMBER", "You are not a member of this couple"))
}

/// The caller's couple, resolved from the user id alone. `GET /v1/couples/me`.
pub async fn couple_for_user(conn: &mut PgConnection, user_id: Uuid) -> Result<Option<PairingView>, ApiError> {
    let couple_id = sqlx::query_scalar::<_, Uuid>(
        "SELECT couple_id FROM couple_members WHERE user_id = $1 ORDER BY joined_at LIMIT 1",
    )
    .bind(user_id)
    .fetch_optional(&mut *conn)
    .await
    .map_err(ApiError::from_pg)?;

    let Some(couple_id) = couple_id else { return Ok(None) };

    let couple = sqlx::query_as::<_, CoupleRow>(
        "SELECT id, name, invite_code, invite_expires_at, timezone, couple_xp, current_streak, longest_streak, streak_freezes_available, streak_freezes_spent, status, created_at FROM couples WHERE id = $1",
    )
    .bind(couple_id)
    .fetch_optional(&mut *conn)
    .await
    .map_err(ApiError::from_pg)?;

    let Some(c) = couple else { return Ok(None) };
    let members = load_members(conn, couple_id).await?;
    Ok(Some(PairingView { couple: c, members }))
}
