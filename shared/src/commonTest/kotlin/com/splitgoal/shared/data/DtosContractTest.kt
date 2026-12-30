               "streak_freeze_cost":50,"some_future_thing":{"a":[1,2]}}""",
        )
        val stub = StubApi(Route("GET", "/users/me", grown))
        assertEquals(ALICE_ID, stub.api.currentUser().map().id)
    }

    /** A date the client cannot parse degrades to the 1st rather than dropping the day. */
    @Test
    fun unparseableDateDegradesToTheFirst() {
        assertEquals(1970, parseDate("not-a-date").year)
        // The one that would have been wrong: a two-digit month, misread as one digit.
        assertEquals(2026, parseDate("2026-13-45").year)
        assertEquals(12, parseDate("2026-12-30garbage").monthNumber)
        // The day is *not* salvaged — the contract is "the first of that month", and
        // rescuing a day out of a string the calendar rejected would mean trusting the
        // only field the parser has already seen fail on.
        assertEquals(1, parseDate("2026-12-30garbage").dayOfMonth)
        assertEquals(12, parseDate("2026-12").monthNumber, "a truncated date still has its month")
    }

    // ------------------------------------------------------------ request path ---

    /**
     * `explicitNulls`, and why it is not the default.
     *
     * The backend's upsert is `COALESCE(EXCLUDED.avatar_url, users.avatar_url)`, so an
     * absent field and a null field mean *different things to it* depending on which
     * code path reads it. Encoding the null keeps the client's intent legible on the