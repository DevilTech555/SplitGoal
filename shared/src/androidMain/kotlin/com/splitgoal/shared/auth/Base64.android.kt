package com.splitgoal.shared.auth

import java.util.Base64

/**
 * [base64Decode] on Android.
 *
 * Uses `java.util.Base64.getUrlDecoder()` (available on API 26+, matching `minSdk = 26`)
 * so JWT base64url segments decode identically on both Android devices and JVM unit tests.
 */
actual fun base64Decode(input: String): String {
    val trimmed = input.trim().trimEnd('=')
    return Base64.getUrlDecoder().decode(trimmed).decodeToString()
}
