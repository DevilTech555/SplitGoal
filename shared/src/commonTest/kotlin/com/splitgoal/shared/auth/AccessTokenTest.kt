        assertEquals("YWJ-", base64Url("ab>"))
        assertEquals("YWJ_", base64Url("ab?"))

        for (text in listOf("ab>", "ab?", "The Millers — 2026-12-30", "\u0000\uFF\u1234")) {
            val encoded = base64Url(text)
            assertFalse(encoded.contains('+'), "no `+` outside the url-safe alphabet: $encoded")