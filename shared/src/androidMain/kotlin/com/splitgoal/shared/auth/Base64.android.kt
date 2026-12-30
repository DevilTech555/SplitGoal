package com.splitgoal.shared.auth

/**
 * [base64Decode] on Android.
 *
 * `android.util.Base64` rather than a hand-rolled decoder: it is in the platform,
 * it is the same code the JVM tests run against, and a JWT segment is at most a few
 * hundred bytes so there is nothing to gain from an allocation-free path.
 *
 * `DEFAULT` and not `NO_WRAP` — the input is a single segment with no line breaks,
 * and the flags only differ in how they treat `\n`, which cannot appear.
 */
actual fun base64Decode(input: String): String =
    android.util.Base64.decode(input, android.util.Base64.DEFAULT).decodeToString()