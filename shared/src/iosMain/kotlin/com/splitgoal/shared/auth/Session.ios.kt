package com.splitgoal.shared.auth

import kotlinx.cinterop.COpaquePointer
import kotlinx.cinterop.COpaquePointerVar
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.alloc
import kotlinx.cinterop.allocArray
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.ptr
import kotlinx.cinterop.set
import kotlinx.cinterop.usePinned
import kotlinx.cinterop.value
import platform.CoreFoundation.CFDictionaryCreate
import platform.CoreFoundation.CFDictionaryRef
import platform.CoreFoundation.CFRelease
import platform.CoreFoundation.kCFBooleanTrue
import platform.CoreFoundation.kCFTypeDictionaryKeyCallBacks
import platform.CoreFoundation.kCFTypeDictionaryValueCallBacks
import platform.Foundation.CFBridgingRelease
import platform.Foundation.CFBridgingRetain
import platform.Foundation.NSData
import platform.Foundation.create
import platform.Security.SecItemAdd
import platform.Security.SecItemCopyMatching
import platform.Security.SecItemDelete
import platform.Security.SecItemUpdate
import platform.Security.errSecDuplicateItem
import platform.Security.errSecItemNotFound
import platform.Security.errSecSuccess
import platform.Security.kSecAttrAccessible
import platform.Security.kSecAttrAccessibleAfterFirstUnlockThisDeviceOnly
import platform.Security.kSecAttrAccount
import platform.Security.kSecAttrService
import platform.Security.kSecClass
import platform.Security.kSecClassGenericPassword
import platform.Security.kSecMatchLimit
import platform.Security.kSecMatchLimitOne
import platform.Security.kSecReturnData
import platform.Security.kSecValueData
import platform.posix.memcpy

/**
 * The token's home on iOS: the keychain, as a generic password item.
 *
 * Uses `CFDictionaryCreate` inside `memScoped` instead of casting Kotlin `Map`s,
 * sets `kSecAttrAccessibleAfterFirstUnlockThisDeviceOnly`, keeps lookup-only keys
 * (`kSecMatchLimit`, `kSecReturnData`) out of `SecItemAdd`/`SecItemUpdate`, releases
 * retained CoreFoundation references via `CFRelease` / `CFBridgingRelease`, and falls
 * back to `SecItemUpdate` on `errSecDuplicateItem` so new tokens are never dropped.
 */
@OptIn(ExperimentalForeignApi::class)
class KeychainKeyValueStore : KeyValueStore {

    override fun read(): String? = withBaseQuery { base ->
        memScoped {
            val result = alloc<COpaquePointerVar>()
            val queryEntries = base + listOf(
                kSecMatchLimit to kSecMatchLimitOne,
                kSecReturnData to kCFBooleanTrue,
            )
            val status = withCFDictionary(queryEntries) { dict ->
                SecItemCopyMatching(dict, result.ptr)
            }
            if (status != errSecSuccess) return@memScoped null

            val cfRef = result.value ?: return@memScoped null
            // Transfer ownership of the +1 retained CFDataRef returned by SecItemCopyMatching.
            val data = CFBridgingRelease(cfRef) as? NSData ?: return@memScoped null
            val length = data.length.toInt()
            if (length == 0) return@memScoped null
            val src = data.bytes ?: return@memScoped null

            val bytes = ByteArray(length)
            bytes.usePinned { pinned ->
                memcpy(pinned.addressOf(0), src, data.length)
            }
            bytes.decodeToString()
        }
    }

    override fun write(value: String) {
        val bytes = value.encodeToByteArray()
        val data = bytes.usePinned { pinned ->
            NSData.create(bytes = pinned.addressOf(0), length = bytes.size.toULong())
        }
        val dataRef = CFBridgingRetain(data)
        try {
            withBaseQuery { base ->
                val valueAttrs = listOf(
                    kSecValueData to dataRef,
                    kSecAttrAccessible to kSecAttrAccessibleAfterFirstUnlockThisDeviceOnly,
                )
                val addStatus = withCFDictionary(base + valueAttrs) { dict ->
                    SecItemAdd(dict, null)
                }
                when (addStatus) {
                    errSecSuccess -> Unit
                    errSecDuplicateItem -> {
                        val updateStatus = withCFDictionary(base) { queryDict ->
                            withCFDictionary(valueAttrs) { attrsDict ->
                                SecItemUpdate(queryDict, attrsDict)
                            }
                        }
                        if (updateStatus != errSecSuccess) {
                            error("keychain update failed with status $updateStatus")
                        }
                    }

                    else -> error("keychain write failed with status $addStatus")
                }
            }
        } finally {
            if (dataRef != null) CFRelease(dataRef)
        }
    }

    override fun clear() {
        withBaseQuery { base ->
            val status = withCFDictionary(base) { dict ->
                SecItemDelete(dict)
            }
            if (status != errSecSuccess && status != errSecItemNotFound) {
                error("keychain delete failed with status $status")
            }
        }
    }

    private inline fun <T> withBaseQuery(
        block: (List<Pair<COpaquePointer?, COpaquePointer?>>) -> T,
    ): T {
        val serviceRef = CFBridgingRetain(SERVICE)
        return try {
            block(
                listOf(
                    kSecClass to kSecClassGenericPassword,
                    kSecAttrService to serviceRef,
                    kSecAttrAccount to serviceRef,
                ),
            )
        } finally {
            if (serviceRef != null) CFRelease(serviceRef)
        }
    }

    private inline fun <T> withCFDictionary(
        entries: List<Pair<COpaquePointer?, COpaquePointer?>>,
        block: (CFDictionaryRef?) -> T,
    ): T = memScoped {
        val count = entries.size
        val keys = allocArray<COpaquePointerVar>(count)
        val values = allocArray<COpaquePointerVar>(count)
        entries.forEachIndexed { index, (k, v) ->
            keys[index] = k
            values[index] = v
        }
        val dict = CFDictionaryCreate(
            allocator = null,
            keys = keys,
            values = values,
            numValues = count.toLong(),
            keyCallBacks = kCFTypeDictionaryKeyCallBacks.ptr,
            valueCallBacks = kCFTypeDictionaryValueCallBacks.ptr,
        )
        try {
            block(dict)
        } finally {
            if (dict != null) CFRelease(dict)
        }
    }

    private companion object {
        const val SERVICE = "com.splitgoal.app.access_token"
    }
}

/** The platform entry point, matching Android's. */
fun keychainKeyValueStore(): KeyValueStore = KeychainKeyValueStore()

/**
 * Unix seconds.
 *
 * `time(nil)` avoids allocating an `NSDate` object just to read the epoch clock.
 */
@OptIn(ExperimentalForeignApi::class)
actual fun currentEpochSeconds(): Long =
    platform.posix.time(null).toLong()
