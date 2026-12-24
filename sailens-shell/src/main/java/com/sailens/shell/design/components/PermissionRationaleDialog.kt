package com.sailens.shell.design.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import com.sailens.shell.design.theme.SailensDimens

/**
 * Rationale dialog shown before re-requesting a permission. Button labels are passed in so the
 * hosting module owns localization (this module has no string resources of its own).
 */
@Composable
fun PermissionRationaleDialog(
    rationaleState: RationaleState,
    confirmLabel: String,
    dismissLabel: String,
) {
    AlertDialog(
        onDismissRequest = { rationaleState.onRationaleReply(false) },
        text = {
            Column(
                Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(SailensDimens.spaceLg),
            ) {
                Text(
                    rationaleState.title,
                    Modifier.semantics { heading() },
                    style = MaterialTheme.typography.headlineSmall,
                )
                Text(rationaleState.rationale)
            }
        },
        confirmButton = {
            Button(onClick = { rationaleState.onRationaleReply(true) }) {
                Text(confirmLabel)
            }
        },
        dismissButton = {
            TextButton(onClick = { rationaleState.onRationaleReply(false) }) {
                Text(dismissLabel)
            }
        },
    )
}

data class RationaleState(
    val title: String,
    val rationale: String,
    val onRationaleReply: (proceed: Boolean) -> Unit,
)
