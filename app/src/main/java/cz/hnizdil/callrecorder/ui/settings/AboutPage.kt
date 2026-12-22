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
import cz.hnizdil.callrecorder.i18n.dateFormat
import cz.hnizdil.callrecorder.i18n.tr
import cz.hnizdil.callrecorder.ui.components.AppIcons
import cz.hnizdil.callrecorder.ui.components.EDGE
import cz.hnizdil.callrecorder.ui.components.Explanation
import cz.hnizdil.callrecorder.ui.components.FormPage
import cz.hnizdil.callrecorder.ui.components.Panel
import cz.hnizdil.callrecorder.ui.components.SectionTitle
import cz.hnizdil.callrecorder.ui.components.SettingRow

private const val SOURCE = "github.com/hnizdiljan/call-recorder"
private val DAY get() = dateFormat("d. M. yyyy")

@Composable
fun AboutPage(onBack: () -> Unit) {
    val links = LocalUriHandler.current
    FormPage(tr("O aplikaci"), onBack) {
        Panel {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(AppIcons.Phone, null, Modifier.size(28.dp), tint = MaterialTheme.colorScheme.primary)
                Column(Modifier.padding(start = 14.dp)) {
                    Text("Call Recorder", style = MaterialTheme.typography.titleMedium)
                    Text(
                        tr("Verze {0}\nAutor Jan Hnízdil", BuildConfig.VERSION_NAME), style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
        Explanation(tr("Nahraje hovor a připraví z něj přepis, shrnutí a úkoly. Nahrávky jsou ve vašem telefonu a posílají se jen službám, které sami připojíte."))
        SectionTitle(tr("Co je nového"), strong = true)
        RELEASES.forEach { ReleaseNews(it) }
        SectionTitle(tr("Další informace"), strong = true)
        // Bez prohlížeče odkaz nejde otevřít.
        fun open(address: String): () -> Unit = { runCatching { links.openUri("https://$address") } }
        SettingRow(tr("Nejnovější verze"), tr("Ke stažení na GitHubu"), onClick = open("$SOURCE/releases/latest"))
        SettingRow(tr("Zdrojový kód"), SOURCE, onClick = open(SOURCE))
        SettingRow(tr("Ikony"), tr("Tabler Icons, © Paweł Kuna, licence MIT"))
    }
}

@Composable
private fun ReleaseNews(release: Release) {
    SectionTitle(tr("Verze {0}, {1}", release.version, DAY.format(release.date)))
    Column(Modifier.padding(horizontal = EDGE), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        release.news.forEach { text ->
            Row {
                Text("•", Modifier.padding(end = 10.dp).clearAndSetSemantics {}, style = MaterialTheme.typography.bodyMedium)
                Text(tr(text), style = MaterialTheme.typography.bodyMedium)
            }
        }
    }
}
