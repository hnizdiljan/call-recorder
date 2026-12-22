package cz.hnizdil.callrecorder.ui.components

import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import cz.hnizdil.callrecorder.i18n.tr

/** Potvrzení kroku, který něco smaže, odpojí nebo stojí peníze; [action] opakuje sloveso z nadpisu. [danger] = červené tlačítko. */
@Composable
fun ConfirmDialog(title: String, text: String, action: String, onDismiss: () -> Unit, danger: Boolean = true, onConfirm: () -> Unit) = AlertDialog(
    onDismissRequest = onDismiss,
    title = { Text(title) },
    // S velkým písmem se text do okna nemusí vejít.
    text = { Text(text, Modifier.verticalScroll(rememberScrollState())) },
    confirmButton = {
        TextButton({ onDismiss(); onConfirm() }) { Text(action, color = if (danger) MaterialTheme.colorScheme.error else Color.Unspecified) }
    },
    dismissButton = { TextButton(onDismiss) { Text(tr("Nechat")) } },
)
