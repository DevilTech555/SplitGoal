        .bind(title)
        .bind(cost)
        .execute(&mut *tx)
        .await?;
    }

    // --- instances + completions ---------------------------------------------
    for t in TEMPLATES {
        for (day_offset, who) in t.days {
            let date = today - chrono::Duration::days(*day_offset);

            // One instance per (template, cycle). The UNIQUE from V5 is what makes
            // this idempotent, so the instance id can be generated.
            sqlx::query(
                r#"
                INSERT INTO task_instances (template_id, couple_id, scheduled_date, task_type)
                VALUES ($1, $2, $3, $4)
                ON CONFLICT (template_id, scheduled_date) DO NOTHING