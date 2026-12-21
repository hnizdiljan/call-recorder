package cz.hnizdil.callrecorder.ui.detail

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import cz.hnizdil.callrecorder.local.LocalRun
import cz.hnizdil.callrecorder.local.gigabytes
import cz.hnizdil.callrecorder.ui.components.EDGE

/** Co přepis v telefonu dělá a kolik na to potřebuje paměti. */
fun memoryLines(run: LocalRun): List<String> = if (run.running) {
    listOf(
        listOfNotNull(run.side, if (run.chunk == 0) "načítá se model" else "úsek ${run.chunk} z ${run.chunks}")
            .joinToString(", ").replaceFirstChar(Char::uppercase),
        "Volná paměť ${gigabytes(run.free)}, nejméně ${gigabytes(run.lowestFree)}",
        "Přepis zabírá ${gigabytes(run.used)}, nejvíc ${gigabytes(run.mostUsed)}",
    )
} else {
    listOf("Přepis v telefonu zabral nejvíc ${gigabytes(run.mostUsed)} paměti, volné zbylo nejméně ${gigabytes(run.lowestFree)}.")
}

/** Pokusný přepis v telefonu; [onTranscribe] null = teď nejde spustit, ukáže se jen paměť. */
fun LazyListScope.inPhone(run: LocalRun?, modelReady: Boolean, onTranscribe: (() -> Unit)?, onModels: () -> Unit) {
    if (run == null && onTranscribe == null) return
    item(key = "in-phone") {
        Column(Modifier.padding(horizontal = EDGE, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            run?.let(::memoryLines)?.forEach {
                Text(it, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            onTranscribe?.let { transcribe ->
                if (modelReady) OutlinedButton(transcribe) { Text("Přepsat v telefonu (pokus)") }
                else OutlinedButton(onModels) { Text("Stáhnout model pro přepis v telefonu (pokus)") }
            }
        }
    }
}
