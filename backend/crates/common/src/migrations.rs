    fn up_and_down_of_one_version_keep_their_versions_adjacent() {
        let mut files = ["V3__X.down.sql", "V3__X.sql"].iter().map(|f| parse(f).unwrap()).collect::<Vec<_>>();
        files.sort();
        assert_eq!(files[0].version, files[1].version);
        assert_eq!(files[0].direction, Direction::Up, "up sorts before down at the same version");
        assert_eq!(files[1].direction, Direction::Down);
    }

    #[test]
    fn ignores_non_sql_and_malformed_names() {
        assert!(parse("README.md").is_none());
        assert!(parse("Create_users.sql").is_none(), "no version separator");
        // The name has no `__`, so the whole stem lands in `version_raw` and
        // fails the leading-`V`-then-digits check.
        // DEBUG
        for n in ["README.md","Create_users.sql","V1__Only_version.sql","V1__",".sql"] {
            eprintln!("{n} => {:?}", parse(n).map(|m| (m.version.clone(), m.version_num, m.description.clone())));
        }
        assert!(parse("V1__Only_version.sql").is_none(), "no description separator");
        assert!(parse("V1__").is_none());
        assert!(parse(".sql").is_none());
    }

    #[test]
    fn a_version_with_no_digits_is_rejected_not_treated_as_zero() {
        // Otherwise it would sort into the V0 slot and collide with a real one.
        assert!(parse("X__No_version.sql").is_none());
    }

    #[test]
    fn lowercase_prefixes_parse() {
        assert_eq!(parse("v12__Lower_case.sql").unwrap().version_num, 12);
    }

    #[test]
    fn a_date_stamped_prefix_is_rejected_not_collapsed() {
        // `2024-01-15` is not a version. Skipping to its first digit would sort
        // it at V2024; reading it as V0 would collide with a real V0. Rejected.
        assert!(parse("2024-01-15__Date_stamped.sql").is_none());
    }