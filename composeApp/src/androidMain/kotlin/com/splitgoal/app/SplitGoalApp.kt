package com.splitgoal.app

import android.app.Application
import com.navbyte.authservice.sdk.client.ClientAuthSdk
import com.splitgoal.shared.auth.KeyValueStore
import com.splitgoal.shared.di.splitGoalModule
import com.splitgoal.shared.network.SplitGoalConfig
import org.koin.android.ext.koin.androidContext
import org.koin.android.ext.koin.androidLogger
import org.koin.core.context.startKoin
import org.koin.core.logger.Level

/**
 * The Koin graph, started once per process.
 *
 * This is the only place [splitGoalModule] is invoked from Android. The iOS side has
 * the same job in its own entry point, and the asymmetry is the point: the *module* is
 * common and the *arguments* are not. `SplitGoalConfig` is a common value; the
 * [KeyValueStore] it is paired with is built from a `Context` here and from nothing at
 * all on Darwin, which is exactly why [KeyValueStore] is an interface rather than an
 * `expect class`.
 *
 * A [Application] and not a `ComponentActivity`: `startKoin` must happen before the
 * first injection and before any coroutine can touch the graph, and the Activity's
 * `onCreate` is not early enough for a `setContent` that resolves in composition.
 */
class SplitGoalApp : Application() {

    override fun onCreate() {
        super.onCreate()

        startKoin {
            // Fully qualified because BuildConfig is generated per module and
            // `namespace` puts it at com.splitgoal.app — the same package as this file,
            // so it would resolve either way. It is spelled out so the next reader does
            // not have to open the generated file to find out which one it is.
            if (com.splitgoal.app.BuildConfig.DEBUG) androidLogger(Level.DEBUG)
            androidContext(this@SplitGoalApp)
            modules(
                splitGoalModule(
                    config = SplitGoalConfig.LOCAL,
                    keyValueStore = keyValueStore(this@SplitGoalApp),
                ),
            )
        }

        // Before the first composition: SplitGoalRoot reads AuthSdk.authState, which
        // is only restored once the SDK knows where the auth server is.
        ClientAuthSdk.initialize(
            baseUrl = AUTH_BASE_URL,
            sdkAppToken = SDK_APP_TOKEN,
        )
    }
}

// The auth server. 10.0.2.2 is the emulator's alias for the host machine; a
// physical device needs the LAN IP of wherever auth_server runs.
private const val AUTH_BASE_URL = "http://10.0.2.2:8080"

// The backend-issued, 10-year SDK App Token. Admin console → the SplitGoal client
// app → generate SDK token, or `POST /admin/clients/{id}/sdk-token`.
private const val SDK_APP_TOKEN = "PASTE-SDK-APP-TOKEN"

/**
 * The store for this platform.
 *
 * A function and not an inline call to `EncryptingKeyValueStore(context)` so that the
 * single platform-shaped construction in the app is one line, visible here, next to the
 * only thing that chooses it.
 */
private fun keyValueStore(context: Application): KeyValueStore =
    com.splitgoal.shared.auth.EncryptingKeyValueStore(context)