package cz.hnizdil.callrecorder.ui.settings

import android.app.PendingIntent
import android.content.Intent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import cz.hnizdil.callrecorder.backup.BackupProcessor
import cz.hnizdil.callrecorder.backup.BackupSettings
import cz.hnizdil.callrecorder.backup.BackupSettingsStore
import cz.hnizdil.callrecorder.backup.GoogleDriveAuth
import cz.hnizdil.callrecorder.backup.Missing
import cz.hnizdil.callrecorder.backup.RestoreProcessor
import cz.hnizdil.callrecorder.backup.SignIn
import cz.hnizdil.callrecorder.data.BackupCounts
import cz.hnizdil.callrecorder.data.BackupDao
import cz.hnizdil.callrecorder.processing.ServiceException
import cz.hnizdil.callrecorder.ui.components.ActionText
import cz.hnizdil.callrecorder.ui.components.AppIcons
import cz.hnizdil.callrecorder.ui.components.EDGE
import cz.hnizdil.callrecorder.ui.components.Explanation
import cz.hnizdil.callrecorder.ui.components.FormPage
import cz.hnizdil.callrecorder.ui.components.Panel
import cz.hnizdil.callrecorder.ui.components.ProblemCard
import cz.hnizdil.callrecorder.ui.components.SettingRow
import cz.hnizdil.callrecorder.ui.components.SwitchRow
import cz.hnizdil.callrecorder.ui.counted
import cz.hnizdil.callrecorder.ui.momentLabel
import cz.hnizdil.callrecorder.ui.tasks.rememberToday
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** Přihlášení k Disku a volby zálohy. Přežije otočení displeje i okno se souhlasem. */
class BackupViewModel(
    private val store: BackupSettingsStore, private val backups: BackupDao, private val processor: BackupProcessor,
    private val restore: RestoreProcessor, private val auth: GoogleDriveAuth,
) : ViewModel() {
    val settings: StateFlow<BackupSettings?> = store.settings.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)
    val counts: StateFlow<BackupCounts?> = backups.observeCounts().stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)
    val busy = MutableStateFlow(false)
    val error = MutableStateFlow<String?>(null)
    /** Co by obnova z Disku doplnila; čeká na potvrzení. */
    val missing = MutableStateFlow<Missing?>(null)
    val nothingMissing = MutableStateFlow(false)
    private val consents = Channel<PendingIntent>(Channel.BUFFERED)
    /** Okno Googlu, které má obrazovka otevřít. */
    val consent = consents.receiveAsFlow()

    /** Okno Googlu je otevřené kvůli výběru složky, ne kvůli přihlášení. */
    private var picking = false
    private val actionLock = Mutex()

    fun connect() = attempt {
        picking = false
        when (val result = auth.signIn(store.current().account)) {
            is SignIn.Granted -> signedIn(result.token)
            is SignIn.NeedsConsent -> consents.send(result.intent)
        }
    }

    fun chooseFolder() = attempt {
        picking = true
        when (val result = auth.pickFolder(store.current().account)) {
            is SignIn.Granted -> moveTo(result)
            is SignIn.NeedsConsent -> consents.send(result.intent)
        }
    }

    fun consentAnswered(data: Intent?) = attempt(exclusive = false) {
        val result = auth.finish(data)
        if (picking) moveTo(result) else signedIn(result.token)
    }

    /** Do telefonu bez hovorů nabídne rovnou obnovu. */
    private suspend fun signedIn(token: String) {
        processor.connect(token)
        if (backups.startTimes().isEmpty()) missing.value = restore.check().takeIf { it.total > 0 }
    }

    fun checkMissing() = attempt {
        val found = restore.check()
        if (found.total > 0) missing.value = found else nothingMissing.value = true
    }

    fun restoreMissing() = attempt {
        val found = missing.value ?: return@attempt
        missing.value = null
        restore.start(found)
    }

    fun stopRestoring() = attempt(exclusive = false) { restore.stop() }

    private suspend fun moveTo(result: SignIn.Granted) =
        processor.chooseFolder(result.token, result.pickedId ?: throw ServiceException.Rejected("Složka se nevybrala, záloha zůstává, kde byla"))

    fun setEnabled(on: Boolean) = attempt(exclusive = false) { processor.setEnabled(on) }
    fun setWifiOnly(on: Boolean) = attempt(exclusive = false) {
        processor.setWifiOnly(on)
        restore.networkChanged()
    }
    fun setIncludeText(on: Boolean) = attempt(exclusive = false) { processor.setIncludeText(on) }
    fun retry() = attempt(exclusive = false) { processor.retry() }
    fun disconnect() = attempt { processor.disconnect() }

    /** [exclusive] = dvojí klepnutí během rozdělané akce se zahodí; přepínače a návrat ze souhlasu počkají ve frontě. */
    private val pendingActions = java.util.concurrent.atomic.AtomicInteger(0)

    private fun attempt(exclusive: Boolean = true, block: suspend () -> Unit) {
        viewModelScope.launch {
            if (exclusive) {
                if (!actionLock.tryLock()) return@launch
                pendingActions.incrementAndGet()
                busy.value = true
                try {
                    runAction(block)
                } finally {
                    if (pendingActions.decrementAndGet() == 0) busy.value = false
                    actionLock.unlock()
                }
            } else {
                pendingActions.incrementAndGet()
                busy.value = true
                try {
                    actionLock.withLock { runAction(block) }
                } finally {
                    if (pendingActions.decrementAndGet() == 0) busy.value = false
                }
            }
        }
    }

    private suspend fun runAction(block: suspend () -> Unit) {
        error.value = null
        nothingMissing.value = false
        try {
            block()
        } catch (e: CancellationException) {
            throw e
        } catch (e: ServiceException) {
            error.value = e.message
        } catch (e: Exception) {
            error.value = "Nepodařilo se to (${e.javaClass.simpleName})"
        }
    }
}

@Composable
fun BackupPage(viewModel: BackupViewModel, onBack: () -> Unit) {
    val settings = viewModel.settings.collectAsStateWithLifecycle().value ?: return
    val counts by viewModel.counts.collectAsStateWithLifecycle()
    val busy by viewModel.busy.collectAsStateWithLifecycle()
    val error by viewModel.error.collectAsStateWithLifecycle()
    val missing by viewModel.missing.collectAsStateWithLifecycle()
    val nothingMissing by viewModel.nothingMissing.collectAsStateWithLifecycle()
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) { viewModel.consentAnswered(it.data) }
    LaunchedEffect(viewModel) { viewModel.consent.collect { launcher.launch(IntentSenderRequest.Builder(it.intentSender).build()) } }

    val connected = settings.account.isNotEmpty()
    FormPage("Záloha", onBack) {
        if (connected && settings.enabled) Problem(settings, counts?.failed ?: 0, busy, viewModel)
        Panel(selected = connected && settings.enabled) {
            if (connected) Drive(settings, counts, busy, viewModel) else NotConnected(busy, viewModel::connect)
        }
        error?.let { CheckResult(CheckState(false, it), Modifier.padding(horizontal = EDGE, vertical = 8.dp)) }
        if (nothingMissing) CheckResult(CheckState(true, "V telefonu je všechno, co je na Disku"), Modifier.padding(horizontal = EDGE, vertical = 8.dp))
        if (connected && (settings.enabled || settings.restore != null)) {
            settings.restoreProblem?.let { CheckResult(CheckState(false, it), Modifier.padding(horizontal = EDGE, vertical = 8.dp)) }
            Restore(settings, busy, viewModel)
        }
        ComingSoon("OneDrive", AppIcons.Cloud)
        ComingSoon("iCloud", AppIcons.Apple)
        if (!connected) return@FormPage
        if (settings.enabled) {
            SwitchRow("Jen přes Wi-Fi", "Hodina hovoru má asi 22 MB", settings.wifiOnly, viewModel::setWifiOnly)
            SwitchRow("Přidat přepis a shrnutí", "Textový soubor vedle nahrávky. Bez něj se při obnově vrátí jen nahrávky.", settings.includeText, viewModel::setIncludeText)
        }
        Explanation("Smazání hovoru v telefonu zálohu nesmaže. Soubory na Disku nejsou šifrované, otevře je každý, kdo má přístup k vašemu účtu.", Modifier.padding(top = 12.dp))
        TextButton({ viewModel.disconnect() }, Modifier.padding(horizontal = 8.dp), enabled = !busy) { Text("Odpojit účet") }
    }
    missing?.let { RestoreDialog(it, settings.wifiOnly, onConfirm = { viewModel.restoreMissing() }, onDismiss = { viewModel.missing.value = null }) }
}

@Composable
private fun Restore(settings: BackupSettings, busy: Boolean, viewModel: BackupViewModel) = if (settings.restore == null) {
    SettingRow("Obnovit hovory z Disku", "Doplní do telefonu, co v něm chybí", onClick = { if (!busy) viewModel.checkMissing() })
} else {
    SettingRow(
        "Obnovuji hovory z Disku", "Zbývá ${settings.restoreLeft}" + if (settings.wifiOnly) ", stahuje se jen přes Wi-Fi" else "",
        trailing = { ActionText("Zastavit") { viewModel.stopRestoring() } },
    )
}

@Composable
private fun RestoreDialog(missing: Missing, wifiOnly: Boolean, onConfirm: () -> Unit, onDismiss: () -> Unit) = AlertDialog(
    onDismissRequest = onDismiss,
    title = { Text("Obnovit hovory z Disku?") },
    text = { Text(restoreText(missing) + if (wifiOnly) " Stahuje se jen přes Wi-Fi." else "") },
    confirmButton = { TextButton(onConfirm) { Text("Obnovit") } },
    dismissButton = { TextButton(onDismiss) { Text("Zrušit") } },
)

fun restoreText(missing: Missing): String = listOfNotNull(
    ("Na Disku ${if (missing.calls in 2..4) "jsou" else "je"} navíc ${counted(missing.calls, "hovor", "hovory", "hovorů")}. " +
        "Vrátí se i ty, které jste v telefonu smazali.").takeIf { missing.calls > 0 },
    "Nahrávka v telefonu chybí u ${if (missing.recordings == 1) "1 hovoru" else "${missing.recordings} hovorů"}, stáhne se znovu.".takeIf { missing.recordings > 0 },
    "Soukromé kontakty v záloze nejsou, v novém telefonu je nejdřív nastavte v Nastavení, Soukromí.".takeIf { missing.calls > 0 },
).joinToString(" ")

@Composable
private fun Problem(settings: BackupSettings, failed: Int, busy: Boolean, viewModel: BackupViewModel) = when {
    settings.needsSignIn -> ProblemCard(settings.problem.orEmpty(), "Přihlásit", onClick = { if (!busy) viewModel.connect() })
    settings.problem != null -> ProblemCard(settings.problem, "Zkusit znovu", onClick = { viewModel.retry() })
    failed > 0 -> ProblemCard("Některé hovory se nezálohovaly", "Zkusit znovu", onClick = { viewModel.retry() })
    else -> {}
}

@Composable
private fun NotConnected(busy: Boolean, onConnect: () -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Icon(AppIcons.Drive, null)
        Text("Google Disk", Modifier.padding(start = 12.dp), style = MaterialTheme.typography.titleMedium)
    }
    Quiet(
        "Nahrávky se po hovoru samy uloží do složky ${BackupProcessor.FOLDER_NAME}. Jinou složku můžete vybrat po připojení. " +
            "Aplikace na Disku uvidí jen to, co sama vytvořila nebo co jí vyberete.",
        Modifier.padding(top = 6.dp, bottom = 12.dp),
    )
    Button(onConnect, enabled = !busy) { Text(if (busy) "Připojuji" else "Připojit") }
}

@Composable
private fun Drive(settings: BackupSettings, counts: BackupCounts?, busy: Boolean, viewModel: BackupViewModel) {
    Row(
        Modifier.fillMaxWidth().toggleable(settings.enabled, role = Role.Switch, onValueChange = viewModel::setEnabled),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(AppIcons.Drive, null)
        Column(Modifier.weight(1f).padding(horizontal = 12.dp)) {
            Text("Google Disk", style = MaterialTheme.typography.titleMedium)
            Quiet(settings.account)
        }
        Switch(settings.enabled, onCheckedChange = null)
    }
    if (!settings.enabled) {
        Quiet("Záloha je vypnutá. Co už na Disku je, tam zůstává.", Modifier.padding(top = 8.dp))
        return
    }
    Row(verticalAlignment = Alignment.CenterVertically) {
        Quiet("Složka " + listOf(settings.folder, BackupProcessor.FOLDER_NAME).filter { it.isNotEmpty() }.joinToString(" / "), Modifier.weight(1f))
        ActionText(if (busy) "Chvilku" else "Změnit", Modifier.padding(start = 12.dp), enabled = !busy) { viewModel.chooseFolder() }
    }
    if (counts == null || counts.total == 0) return
    val today = rememberToday()
    Quiet("${counts.done} z ${counts.total} hovorů zálohováno" + settings.lastBackupAt?.let { ", naposledy " + momentLabel(it, today) }.orEmpty())
    if (counts.done < counts.total) {
        LinearProgressIndicator({ counts.done.toFloat() / counts.total }, Modifier.fillMaxWidth().padding(vertical = 8.dp))
        if (counts.done + counts.failed < counts.total) Quiet("Zbytek se odešle s další zálohou" + if (settings.wifiOnly) ", jen přes Wi-Fi" else "")
    }
}

@Composable
private fun Quiet(text: String, modifier: Modifier = Modifier) =
    Text(text, modifier, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)

@Composable
private fun ComingSoon(name: String, icon: ImageVector) = Panel {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Icon(icon, null)
        Text(name, Modifier.weight(1f).padding(horizontal = 12.dp), style = MaterialTheme.typography.titleMedium)
        Quiet("Coming soon")
    }
}
