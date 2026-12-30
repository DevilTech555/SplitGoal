    let freezes: i64 = sqlx::query_scalar(
        "SELECT count(*) FROM point_transactions WHERE user_id = $1 AND reason = 'STREAK_FREEZE'",
    )
    .bind(fx.alice.id)
    .fetch_one(&pool(&url))
    .await
    .expect("count");
    assert_eq!(freezes, 1, "one ledger row for the purchase, got {freezes}");

    // V13. Two gap days, two charges. The charge is a *difference*: a window that has
    // slid off an old gap day makes the spend shrink, and a plain assignment would
    // turn that into a refund — or a re-charge.
    let (spent, available) = freeze_columns(&url, fx.couple).await;
    assert_eq!((spent, available), (2, 0), "two gaps bridged, both charged: {spent}/{available}");

    // Re-deriving must not move either column. This is the V13 assertion: the walk is
    // idempotent over a window it has already charged.
    let (current, longest) = recalculate_direct(&url, fx.couple, 373).await;
    assert_eq!(current, 2, "the two counted days survive a re-derivation: {current}");
    assert_eq!(longest, 2, "{longest}");
    let (spent2, available2) = freeze_columns(&url, fx.couple).await;
    assert_eq!(
        (spent2, available2), (spent, available),
        "a second re-derivation re-charges nothing: {spent}/{available} -> {spent2}/{available2}"
    );

    fx.teardown().await;
}

// ----------------------------------------------------------------- helpers ----

/// A duo task, as a today-instance the fixture can check.
///
/// The daily view is keyed by `template_id`, not by title — `instance_of` looks the
/// template's uuid up in it, so the title is only a label.
async fn make_duo(fx: &fixture::Fixture, who: &User, title: &str, base: i32) -> String {
    let (status, body) = fx
        .call("POST", "/v1/tasks/templates", who, json!({"title": title, "task_type": "DUO", "base_points": base}))
        .await;
    assert_eq!(status, 201, "template {title}: {body}");
    let template = body["id"].as_str().expect("template id").to_string();
    fx.instance_of(who, &template).await
}

async fn check(fx: &fixture::Fixture, who: &User, instance: &str) {
    let (status, body) = fx
        .call("POST", &format!("/v1/tasks/instances/{instance}/check"), who, json!({}))
        .await;
    assert!(matches!(status, 200 | 201), "check {}: {body}", who.id);
}

/// A `ONE_OFF` template due on a past date, as that date's instance id.
///
/// The daily view only shows today, so a past instance is looked up by the pair the
/// materializer's unique constraint is on: `(template_id, scheduled_date)`.
async fn one_off(fx: &fixture::Fixture, who: &User, title: &str, base: i32, when: &str) -> String {
    let url = &fx.url;
    let (status, body) = fx
        .call(
            "POST",