            if (nudgable) {
                TextButton(onClick = { onNudge(task) }) {
                    Text(
                        text = "Nudge",
                        style = MaterialTheme.typography.labelMedium,
                        color = scheme.primary,
                    )
                }
            }

            CheckMark(
                status = task.status,
                // A duo task only lights up for both, so the mark that belongs to *me* is
                // the smaller, outlined one until the pair is complete.
                mine = mine,
                size = 22.dp,
            )
        }
    }
}