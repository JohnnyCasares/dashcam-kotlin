package dev.dashcam.poc.presentation

import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier

/** [isDestructive]: the decision cannot be undone. */
@Composable
fun ConfirmDialog(
    title: String,
    text: String,
    confirm: String,
    onConfirm: () -> Unit,
    onCancel: () -> Unit,
    isDestructive: Boolean = true,
    cancel: String = Strings.CANCEL,
    /** Left without an answer. */
    onDismiss: () -> Unit = onCancel,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        // Large letters or a low screen leave room for a part of it only.
        text = { Text(text, Modifier.verticalScroll(rememberScrollState())) },
        confirmButton = {
            Button(
                onClick = onConfirm,
                colors = if (isDestructive) {
                    ButtonDefaults.buttonColors(
                        containerColor = DashCamColors.Record,
                        contentColor = DashCamColors.Text,
                    )
                } else {
                    ButtonDefaults.buttonColors()
                },
            ) { Text(confirm) }
        },
        dismissButton = { TextButton(onCancel) { Text(cancel) } },
    )
}
