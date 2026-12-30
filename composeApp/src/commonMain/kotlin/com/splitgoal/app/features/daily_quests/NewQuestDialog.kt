 * The draft is the ViewModel's and not a `remember`ed one. [NewQuestDraft.basePoints] and
 * [NewQuestDraft.taskType] are read back by `submitTemplate`, so keeping them in composition
 * would mean the dialog is the only copy and a rotation would lose a half-built quest.
 */
@Composable
fun NewQuestDialog(viewModel: DailyQuestsViewModel) {
    val draft by viewModel.composer.collectAsStateWithLifecycle()
    val scheme = MaterialTheme.colorScheme

    // `rememberTextFieldState` takes its initial text positionally and has no default — the
    // no-argument form is a synthetic that Kotlin cannot see. The draft's title is the value.
    val title = rememberTextFieldState(draft.title)

    // Field to model, one way. The model is the owner, so nothing reads back out of it: the
    // dialog is created with the draft's title and then only ever writes.
    LaunchedEffect(Unit) {
        snapshotFlow { title.text.toString() }.collect { viewModel.onTitleChange(it) }
    }

    AlertDialog(
        onDismissRequest = viewModel::closeComposer,
    ) {
        Column {
            Text(
                text = "New quest",
                style = MaterialTheme.typography.headlineSmall,
                color = scheme.onSurface,
            )