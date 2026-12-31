package com.splitgoal.shared.auth

import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.usePinned
import platform.Foundation.NSData
import platform.Foundation.create
import platform.posix.memcpy

/**
 * [base64Decode] on iOS.
 *
 * Converts URL-safe base64 (`-`/`_`) to standard base64 (`+`/`/`) and restores
 * missing `=` padding before calling `NSData.create(base64EncodedString = ...)`,
 * which requires the standard padded alphabet.
 */
@OptIn(ExperimentalForeignApi::class)
actual fun base64Decode(input: String): String {
    val normalized = input
        .trim()
        .replace('-', '+')
        .replace('_', '/')
        .let { s ->
            val rem = s.length % 4
            if (rem == 0) s else s + "=".repeat(4 - rem)
        }
    val data = NSData.create(base64EncodedString = normalized, options = 0u) ?: return ""
    val length = data.length.toInt()
    if (length == 0) return ""
    val src = data.bytes ?: return ""
    val bytes = ByteArray(length)
    bytes.usePinned { pinned ->
        memcpy(pinned.addressOf(0), src, data.length)
    }
    return bytes.decodeToString()
}
