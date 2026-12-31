package com.splitgoal.shared.di

import com.splitgoal.shared.auth.KeyValueStore
import com.splitgoal.shared.auth.SessionManager
import com.splitgoal.shared.network.SplitGoalApi
import com.splitgoal.shared.network.SplitGoalConfig
import io.ktor.client.HttpClient
import io.ktor.client.engine.HttpClientEngine
import io.ktor.client.plugins.contentnegotiation.ContentNegotiation
import io.ktor.client.plugins.defaultRequest
import io.ktor.serialization.kotlinx.json.json
import org.koin.core.module.Module
import org.koin.core.module.dsl.singleOf
import org.koin.dsl.module

/**
 * The graph.
 *
 * Three things are registered and each has exactly one reason to be:
 *
 *  - [SplitGoalConfig] — a base URL, injected so a test or a second environment is a
 *    different module and not a different build.
 *  - [SessionManager] — which *is* the [com.splitgoal.shared.auth.TokenProvider] the
 *    API client takes (KMP-003), bound as both so either name resolves.
 *  - [SplitGoalApi] — the only consumer of an `HttpClient`, and the only place the
 *    engine is turned into routes.
 *
 * **The engine is the one platform-shaped thing.** [httpClientEngine] is an
 * `expect fun` with an actual per platform — CIO in common, OkHttp on Android,
 * Darwin on iOS. It is a function and not a Koin qualifier because there is one
 * correct answer per platform and a qualifier would let a caller pick the wrong one.
 *
 * [SplitGoalApi] is `single`, not `factory`: it holds an `HttpClient`, which holds a
 * connection pool, and a pool per ViewModel would be a pool per navigation event.
 */
fun splitGoalModule(
    config: SplitGoalConfig,
    keyValueStore: KeyValueStore,
): Module = module {
    // The store arrives as a parameter and not from the graph, because the two
    // platform entry points have different shapes — Android's takes a Context, iOS's
    // takes nothing — and a common-side factory would have to name the Context.
    single { config }

    single { keyValueStore }

    // Koin's singleOf resolves every constructor parameter, including ones with
    // default values, so Json must be in the graph even though SplitGoalApi
    // defaults it.
    single { SplitGoalApi.defaultJson }

    single { SessionManager(get()) }
    single<com.splitgoal.shared.auth.TokenProvider> { get<SessionManager>() }

    single {
        HttpClient(httpClientEngine()) {
            expectSuccess = false
            install(ContentNegotiation) {
                json(SplitGoalApi.defaultJson)
            }
            defaultRequest {
                // Nothing to set: SplitGoalApi builds absolute URLs from the config,
                // so a baseURL here would only be a second source of the same value.
                // It is set because Ktor's logging plugin wants one, and because a
                // relative URL in a log line is not one.
                url(config.baseUrl)
            }
        }
    }

    singleOf(::SplitGoalApi)
}

/**
 * The platform HTTP engine.
 *
 * An `expect` because the engine is the one thing in the client that cannot be
 * written in `commonMain` — CIO is the common default and would work everywhere, but
 * OkHttp and Darwin bring connection pooling and TLS behaviour tuned to their
 * platform, and on iOS the difference is a connection that survives backgrounding.
 *
 * The actuals live in `di/` beside this file, next to the only call site.
 */
expect fun httpClientEngine(): HttpClientEngine