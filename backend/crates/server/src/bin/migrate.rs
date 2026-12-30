    };

    // Annotated because the `reset` arm uses `?`: without a target type the
    // arm's block has no `FromResidual` to desugar against.
    type CmdResult = Result<String, Box<dyn std::error::Error + Send + Sync>>;

    let result: CmdResult = match command {
        "up" => run_migrations(&pool, SERVICE).await.map(|n| format!("applied {n} migration(s)")),
        "down" if all => rollback_all(&pool, SERVICE).await.map(|n| format!("reverted {n} migration(s)")),
        "down" => rollback_last(&pool, SERVICE).await.map(|v| match v {
            Some(version) => format!("reverted {version}"),
            None => "nothing to revert".to_string(),
        }),
        "reset" => {
            let n = rollback_all(&pool, SERVICE).await?;
            let up = run_migrations(&pool, SERVICE).await?;
            Ok(format!("reverted {n}, reapplied {up}"))
        }
        "status" => status(&pool).await,
        other => Err(format!("unknown command `{other}` (up | down | reset | status)").into()),
    };

    match result {
        Ok(msg) => {
            println!("{msg}");
            ExitCode::SUCCESS
        }
        Err(e) => {
            eprintln!("error: {e}");
            ExitCode::FAILURE
        }
    }