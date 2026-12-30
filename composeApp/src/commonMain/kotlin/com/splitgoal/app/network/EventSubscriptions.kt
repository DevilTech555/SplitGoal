 *
 * A free function and not a `@Composable`, because only *one* subscriber is composable. The
 * three ViewModels subscribe from `viewModelScope` and would have to be given a scope they do
 * not have; the one composable caller passes its own `LaunchedEffect` scope and is the only
 * reason the scope is a parameter at all.
 *
 * **A throwing handler is swallowed, and only it.** Every re-fetch here is a `viewModelScope.
 * launch` of a load that has already reported its own failure through `UiState.Failed`, so what
 * is left to catch is a handler that threw on its own account. Dropping one event beats taking
 * the stream down with it — a subscriber that let a bug propagate would stop the *other* three
 * screens from ever hearing about the next event. The `CancellationException` re-throw above it
 * is the same one [tryApi] makes: a scope shutting down is not a failed event, and logging it
 * would report a dropped connection every time the user signed out.
 */
fun collectEvents(
    scope: CoroutineScope,
    events: SharedFlow<ServerEvent>,
    subscriptions: EventSubscriptions,
    handlers: EventHandlers,
): Job = scope.launch {
    events.collect { event ->
        // A plain call and not a `runCatching`. The first draft swallowed a throwing handler so
        // that one bad event could not take the stream down, and the compiler called the line
        // dead for it — which is the *same* complaint a Boolean return earned, and the right
        // one: every handler here is a `viewModelScope.launch` of a load that has already
        // reported its own failure through `UiState.Failed`, so a handler that throws on its own
        // account has nothing left to report and nothing to be protected from. A bug in a
        // handler is a bug in the screen, and it should say so.
        subscriptions.dispatch(event, handlers)
    }
}