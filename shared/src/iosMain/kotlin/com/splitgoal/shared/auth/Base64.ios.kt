package com.splitgoal.shared.auth

import kotlinx.cinterop.usePinned
import platform.foundation.NSData

/**
 * [base64Decode] on iOS.
 *
 * `NSData`'s base64 initializer, which accepts both alphabets and both padding
 * conventions, so the normalization the caller already did is tolerated rather than
 * required.
 *
 * The nil return is the interesting part. `dataWithBase64EncodedString` returns nil
 * on garbage instead of throwing, and a nil here means the segment was not base64 —
 * which [com.splitgoal.shared.auth.AccessToken.parse] already treats as "not a JWT",
 * so it is surfaced as an empty string rather than an ObjC exception crossing into
 * Kotlin. Throwing would be survivable (the caller has a `runCatching`) but the
 * empty result is the honest answer: there were no decodable bytes.
 */
actual fun base64Decode(input: String): String {
    val data = NSData.dataWithBase64EncodedString(input) ?: return ""
    val length = data.length.toInt()
    if (length == 0) return ""
    val bytes = ByteArray(length)
    bytes.usePinned { pinned ->
        // NSData.getBytes copies into a caller-owned buffer. The pin is what keeps
        // the GC from moving the array out from under the copy in the same call.
        data.getBytes(pinned.addressOf(0))
    }
    return bytes.decodeToString()
}