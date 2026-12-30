package com.splitgoal.shared.auth

import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.*
import platform.CoreFoundation.CFDictionaryRef
import platform.Foundation.*
import platform.Security.SecItemAdd
import platform.Security.SecItemCopyMatching
import platform.Security.SecItemDelete
import platform.Security.errSecDuplicateItem
import platform.Security.errSecSuccess
import platform.Security.kSecAttrAccount
import platform.Security.kSecAttrService
import platform.Security.kSecClass
import platform.Security.kSecClassGenericPassword
import platform.Security.kSecMatchLimit
import platform.Security.kSecMatchLimitOne
import platform.Security.kSecReturnData
import platform.Security.kSecValueData

/**
 * The token's home on iOS: the keychain, as a generic password item.
 *
 * The keychain and not `UserDefaults`, which is the wrong store for a bearer
 * credential in two ways: it is not encrypted at rest, and it is included in an
 * unencrypted iCloud/iTunes backup, so a token would leave the device in a file the
 * user can read on a laptop. The keychain survives a reinstall too, which is a
 * feature for a session and a wart for a test — [clear] is the only way out.
 *
 * No arguments, because the keychain needs none: the item is found by service and
 * account, both constants here. Android's needs a [android.content.Context], which
 * is why [KeyValueStore] is an interface and not an `expect class`.
 *
 * The imports are package-cased, not package-lowercased, and that is worth stating
 * because every one of these lines was wrong in the same way: the packages are
 * `platform.Foundation`, `platform.Security` and `platform.CoreFoundation`, with the
 * framework's own capitalisation, and `platform.security` is an unresolved reference
 * rather than a near miss. Kotlin package names are case-sensitive and ObjC
 * frameworks are imported under their ObjC names.
 *
 * `CFDictionaryRef` is in `platform.CoreFoundation` and not in `platform.Security`,
 * which is where every symbol used *with* it lives.
 */
@OptIn(ExperimentalForeignApi::class)
class KeychainKeyValueStore : KeyValueStore {

    override fun read(): String? = memScoped {
        // `SecItemCopyMatching`'s result argument is an out-pointer, so the slot is
        // allocated on the stack and read after the call returns.
        val result = alloc<COpaquePointerVar>()
        val status = SecItemCopyMatching(query() as CFDictionaryRef, result.ptr)

        // A miss is not an error worth surfacing: "no token stored" is the signed-out
        // state, and the keychain reports it as a status code, not a nil.
        if (status != errSecSuccess) return@memScoped null

        val data = result.value as? NSData ?: return@memScoped null
        val length = data.length.toInt()
        if (length == 0) return@memScoped null

        val bytes = ByteArray(length)
        bytes.usePinned { pinned -> data.getBytes(pinned.addressOf(0)) }
        bytes.decodeToString()
    }

    override fun write(value: String) {
        // Delete then add rather than SecItemUpdate: the item may or may not exist,
        // and a delete-then-add is two calls whose order is forced, against an update
        // that fails on the first write and has to fall back anyway.
        val bytes = value.encodeToByteArray()
        // The bytes overload wants a CPointer and a length, not a ByteArray, so the
        // array is pinned for the duration of the call. The NSData outlives that pin
        // because `+dataWithBytes:length:` copies into its own storage — the
        // no-copy variant is a different initializer, and `freeWhenDone` is the
        // third overload that would have wanted the pin to outlive it.
        val data = bytes.usePinned { pinned ->
            NSData.create(pinned.addressOf(0), bytes.size.toULong())
        }

        SecItemDelete(query() as CFDictionaryRef)

        val addQuery = query() + mapOf<Any?, Any?>(kSecValueData to data)
        val status = SecItemAdd(addQuery as CFDictionaryRef, null)
        // -25299 on the add would mean an item survived the delete, which cannot
        // happen given the call above; tolerated rather than fatal, because a token
        // that is already correct is not a failure.
        if (status != errSecSuccess && status != errSecDuplicateItem) {
            error("keychain write failed with status $status")
        }
    }

    override fun clear() {
        SecItemDelete(query() as CFDictionaryRef)
    }

    /**
     * The lookup query, and the one place the three calls agree on what identifies an
     * item.
     *
     * `Any?` for both type parameters and not a star projection on the value: the
     * write has to append a second entry to this map, and `Map<Any?, *>.plus(...)`
     * cannot infer K and V through a star. `Any?` is also the shape the Security
     * constants want, since `kSecClass` and friends are not one type.
     */
    private fun query(): Map<Any?, Any?> = mapOf(
        kSecClass to kSecClassGenericPassword,
        kSecAttrService to SERVICE,
        kSecAttrAccount to SERVICE,
        kSecMatchLimit to kSecMatchLimitOne,
        kSecReturnData to true,
    )

    private companion object {
        const val SERVICE = "com.splitgoal.app.access_token"
    }
}

/** The platform entry point, matching Android's. */
fun keychainKeyValueStore(): KeyValueStore = KeychainKeyValueStore()

/**
 * Unix seconds.
 *
 * `time(nil)` and not `NSDate().timeIntervalSince1970`: the former is one C call and
 * the latter allocates an object to read a value out of it.
 *
 * Opt-in for the same reason as everything above it: `platform.posix` is cinterop,
 * and `time` is the C function under its C name.
 */
@OptIn(ExperimentalForeignApi::class)
actual fun currentEpochSeconds(): Long =
    platform.posix.time(null).toLong()