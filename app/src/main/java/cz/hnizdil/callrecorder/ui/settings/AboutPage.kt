package cz.hnizdil.callrecorder.ui.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.unit.dp
import cz.hnizdil.callrecorder.BuildConfig
import cz.hnizdil.callrecorder.ui.components.AppIcons
import cz.hnizdil.callrecorder.ui.components.EDGE
import cz.hnizdil.callrecorder.ui.components.Explanation
import cz.hnizdil.callrecorder.ui.components.FormPage
import cz.hnizdil.callrecorder.ui.components.Panel
import cz.hnizdil.callrecorder.ui.components.SectionTitle
import cz.hnizdil.callrecorder.ui.components.SettingRow
import java.time.format.DateTimeFormatter
import java.util.Locale

private const val SOURCE = "github.com/hnizdiljan/call-recorder"
private val DAY = DateTimeFormatter.ofPattern("d. M. yyyy", Locale.ROOT)

@Composable
fun AboutPage(onBack: () -> Unit) {
    val links = LocalUriHandler.current
    FormPage("O aplikaci", onBack) {
        Panel {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(AppIcons.Phone, null, Modifier.size(28.dp), tint = MaterialTheme.colorScheme.primary)
                Column(Modifier.padding(start = 14.dp)) {
                    Text("Call Recorder", style = MaterialTheme.typography.titleMedium)
                    Text(
                        "Verze ${BuildConfig.VERSION_NAME}\nAutor Jan Hnízdil", style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
        Explanation("Nahraje hovor a připraví z něj přepis, shrnutí a úkoly. Nahrávky jsou ve vašem telefonu a posílají se jen službám, které sami připojíte.")
        SectionTitle("Co je nového", strong = true)
        RELEASES.forEach { ReleaseNews(it) }
        SectionTitle("Další informace", strong = true)
        // Bez prohlížeče odkaz nejde otevřít.
        fun open(address: String): () -> Unit = { runCatching { links.openUri("https://$address") } }
        SettingRow("Nejnovější verze", "Ke stažení na GitHubu", onClick = open("$SOURCE/releases/latest"))
        SettingRow("Zdrojový kód", SOURCE, onClick = open(SOURCE))
        SettingRow("Ikony", "Tabler Icons, © Paweł Kuna, licence MIT")
    }
}

@Composable
private fun ReleaseNews(release: Release) {
    SectionTitle("Verze ${release.version}, ${DAY.format(release.date)}")
    Column(Modifier.padding(horizontal = EDGE), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        release.news.forEach { text ->
            Row {
                Text("•", Modifier.padding(end = 10.dp).clearAndSetSemantics {}, style = MaterialTheme.typography.bodyMedium)
                Text(text, style = MaterialTheme.typography.bodyMedium)
            }
        }
    }
}
