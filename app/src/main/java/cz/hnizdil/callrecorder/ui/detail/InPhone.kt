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
import cz.hnizdil.callrecorder.i18n.tr
import cz.hnizdil.callrecorder.local.LocalRun
import cz.hnizdil.callrecorder.local.gigabytes
import cz.hnizdil.callrecorder.ui.components.EDGE

/** Co přepis v telefonu dělá a kolik na to potřebuje paměti. */
fun memoryLines(run: LocalRun): List<String> = if (run.running) {
    listOf(
        listOfNotNull(run.side, if (run.chunk == 0) tr("načítá se model") else tr("úsek {0} z {1}", run.chunk, run.chunks))
            .joinToString(", ").replaceFirstChar(Char::uppercase),
        tr("Volná paměť {0}, nejméně {1}", gigabytes(run.free), gigabytes(run.lowestFree)),
        tr("Přepis zabírá {0}, nejvíc {1}", gigabytes(run.used), gigabytes(run.mostUsed)),
    )
} else {
    listOf(tr("Přepis v telefonu zabral nejvíc {0} paměti, volné zbylo nejméně {1}.", gigabytes(run.mostUsed), gigabytes(run.lowestFree)))
}

/** Průběh přepisu v telefonu; po dokončení jsou údaje v okně „O nahrávce“. */
fun LazyListScope.inPhone(run: LocalRun?) {
    if (run?.running != true) return
    item(key = "in-phone") {
        Column(Modifier.padding(horizontal = EDGE, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            memoryLines(run).forEach {
                Text(it, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}
