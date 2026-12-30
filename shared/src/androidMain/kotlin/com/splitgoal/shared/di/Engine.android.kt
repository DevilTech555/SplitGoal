package com.splitgoal.shared.di

import io.ktor.client.engine.HttpClientEngine
import io.ktor.client.engine.okhttp.OkHttp

/**
 * The engine on Android: OkHttp.
 *
 * CIO would work — it is the common engine and it is what the JVM tests use — but
 * OkHttp is the one whose connection pool and TLS are tuned for Android, and the
 * difference that matters is [android.os.Process] lifecycle: a connection dropped
 * when the app is backgrounded is a connection OkHttp re-establishes and CIO does
 * not always.
 *
 * `config {}` is left at its defaults deliberately. The pool and timeout values are
 * the ones Ktor ships, and a hand-tuned `pingInterval` here would be a guess about
 * the backend's keep-alive that the backend's own config answers better.
 */
actual fun httpClientEngine(): HttpClientEngine = OkHttp.create()