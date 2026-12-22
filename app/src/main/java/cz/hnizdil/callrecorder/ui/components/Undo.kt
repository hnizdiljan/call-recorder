package cz.hnizdil.callrecorder.ui.components

import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import cz.hnizdil.callrecorder.i18n.tr
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

/** Krátká zpráva dole s tlačítkem Vrátit; nová nahradí předchozí. */
class Undo(private val scope: CoroutineScope) {
    val host = SnackbarHostState()

    fun show(message: String, onUndo: () -> Unit) {
        scope.launch {
            host.currentSnackbarData?.dismiss()
            if (host.showSnackbar(message, tr("Vrátit"), duration = SnackbarDuration.Short) == SnackbarResult.ActionPerformed) onUndo()
        }
    }
}

@Composable
fun rememberUndo(): Undo {
    val scope = rememberCoroutineScope()
    return remember(scope) { Undo(scope) }
}
