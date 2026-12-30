 * this is where the type comes back.
 */
@Suppress("UNCHECKED_CAST")
internal fun <T> UiState<T>.payloadOr(default: T): T = when (this) {
    is UiState.Loaded -> data
    is UiState.Restore -> restore
    is UiState.Failed -> (restore as? T) ?: default
    UiState.Loading -> default
}