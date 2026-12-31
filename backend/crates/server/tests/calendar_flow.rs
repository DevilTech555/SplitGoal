//! TASK-012: `GET /v1/calendar/summary?month=YYYY-MM`, against a real Postgres.
//!
//! Phase 5's criterion has three parts, and only the third is about the response:
//! the per-day statuses, the points, and the shape of the query behind it. The
//! statuses are the interesting half, because REQ-005's four values are not four
//! independent facts — they are `completed/total` thresholded, with a date comparison
//! deciding whether a zero is a *miss* or a *not yet*.
//!
//! The date comparison is the whole reason a future day is not `MISSED`. A calendar
//! that got that wrong would paint every day from tomorrow to the end of the month
//! red the moment the month opened, which is the kind of bug a client hides and a
//! unit test of the threshold arithmetic cannot see. It needs rows that are in the
//! window, past the "today" cut, and untouched.
//!
//! The month is built from backdated `ONE_OFF` templates and per-date materialization
//! rather than from a DAILY template, for the same reason as in `rewards_flow`: a DAILY
//! template materializes for whatever date is asked, so a past date is only reachable
//! through `materialize_for_date` directly.

use chrono::{Datelike, NaiveDate, Utc};
use fixture::{couple_fixture, pool, require_db};
use serde_json::{json, Value};
use uuid::Uuid;

#[path = "support/fixture.rs"]
mod fixture;

/// REQ-005's four statuses over one month.
///
/// Three scenario days, each with three tasks, sitting before today: all three done,
/// one done, none done. Today is left untouched by the daily view, and a day in the
/// middle of the month that nothing was ever materialized for is left to be `NONE`
/// with no tasks at all — a different `NONE` from today's, and both are correct.
#[tokio::test]
async fn a_month_comes_back_day_by_day() {
    let url = require_db("a_month_comes_back_day_by_day").await;
    let fx = couple_fixture(&url, "calendar").await;
    let couple = fx.couple;

    let today = Utc::now().date_naive();
    let (year, month) = (today.year(), today.month());

    let _perfect = make_daily_trio(&fx, "Morning stretch").await;
    let day_all = today - chrono::Duration::days(3);
    let day_some = today - chrono::Duration::days(2);
    let day_none = today - chrono::Duration::days(1);

    for when in [day_all, day_some, day_none] {
        materialize_day(&url, couple, &when.format("%Y-%m-%d").to_string()).await;
    }

    // Three tasks on a day, all three checked. A SOLO at 10 points each.
    let ids = instances_on(&url, couple, day_all).await;
    assert_eq!(ids.len(), 3, "the materializer made a task per template: {ids:?}");
    for id in &ids {
        check(&fx, &fx.alice, id).await;
    }

    // One of three.
    let mut ids = instances_on(&url, couple, day_some).await;
    let first = ids.remove(0);
    check(&fx, &fx.alice, &first).await;
    ids.clear();

    // The daily view is what materializes *today*, and nothing is checked on it.
    fx.daily(&fx.alice).await;

    let path = format!("/v1/calendar/summary?month={year}-{month:02}");
    let (status, body) = fx.call("GET", &path, &fx.alice, Value::Null).await;
    assert_eq!(status, 200, "summary: {body}");
    assert_eq!(body["month"], format!("{year}-{month:02}"), "{body}");

    let days = body["days"].as_array().expect("days");
    assert_eq!(
        days.len(),
        days_in_month(year, month) as usize,
        "every day of the month, in order"
    );

    let day = |n: u32| &days[(n - 1) as usize];
    let dom = |d: NaiveDate| d.day();

    // A day with no rows at all is `NONE` with a zero ratio, not a division by zero
    // and not a miss.
    let empty = days
        .iter()
        .find(|d| {
            d["total_tasks"] == 0
                && dom(d["date"].as_str().expect("date").parse().unwrap()) != dom(today)
        })
        .expect("a day nothing was materialized for");
    assert_eq!(empty["status"], "NONE", "an empty day: {empty}");
    assert_eq!(empty["completion_ratio"], 0.0, "{empty}");
    assert_eq!(empty["points_earned"], 0, "{empty}");

    if day_all.month() == month {
        let all = day(dom(day_all));
        assert_eq!(all["status"], "PERFECT", "3 of 3: {all}");
        assert_eq!(all["total_tasks"], 3, "{all}");
        assert_eq!(all["completed_tasks"], 3, "{all}");
        assert_eq!(all["completion_ratio"], 1.0, "{all}");
        assert_eq!(all["points_earned"], 30, "three solos at 10: {all}");
    }
    if day_some.month() == month {
        let some = day(dom(day_some));
        assert_eq!(some["status"], "PARTIAL", "1 of 3: {some}");
        assert_eq!(some["total_tasks"], 3, "{some}");
        assert_eq!(some["completed_tasks"], 1, "{some}");
        assert!(
            (some["completion_ratio"].as_f64().unwrap() - 1.0 / 3.0).abs() < 1e-4,
            "{some}"
        );
        assert_eq!(some["points_earned"], 10, "{some}");
    }
    if day_none.month() == month {
        let none = day(dom(day_none));
        assert_eq!(none["status"], "MISSED", "0 of 3, and yesterday: {none}");
        assert_eq!(none["total_tasks"], 3, "{none}");
        assert_eq!(none["points_earned"], 0, "{none}");
    }

    // Today, untouched, is not a miss — the day is not over.
    let now = day(dom(today));
    assert_eq!(now["status"], "NONE", "today is not over yet: {now}");
    assert_eq!(now["total_tasks"], 3, "the daily view materialized today: {now}");
    assert_eq!(now["completed_tasks"], 0, "{now}");

    // The same call for the partner is the same month.
    let (status, theirs) = fx.call("GET", &path, &fx.bob, Value::Null).await;
    assert_eq!(status, 200, "bob: {theirs}");
    assert_eq!(theirs, body, "a couple has one calendar");

    fx.teardown().await;
}

/// A future day that has tasks and nothing done is `NONE`, never `MISSED`.
///
/// It is a separate couple-window on purpose: putting the future day in *this* month
/// only works at the end of one, so the test asks for next month instead, where every
/// day is in the future and the cut is unambiguous.
#[tokio::test]
async fn a_future_day_with_tasks_is_never_missed() {
    let url = require_db("a_future_day_with_tasks_is_never_missed").await;
    let fx = couple_fixture(&url, "calendar_future").await;
    let couple = fx.couple;

    let next = month_after(Utc::now().date_naive());
    let (year, month) = (next.year(), next.month());
    let on = NaiveDate::from_ymd_opt(year, month, 15).unwrap();

    // A `ONE_OFF` dated in the future. The materializer's clause compares
    // `(t.created_at AT TIME ZONE c.timezone)::DATE = $2`, so moving `created_at`
    // forward is what makes a template due on a day that has not happened.
    let (status, body) = fx
        .call(
            "POST",
            "/v1/tasks/templates",
            &fx.alice,
            json!({
                "title": "Someday", "task_type": "SOLO", "assignee_mode": "EITHER",
                "recurrence_type": "ONE_OFF", "base_points": 10
            }),
        )
        .await;
    assert_eq!(status, 201, "template: {body}");
    let template = body["id"].as_str().expect("template id");
    let on_str = on.format("%Y-%m-%d").to_string();
    sqlx::query("UPDATE task_templates SET created_at = $2::DATE + TIME '09:00' WHERE id = $1::UUID")
        .bind(template)
        .bind(&on_str)
        .execute(&pool(&url))
        .await
        .expect("forward-date");
    materialize_day(&url, couple, &on_str).await;

    let path = format!("/v1/calendar/summary?month={year}-{month:02}");
    let (status, body) = fx.call("GET", &path, &fx.alice, Value::Null).await;
    assert_eq!(status, 200, "summary: {body}");

    let days = body["days"].as_array().expect("days");
    let day = &days[14];
    assert_eq!(day["date"], on_str, "{day}");
    assert_eq!(day["total_tasks"], 1, "the day has a task: {day}");
    assert_eq!(
        day["status"], "NONE",
        "a future day with nothing done is not a miss: {day}"
    );
    assert_eq!(day["points_earned"], 0, "{day}");

    // ...and the whole month is `NONE`, because nothing in it has happened.
    assert!(
        days.iter().all(|d| d["status"] == "NONE"),
        "an entire future month is one long NONE: {days:?}"
    );

    fx.teardown().await;
}

/// TASK-012's performance criterion: the month is one range scan, not 31 round trips.
///
/// The wall-clock assertion is the one that would actually catch a regression — a
/// per-day loop is 31 queries and shows up here. The `EXPLAIN` is the one that says
/// *why* it is fast, with `enable_seqscan` off because a table with a month of rows
/// is genuinely cheaper to scan whole and the planner would be right to. The claim
/// being tested is that `idx_instances_couple_date` can serve this predicate, which
/// is a question about the index, not about the planner's costing at 90 rows.
#[tokio::test]
async fn the_month_query_is_a_range_scan_inside_fifty_ms() {
    let url = require_db("the_month_query_is_a_range_scan_inside_fifty_ms").await;
    let fx = couple_fixture(&url, "calendar_perf").await;
    let couple = fx.couple;

    let today = Utc::now().date_naive();
    let (year, month) = (today.year(), today.month());
    let first = NaiveDate::from_ymd_opt(year, month, 1).unwrap();
    let last = first + chrono::Duration::days(days_in_month(year, month) as i64 - 1);

    for offset in 0..28 {
        let when = (first + chrono::Duration::days(offset))
            .format("%Y-%m-%d")
            .to_string();
        materialize_day(&url, couple, &when).await;
    }

    let (status, body) = fx
        .call(
            "GET",
            &format!("/v1/calendar/summary?month={year}-{month:02}"),
            &fx.alice,
            Value::Null,
        )
        .await;
    assert_eq!(status, 200, "warm-up: {body}");

    // The slowest of five, after the pool is warm and the plan is cached.
    let mut slowest = std::time::Duration::ZERO;
    for _ in 0..5 {
        let mut conn = pool(&url).acquire().await.expect("conn");
        let started = std::time::Instant::now();
        let summary = server::services::calendar::month_summary(&mut *conn, couple, year, month)
            .await
            .expect("summary");
        slowest = slowest.max(started.elapsed());
        assert_eq!(summary.days.len(), days_in_month(year, month) as usize);
    }
    assert!(
        slowest.as_millis() < 50,
        "a month of days took {}us",
        slowest.as_micros()
    );

    let explain = format!(
        "EXPLAIN SELECT i.scheduled_date AS day, COUNT(*) AS total_tasks
           FROM task_instances i
          WHERE i.couple_id = '{couple}'
            AND i.scheduled_date BETWEEN '{first}' AND '{last}'
          GROUP BY i.scheduled_date"
    );

    let mut conn = pool(&url).acquire().await.expect("conn");
    sqlx::query("SET enable_seqscan = off")
        .execute(&mut *conn)
        .await
        .expect("set");
    let plan: (String,) = sqlx::query_as(&explain)
        .fetch_one(&mut *conn)
        .await
        .expect("explain");
    sqlx::query("SET enable_seqscan = on")
        .execute(&mut *conn)
        .await
        .expect("reset");
    assert!(
        plan.0.contains("idx_instances_couple_date"),
        "the predicate is not served by the index:\n{}",
        plan.0
    );

    fx.teardown().await;
}

/// A malformed `month=` is a 400 with a code, not a parse failure at the edge.
#[tokio::test]
async fn a_malformed_month_is_a_400() {
    let url = require_db("a_malformed_month_is_a_400").await;
    let fx = couple_fixture(&url, "calendar_bad").await;

    for raw in ["banana", "2026-13", "2026-00", "2026", "2026-05-foo"] {
        let (status, body) = fx
            .call(
                "GET",
                &format!("/v1/calendar/summary?month={raw}"),
                &fx.alice,
                Value::Null,
            )
            .await;
        assert_eq!(status, 400, "`{raw}`: {body}");
        assert_eq!(body["error"]["code"], "INVALID_MONTH", "`{raw}`: {body}");
    }

    fx.teardown().await;
}

// ----------------------------------------------------------------- helpers ----

fn days_in_month(year: i32, month: u32) -> u32 {
    let first = NaiveDate::from_ymd_opt(year, month, 1).unwrap();
    let next = month_after(first);
    (next - first).num_days() as u32
}

fn month_after(d: NaiveDate) -> NaiveDate {
    if d.month() == 12 {
        NaiveDate::from_ymd_opt(d.year() + 1, 1, 1).unwrap()
    } else {
        NaiveDate::from_ymd_opt(d.year(), d.month() + 1, 1).unwrap()
    }
}

/// Three SOLO templates at 10 points, as a day with three tasks on it.
async fn make_daily_trio(fx: &fixture::Fixture, title: &str) -> Vec<String> {
    let mut ids = Vec::new();
    for n in 0..3 {
        let (status, body) = fx
            .call(
                "POST",
                "/v1/tasks/templates",
                &fx.alice,
                json!({
                    "title": format!("{title} {n}"), "task_type": "SOLO", "assignee_mode": "EITHER",
                    "recurrence_type": "DAILY", "base_points": 10
                }),
            )
            .await;
        assert_eq!(status, 201, "template {n}: {body}");
        ids.push(body["id"].as_str().expect("template id").to_string());
    }
    ids
}

async fn check(fx: &fixture::Fixture, who: &fixture::User, instance: &str) {
    let (status, body) = fx
        .call(
            "POST",
            &format!("/v1/tasks/instances/{instance}/check"),
            who,
            json!({}),
        )
        .await;
    assert!(matches!(status, 200 | 201), "check {}: {body}", who.id);
}

async fn materialize_day(url: &str, couple: Uuid, when: &str) {
    let mut conn = pool(url).acquire().await.expect("conn");
    let date = NaiveDate::parse_from_str(when, "%Y-%m-%d").expect("date");
    server::services::tasks::materialize_for_date(&mut *conn, couple, date)
        .await
        .expect("materialize");
}

async fn instances_on(url: &str, couple: Uuid, when: NaiveDate) -> Vec<String> {
    let mut conn = pool(url).acquire().await.expect("conn");
    sqlx::query_scalar::<_, String>(
        "SELECT id::TEXT FROM task_instances WHERE couple_id = $1 AND scheduled_date = $2::DATE ORDER BY id",
    )
    .bind(couple)
    .bind(when)
    .fetch_all(&mut *conn)
    .await
    .expect("instances")
}
