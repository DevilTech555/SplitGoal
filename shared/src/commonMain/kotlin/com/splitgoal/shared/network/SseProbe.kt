package com.splitgoal.shared.network

import io.ktor.sse.ServerSentEvent

@Suppress("unused")
internal fun sseProbe(event: ServerSentEvent): String = event.data ?: ""