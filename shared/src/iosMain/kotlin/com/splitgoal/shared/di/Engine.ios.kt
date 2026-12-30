package com.splitgoal.shared.di

import io.ktor.client.engine.HttpClientEngine
import io.ktor.client.engine.darwin.Darwin

/**
 * The engine on iOS: Darwin, i.e. `URLSession`.
 *
 * The one engine that is not a choice. CIO opens its own sockets and manages its own
 * TLS, which means a connection suspended when the app backgrounds is a connection
 * the next request has to redo — including the TLS handshake, on a cellular radio
 * that was idle. `URLSession` is what the rest of the app's networking already uses,
 * and it resumes.
 *
 * The `config {}` block is where `NSURLSessionConfiguration` would go — background
 * identifiers, `waitsForConnectivity` — and is left empty because none of it is
 * needed until the SSE stream in TASK-017 wants a background session.
 *
 * `Darwin.create()` and not `Darwin`: `Darwin` is the *factory* object, so returning
 * it would be a `Darwin` where an `HttpClientEngine` is expected. The no-arg `create`
 * comes from `HttpClientEngineContainer` and is the one that takes no configuration,
 * which is exactly the empty `config {}` above.
 */
actual fun httpClientEngine(): HttpClientEngine = Darwin.create()