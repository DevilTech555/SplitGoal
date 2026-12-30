            modifier = Modifier.fillMaxWidth().padding(top = 4.dp, bottom = 32.dp),
        )

        OutlinedTextField(
            state = state,
            label = { Text("Access token") },
            supportingText = {
                val problem = failure
                Text(
                    text = problem ?: "Issued by the auth service — SplitGoal never signs one in.",
                    color = if (problem != null) MaterialTheme.colorScheme.error else null,
                )
            },
            // Capitalization is off because the value is a JWT and the first character is
            // a base64url letter. A keyboard that offers `S` for `SplitGoal` on a 250-
            // character opaque string is working against the only thing typed here.
            keyboardOptions = KeyboardOptions(
                capitalization = KeyboardCapitalization.None,
                imeAction = ImeAction.Go,
            ),
            isError = failure != null,
            enabled = !busy,