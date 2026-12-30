package com.splitgoal.shared.auth

import android.content.Context
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey

/**
 * The token's home on Android: `EncryptedSharedPreferences`.
 *
 * A JWT is a bearer credential — whoever holds it is the user until it expires — so
 * plaintext `SharedPreferences` in an app that may be rooted or backed up is the
 * wrong default.
 *
 * [KeyValueStore] is an interface rather than an `expect class` for exactly this
 * reason: the constructor needs a [Context], and an expect's constructors are
 * declared in `commonMain`. [encryptingKeyValueStore] is the platform-side entry
 * point, and the DI module calls it with the application context it already has.
 *
 * `EncryptedSharedPreferences` is built lazily on first use rather than at
 * construction: the first call generates a key in the AndroidKeyStore, which is slow
 * enough to be worth not paying during DI setup, and a store that is constructed and
 * never read should not pay for it.
 */
class EncryptingKeyValueStore(context: Context) : KeyValueStore {
    private val appContext = context.applicationContext

    private val prefs: android.content.SharedPreferences by lazy {
        val masterKey = MasterKey.Builder(appContext)
            .setKeyScheme(MasterKey.KeyScheme.AES256_GCM)
            .build()
        EncryptedSharedPreferences.create(
            appContext,
            PREFS_NAME,
            masterKey,
            EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
            EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM,
        )
    }

    override fun read(): String? = prefs.getString(KEY, null)

    override fun write(value: String) {
        prefs.edit().putString(KEY, value).apply()
    }

    override fun clear() {
        prefs.edit().remove(KEY).apply()
    }

    private companion object {
        const val PREFS_NAME = "splitgoal.session"
        const val KEY = "splitgoal.access_token"
    }
}

/** The platform entry point, named so `iosMain` can offer the same shape. */
fun encryptingKeyValueStore(context: Context): KeyValueStore = EncryptingKeyValueStore(context)

/**
 * Unix seconds.
 *
 * `System.currentTimeMillis() / 1000` and not `Instant.now()`: the value is
 * compared against a JWT's `exp`, which is already in seconds, and converting both
 * ways only creates a place to be off by a factor of a thousand.
 */
actual fun currentEpochSeconds(): Long = System.currentTimeMillis() / 1000L