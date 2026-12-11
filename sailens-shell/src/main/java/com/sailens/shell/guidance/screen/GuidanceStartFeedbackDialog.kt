package com.sailens.shell.guidance.screen

import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.isTraversalGroup
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.traversalIndex
import androidx.compose.ui.window.DialogProperties
import com.sailens.shell.R

@Composable
internal fun GuidanceStartFeedbackDialog(
    onOpenSettings: () -> Unit,
    onDismiss: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        modifier = Modifier.semantics { isTraversalGroup = true },
        properties = DialogProperties(dismissOnClickOutside = false),
        title = {
            Text(
                text = stringResource(R.string.guidance_start_feedback_title),
                modifier = Modifier.semantics { heading() },
            )
        },
        text = {
            Text(
                text = stringResource(R.string.guidance_start_feedback_body),
                modifier = Modifier.verticalScroll(rememberScrollState()),
            )
        },
        confirmButton = {
            Button(onClick = onOpenSettings, modifier = Modifier.semantics { traversalIndex = 1f }) {
                Text(stringResource(R.string.guidance_start_feedback_open_settings))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss, modifier = Modifier.semantics { traversalIndex = 2f }) {
                Text(stringResource(R.string.guidance_start_feedback_close))
            }
        },
        textContentColor = MaterialTheme.colorScheme.onSurface,
    )
}
