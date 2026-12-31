//! Deterministic, idempotent development seed for SplitGoal.
//!
//! Usage:
//!   cargo run --bin seed
//!
//! Environment:
//!   SPLITGOAL_DB_URL | DATABASE_URL
//!
//! Every statement is guarded by `ON CONFLICT DO NOTHING`, points are only
//! credited when a `task_completions` row is *actually* created, and instance
//! aggregates are recomputed from the ledger — so re-running the binary never
//! double-credits anybody.

use std::error::Error;
use std::process::ExitCode;

use chrono::{Duration, NaiveDate, Utc};
use sqlx::PgPool;
use uuid::Uuid;

use common::config::init_env;
use common::db::create_postgres_pool;

type DynError = Box<dyn Error + Send + Sync>;

const MAX_CONNECTIONS: u32 = 2;

// --- deterministic identities (v4-shaped, fixed) ------------------------------

const USER_ALICE: Uuid = Uuid::from_u128(0x0000_0000_0000_4000_8000_0000_0000_0001);
const USER_BOB: Uuid = Uuid::from_u128(0x0000_0000_0000_4000_8000_0000_0000_0002);
const COUPLE_ID: Uuid = Uuid::from_u128(0x0000_0000_0000_4000_8000_0000_0000_0003);

const TEMPLATE_ALICE: Uuid = Uuid::from_u128(0x0000_0000_0000_4000_8000_0000_0000_0011);
const TEMPLATE_BOB: Uuid = Uuid::from_u128(0x0000_0000_0000_4000_8000_0000_0000_0012);
const TEMPLATE_DUO: Uuid = Uuid::from_u128(0x0000_0000_0000_4000_8000_0000_0000_0013);

const REWARD_COFFEE: Uuid = Uuid::from_u128(0x0000_0000_0000_4000_8000_0000_0000_0021);
const REWARD_MOVIE: Uuid = Uuid::from_u128(0x0000_0000_0000_4000_8000_0000_0000_0022);

// --- seed plan ----------------------------------------------------------------

const ALICE: &[&str] = &["alice"];
const BOB: &[&str] = &["bob"];
const BOTH: &[&str] = &["alice", "bob"];

struct TemplateSeed {
    id: Uuid,
    title: &'static str,
    description: &'static str,
    task_type: &'static str,
    assignee_mode: &'static str,
    assigned_user: Option<Uuid>,
    created_by: Uuid,
    recurrence_type: &'static str,
    recurrence_days: Option<&'static [i16]>,
    base_points: i32,
    days: &'static [(i64, &'static [&'static str])],
}

const TEMPLATES: &[TemplateSeed] = &[
    TemplateSeed {
        id: TEMPLATE_ALICE,
        title: "Morning dishes",
        description: "Wash and put away the breakfast dishes.",
        task_type: "SOLO",
        assignee_mode: "SPECIFIC_USER",
        assigned_user: Some(USER_ALICE),
        created_by: USER_ALICE,
        recurrence_type: "WEEKLY",
        recurrence_days: Some(&[1, 3, 5]),
        base_points: 10,
        days: &[(0, ALICE), (2, ALICE), (5, ALICE), (9, ALICE)],
    },
    TemplateSeed {
        id: TEMPLATE_BOB,
        title: "Gym session",
        description: "45 minutes of cardio or lifting.",
        task_type: "SOLO",
        assignee_mode: "SPECIFIC_USER",
        assigned_user: Some(USER_BOB),
        created_by: USER_BOB,
        recurrence_type: "WEEKLY",
        recurrence_days: Some(&[2, 4, 6]),
        base_points: 15,
        days: &[(1, BOB), (4, BOB), (8, BOB)],
    },
    TemplateSeed {
        id: TEMPLATE_DUO,
        title: "Evening walk",
        description: "A 30 minute walk together, no phones.",
        task_type: "DUO",
        assignee_mode: "BOTH",
        assigned_user: None,
        created_by: USER_ALICE,
        recurrence_type: "DAILY",
        recurrence_days: Some(&[0, 1, 2, 3, 4, 5, 6]),
        base_points: 20,
        days: &[(0, BOTH), (1, BOTH), (3, ALICE), (6, BOTH)],
    },
];

const REWARDS: &[(Uuid, &str, i32)] = &[
    (REWARD_COFFEE, "Coffee Date", 50),
    (REWARD_MOVIE, "Movie Night Pick", 80),
];

// --- entrypoint ---------------------------------------------------------------

#[tokio::main]
async fn main() -> ExitCode {
    init_env();

    let db_url = match env_db_url() {
        Some(url) => url,
        None => {
            eprintln!("error: no database url configured");
            eprintln!("hint:  export SPLITGOAL_DB_URL=postgres://user:pass@localhost:5432/splitgoal");
            eprintln!("   or: export DATABASE_URL=postgres://user:pass@localhost:5432/splitgoal");
            return ExitCode::FAILURE;
        }
    };

    let pool = match create_postgres_pool(&db_url, MAX_CONNECTIONS).await {
        Ok(pool) => pool,
        Err(err) => {
            eprintln!("error: failed to connect to the database: {err}");
            return ExitCode::FAILURE;
        }
    };

    match seed(&pool).await {
        Ok(summary) => {
            println!("{summary}");
            ExitCode::SUCCESS
        }
        Err(err) => {
            eprintln!("error: {err}");
            ExitCode::FAILURE
        }
    }
}

// --- seeding ------------------------------------------------------------------

async fn seed(pool: &PgPool) -> Result<String, DynError> {
    let today: NaiveDate = Utc::now().date_naive();
    let now = Utc::now();

    let mut tx = pool.begin().await?;

    let mut users = 0u64;
    let mut members = 0u64;
    let mut templates = 0u64;
    let mut rewards = 0u64;
    let mut instances = 0u64;
    let mut completions = 0u64;
    let mut points = 0i64;

    // --- users ----------------------------------------------------------------
    for (id, display_name) in [(USER_ALICE, "Alice"), (USER_BOB, "Bob")] {
        users += sqlx::query(
            r#"
            INSERT INTO users (id, display_name)
            VALUES ($1, $2)
            ON CONFLICT (id) DO NOTHING
            "#,
        )
        .bind(id)
        .bind(display_name)
        .execute(&mut *tx)
        .await?
        .rows_affected();
    }

    // --- couple + membership ---------------------------------------------------
    sqlx::query(
        r#"
        INSERT INTO couples (id, name, invite_code, timezone, status)
        VALUES ($1, $2, NULL, $3, 'ACTIVE')
        ON CONFLICT (id) DO NOTHING
        "#,
    )
    .bind(COUPLE_ID)
    .bind("Alice & Bob")
    .bind("UTC")
    .execute(&mut *tx)
    .await?;

    for (user_id, role) in [(USER_ALICE, "CREATOR"), (USER_BOB, "PARTNER")] {
        members += sqlx::query(
            r#"
            INSERT INTO couple_members (couple_id, user_id, role, points_balance)
            VALUES ($1, $2, $3, 0)
            ON CONFLICT (couple_id, user_id) DO NOTHING
            "#,
        )
        .bind(COUPLE_ID)
        .bind(user_id)
        .bind(role)
        .execute(&mut *tx)
        .await?
        .rows_affected();
    }

    // --- task templates --------------------------------------------------------
    for t in TEMPLATES {
        templates += sqlx::query(
            r#"
            INSERT INTO task_templates
                (id, couple_id, created_by, title, description, task_type,
                 assignee_mode, assigned_user_id, recurrence_type, recurrence_days,
                 base_points, is_active)
            VALUES ($1, $2, $3, $4, $5, $6, $7, $8, $9, $10, $11, TRUE)
            ON CONFLICT (id) DO NOTHING
            "#,
        )
        .bind(t.id)
        .bind(COUPLE_ID)
        .bind(t.created_by)
        .bind(t.title)
        .bind(t.description)
        .bind(t.task_type)
        .bind(t.assignee_mode)
        .bind(t.assigned_user)
        .bind(t.recurrence_type)
        .bind(t.recurrence_days)
        .bind(t.base_points)
        .execute(&mut *tx)
        .await?
        .rows_affected();
    }

    // --- rewards ---------------------------------------------------------------
    for (id, title, cost) in REWARDS {
        rewards += sqlx::query(
            r#"
            INSERT INTO rewards (id, couple_id, created_by, title, cost_points, is_active)
            VALUES ($1, $2, $3, $4, $5, TRUE)
            ON CONFLICT (id) DO NOTHING
            "#,
        )
        .bind(*id)
        .bind(COUPLE_ID)
        .bind(USER_ALICE)
        .bind(*title)
        .bind(*cost)
        .execute(&mut *tx)
        .await?
        .rows_affected();
    }

    // --- instances + completions -----------------------------------------------
    for t in TEMPLATES {
        let reason = if t.task_type == "DUO" {
            "DUO_TASK"
        } else {
            "SOLO_TASK"
        };
        let required = if t.assignee_mode == "BOTH" { 2i64 } else { 1i64 };

        for (day_offset, completer_keys) in t.days {
            let date = today - Duration::days(*day_offset);

            let inserted = sqlx::query(
                r#"
                INSERT INTO task_instances (id, template_id, couple_id, scheduled_date, task_type, status)
                VALUES ($1, $2, $3, $4, $5, 'PENDING')
                ON CONFLICT (template_id, scheduled_date) DO NOTHING
                "#,
            )
            .bind(det_uuid(&format!("instance:{}:{date}", t.id)))
            .bind(t.id)
            .bind(COUPLE_ID)
            .bind(date)
            .bind(t.task_type)
            .execute(&mut *tx)
            .await?
            .rows_affected();
            instances += inserted;

            let instance_id: Uuid = sqlx::query_scalar(
                r#"
                SELECT id FROM task_instances
                WHERE template_id = $1 AND scheduled_date = $2
                "#,
            )
            .bind(t.id)
            .bind(date)
            .fetch_one(&mut *tx)
            .await?;

            let mut touched = inserted > 0;

            for key in *completer_keys {
                let user = user_id(key);

                let created = sqlx::query(
                    r#"
                    INSERT INTO task_completions (id, instance_id, user_id, proof_note, completed_at)
                    VALUES ($1, $2, $3, $4, $5)
                    ON CONFLICT (instance_id, user_id) DO NOTHING
                    "#,
                )
                .bind(det_uuid(&format!("completion:{instance_id}:{user}")))
                .bind(instance_id)
                .bind(user)
                .bind(t.title)
                .bind(now)
                .execute(&mut *tx)
                .await?
                .rows_affected();

                if created == 0 {
                    continue;
                }

                completions += 1;
                touched = true;

                sqlx::query(
                    r#"
                    INSERT INTO point_transactions (id, couple_id, user_id, delta, reason, reference_id)
                    VALUES ($1, $2, $3, $4, $5, $6)
                    ON CONFLICT (id) DO NOTHING
                    "#,
                )
                .bind(det_uuid(&format!("points:{instance_id}:{user}")))
                .bind(COUPLE_ID)
                .bind(user)
                .bind(t.base_points)
                .bind(reason)
                .bind(instance_id)
                .execute(&mut *tx)
                .await?;

                sqlx::query(
                    r#"
                    UPDATE couple_members
                    SET points_balance = points_balance + $3
                    WHERE couple_id = $1 AND user_id = $2
                    "#,
                )
                .bind(COUPLE_ID)
                .bind(user)
                .bind(t.base_points)
                .execute(&mut *tx)
                .await?;

                points += i64::from(t.base_points);
            }

            if touched {
                sqlx::query(
                    r#"
                    UPDATE task_instances ti
                    SET points_awarded = COALESCE((
                            SELECT SUM(pt.delta)::INT
                            FROM point_transactions pt
                            WHERE pt.reference_id = ti.id
                              AND pt.reason IN ('SOLO_TASK', 'DUO_TASK')
                        ), 0),
                        status = CASE WHEN (
                            SELECT COUNT(*) FROM task_completions tc WHERE tc.instance_id = ti.id
                        ) >= $2 THEN 'COMPLETED' ELSE 'PARTIAL' END,
                        completed_at = CASE WHEN (
                            SELECT COUNT(*) FROM task_completions tc WHERE tc.instance_id = ti.id
                        ) >= $2 THEN $3 ELSE NULL END
                    WHERE ti.id = $1
                    "#,
                )
                .bind(instance_id)
                .bind(required)
                .bind(now)
                .execute(&mut *tx)
                .await?;
            }
        }
    }

    tx.commit().await?;

    Ok(format!(
        "seeded: {users} new user(s), 1 couple, {members} new member(s), \
         {templates} new template(s), {rewards} new reward(s), \
         {instances} new instance(s), {completions} new completion(s), \
         {points} points credited"
    ))
}

// --- helpers ------------------------------------------------------------------

fn user_id(key: &str) -> Uuid {
    match key {
        "alice" => USER_ALICE,
        "bob" => USER_BOB,
        other => panic!("unknown seed user `{other}`"),
    }
}

/// `SPLITGOAL_DB_URL` wins over `DATABASE_URL`; blank values are ignored.
fn env_db_url() -> Option<String> {
    ["SPLITGOAL_DB_URL", "DATABASE_URL"]
        .into_iter()
        .filter_map(|key| std::env::var(key).ok())
        .find(|value| !value.trim().is_empty())
}

const FNV_OFFSET_A: u64 = 0xcbf2_9ce4_8422_2325;
const FNV_OFFSET_B: u64 = 0x6c62_272e_07bb_0142;
const FNV_PRIME: u64 = 0x0000_0100_0000_01b3;

/// Stable 128-bit FNV-1a hash of `key`, shaped into a v4 UUID.
fn det_uuid(key: &str) -> Uuid {
    let mut a = FNV_OFFSET_A;
    let mut b = FNV_OFFSET_B;

    for byte in key.as_bytes() {
        let byte = u64::from(*byte);
        a = (a ^ byte).wrapping_mul(FNV_PRIME);
        b = (b.rotate_left(7) ^ byte).wrapping_mul(FNV_PRIME);
    }

    let mut raw = (u128::from(a) << 64) | u128::from(b);

    // version = 4
    raw &= !(0xfu128 << 76);
    raw |= 0x4u128 << 76;
    // variant = RFC 4122 (10xx)
    raw &= !(0x3u128 << 62);
    raw |= 0x2u128 << 62;

    Uuid::from_u128(raw)
}
