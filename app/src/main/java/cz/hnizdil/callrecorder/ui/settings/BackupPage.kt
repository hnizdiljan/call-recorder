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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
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
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import cz.hnizdil.callrecorder.BuildConfig
import cz.hnizdil.callrecorder.backup.BackupProcessor
import cz.hnizdil.callrecorder.backup.BackupSettings
import cz.hnizdil.callrecorder.backup.BackupSettingsStore
import cz.hnizdil.callrecorder.backup.DeviceCode
import cz.hnizdil.callrecorder.backup.GoogleDriveAuth
import cz.hnizdil.callrecorder.backup.Missing
import cz.hnizdil.callrecorder.backup.RestoreProcessor
import cz.hnizdil.callrecorder.backup.SignIn
import cz.hnizdil.callrecorder.data.BackupCounts
import cz.hnizdil.callrecorder.data.BackupDao
import cz.hnizdil.callrecorder.i18n.counted
import cz.hnizdil.callrecorder.i18n.tr
import cz.hnizdil.callrecorder.processing.ServiceException
import cz.hnizdil.callrecorder.ui.components.ActionText
import cz.hnizdil.callrecorder.ui.components.AppIcons
import cz.hnizdil.callrecorder.ui.components.ConfirmDialog
import cz.hnizdil.callrecorder.ui.components.EDGE
import cz.hnizdil.callrecorder.ui.components.Explanation
import cz.hnizdil.callrecorder.ui.components.FormPage
import cz.hnizdil.callrecorder.ui.components.Panel
import cz.hnizdil.callrecorder.ui.components.ProblemCard
import cz.hnizdil.callrecorder.ui.components.SettingRow
import cz.hnizdil.callrecorder.ui.components.SwitchRow
import cz.hnizdil.callrecorder.ui.momentLabel
import cz.hnizdil.callrecorder.ui.tasks.rememberToday
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.map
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
    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    val counts: StateFlow<BackupCounts?> = store.settings.map { it.includeText }.distinctUntilChanged()
        .flatMapLatest { backups.observeCounts(it) }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)
    val busy = MutableStateFlow(false)
    val error = MutableStateFlow<String?>(null)
    /** Co by obnova ze zálohy doplnila; čeká na potvrzení. */
    val missing = MutableStateFlow<Missing?>(null)
    val nothingMissing = MutableStateFlow(false)
    /** Účet je nově připojený, ale samo připojení nic neodesílá; zeptá se na to. */
    val offerBackup = MutableStateFlow(false)
    private val consents = Channel<PendingIntent>(Channel.BUFFERED)
    /** Okno Googlu, které má obrazovka otevřít. */
    val consent = consents.receiveAsFlow()

    /** Okno Googlu je otevřené kvůli výběru složky, ne kvůli přihlášení. */
    private var picking = false
    private val switches = Mutex()

    val code = MutableStateFlow<DeviceCode?>(null)
    /** Které připojení právě běží, ať se „Chvilku“ ukáže na správném tlačítku. */
    val connectingMicrosoft = MutableStateFlow(false)
    private var login: kotlinx.coroutines.Job? = null

    fun connectMicrosoft() {
        // Druhé klepnutí během přihlašování nesmí zahodit to první, okno s kódem by pak nešlo zavřít.
        attempt {
            connectingMicrosoft.value = true
            try {
                connected { processor.connectMicrosoft { code.value = it } }
            } finally {
                code.value = null
                connectingMicrosoft.value = false
            }
        }?.let { login = it }
    }

    fun cancelLogin() = login?.cancel()

    fun connect() = attempt {
        if (store.current().oneDrive) return@attempt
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

    fun consentAnswered(data: Intent?) = attempt {
        val result = auth.finish(data)
        if (picking) moveTo(result) else signedIn(result.token)
    }

    private suspend fun signedIn(token: String) = connected { processor.connect(token) }

    /** Po připojení nového účtu nabídne zapnutí zálohy, do telefonu bez hovorů i obnovu. */
    private suspend fun connected(connect: suspend () -> Unit) {
        val new = store.current().account.isEmpty()
        connect()
        code.value = null
        offerBackup.value = new
        if (backups.startTimes().isEmpty()) missing.value = restore.check().takeIf { it.total > 0 }
    }

    /** Prochází se záloha v cloudu; u velké to trvá i desítky sekund. */
    val checking = MutableStateFlow(false)

    fun checkMissing() = attempt {
        checking.value = true
        val found = try { restore.check() } finally { checking.value = false }
        if (found.total > 0) missing.value = found else nothingMissing.value = true
    }

    fun restoreMissing() = attempt {
        val found = missing.value ?: return@attempt
        missing.value = null
        restore.start(found)
    }

    fun stopRestoring() = attempt(exclusive = false) { restore.stop() }

    private suspend fun moveTo(result: SignIn.Granted) =
        processor.chooseFolder(result.token, result.pickedId ?: throw ServiceException.Rejected(tr("Složka se nevybrala, záloha zůstává, kde byla")))

    fun setEnabled(on: Boolean) = attempt(exclusive = false) { processor.setEnabled(on) }
    fun setWifiOnly(on: Boolean) = attempt(exclusive = false) {
        processor.setWifiOnly(on)
        restore.networkChanged()
    }
    fun setIncludeText(on: Boolean) = attempt(exclusive = false) { processor.setIncludeText(on) }
    fun retry() = attempt { processor.retry() }
    fun disconnect() = attempt {
        kotlinx.coroutines.withContext(kotlinx.coroutines.NonCancellable) {
            processor.setEnabled(false)
            restore.stop()
            restore.awaitStopped()
            processor.disconnect()
        }
    }

    /** [exclusive]: přihlášení, kontrola a odpojení se nesmí potkat. Přepínače fungují i během nich, vypnutí nesmí nic zdržet. */
    private fun attempt(exclusive: Boolean = true, block: suspend () -> Unit): kotlinx.coroutines.Job? {
        if (exclusive && busy.value) return null
        return viewModelScope.launch {
            if (exclusive) busy.value = true
            error.value = null
            nothingMissing.value = false
            try {
                // Rychle přepnuté přepínače se provedou v pořadí, jak je uživatel stiskl.
                if (exclusive) block() else switches.withLock { block() }
            } catch (e: CancellationException) {
                throw e
            } catch (e: ServiceException) {
                if (e is ServiceException.SignedOut) store.update { it.copy(needsSignIn = true, problem = e.message) }
                error.value = e.message
            } catch (e: Exception) {
                error.value = tr("Nepodařilo se to ({0})", e.javaClass.simpleName)
            } finally {
                if (exclusive) busy.value = false
            }
        }
    }
}

@Composable
fun BackupPage(viewModel: BackupViewModel, onLeaving: () -> Unit, onBack: () -> Unit) {
    val settings = viewModel.settings.collectAsStateWithLifecycle().value ?: return
    val counts by viewModel.counts.collectAsStateWithLifecycle()
    val busy by viewModel.busy.collectAsStateWithLifecycle()
    val error by viewModel.error.collectAsStateWithLifecycle()
    val missing by viewModel.missing.collectAsStateWithLifecycle()
    val nothingMissing by viewModel.nothingMissing.collectAsStateWithLifecycle()
    val offerBackup by viewModel.offerBackup.collectAsStateWithLifecycle()
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) { viewModel.consentAnswered(it.data) }
    LaunchedEffect(viewModel) { viewModel.consent.collect { launcher.launch(IntentSenderRequest.Builder(it.intentSender).build()) } }

    var disconnecting by remember { mutableStateOf(false) }
    val uri = LocalUriHandler.current
    val code by viewModel.code.collectAsStateWithLifecycle()
    val connectingMicrosoft by viewModel.connectingMicrosoft.collectAsStateWithLifecycle()
    code?.let {
        var noBrowser by remember(it) { mutableStateOf(false) }
        AlertDialog(
            onDismissRequest = { viewModel.cancelLogin() },
            // Klepnutí vedle okna po návratu z prohlížeče by zahodilo už potvrzený kód.
            properties = DialogProperties(dismissOnClickOutside = false),
            title = { Text(tr("Osobní účet Microsoft")) },
            text = { Column(Modifier.verticalScroll(rememberScrollState())) {
                Text(tr("Na {0} zadejte tento kód. Nikomu ho nesdělujte. Po potvrzení se vraťte sem.", it.url))
                if (noBrowser) Text(tr("Prohlížeč nelze otevřít. Zadejte adresu a kód na jiném zařízení."))
                androidx.compose.foundation.text.selection.SelectionContainer {
                    Text(it.code, style = MaterialTheme.typography.headlineMedium)
                }
            } },
            confirmButton = { TextButton({ onLeaving(); noBrowser = runCatching { uri.openUri(it.url) }.isFailure }) { Text(tr("Otevřít Microsoft")) } },
            dismissButton = { TextButton({ viewModel.cancelLogin() }) { Text(tr("Zrušit")) } },
        )
    }
    val connected = settings.account.isNotEmpty()
    FormPage(tr("Záloha"), onBack) {
        if (connected && (settings.enabled || settings.needsSignIn)) Problem(settings, counts?.failed ?: 0, viewModel)
        Panel(selected = connected && settings.enabled) {
            if (connected) Drive(settings, counts, busy, viewModel) else NotConnected(busy, connecting = busy && !connectingMicrosoft, viewModel::connect)
        }
        error?.let { CheckResult(CheckState(false, it), Modifier.padding(horizontal = EDGE, vertical = 8.dp)) }
        if (nothingMissing) CheckResult(CheckState(true, tr("V telefonu je všechno, co je v záloze")), Modifier.padding(horizontal = EDGE, vertical = 8.dp))
        if (connected) {
            settings.restoreProblem?.let { CheckResult(CheckState(false, it), Modifier.padding(horizontal = EDGE, vertical = 8.dp)) }
            Restore(settings, busy, viewModel)
        }
        // Bez ID aplikace u Microsoftu (docs/onedrive.md) by tlačítko jen hlásilo chybu.
        if (!connected && BuildConfig.ONEDRIVE_CLIENT_ID.isEmpty()) ComingSoon("OneDrive", AppIcons.Cloud) else if (!connected) Panel {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(AppIcons.Cloud, null)
                Text("OneDrive", Modifier.padding(start = 12.dp), style = MaterialTheme.typography.titleMedium)
            }
            Quiet(
                tr("Osobní účet Microsoft. Přístup jen do složky aplikace. Po připojení můžete obnovit hovory nebo zapnout zálohu."),
                Modifier.padding(top = 6.dp, bottom = 12.dp),
            )
            Button({ viewModel.connectMicrosoft() }, enabled = !busy) { Text(if (connectingMicrosoft) tr("Chvilku") else tr("Připojit OneDrive")) }
        }
        ComingSoon("iCloud", AppIcons.Apple)
        if (!connected) return@FormPage
        SwitchRow(tr("Jen přes Wi-Fi"), tr("Jen neměřené připojení. Hodina hovoru má asi 22 MB"), settings.wifiOnly, viewModel::setWifiOnly)
        SwitchRow(tr("Přidat přepis, shrnutí a úkoly"), tr("Textový soubor vedle nahrávky. Bez něj se při obnově vrátí jen nahrávky."), settings.includeText, viewModel::setIncludeText)
        Explanation(tr("Pro změnu cíle odpojte účet. Smazání hovoru v telefonu zálohu nesmaže. Aplikace soubory v cloudu nešifruje, otevře je každý, kdo má přístup k vašemu účtu."), Modifier.padding(top = 12.dp))
        TextButton({ disconnecting = true }, Modifier.padding(horizontal = 8.dp), enabled = !busy) { Text(tr("Odpojit účet")) }
    }
    if (disconnecting) ConfirmDialog(
        tr("Odpojit účet?"), tr("Hovory se přestanou zálohovat, soubory v cloudu zůstanou. Po novém připojení účtu zálohu znovu zapněte."), tr("Odpojit"),
        onDismiss = { disconnecting = false },
    ) { viewModel.disconnect() }
    if (offerBackup && missing == null && !busy) ConfirmDialog(
        tr("Zapnout zálohu?"), tr("Na {0} se uloží nové i starší hovory kromě soukromých. Zapnout ji můžete i později přepínačem.", settings.service), tr("Zapnout"),
        onDismiss = { viewModel.offerBackup.value = false }, danger = false,
    ) { viewModel.setEnabled(true) }
    missing?.let { RestoreDialog(it, settings.wifiOnly, onConfirm = { viewModel.restoreMissing() }, onDismiss = { viewModel.missing.value = null }) }
}

@Composable
private fun Restore(settings: BackupSettings, busy: Boolean, viewModel: BackupViewModel) = if (settings.restore == null) {
    val checking by viewModel.checking.collectAsStateWithLifecycle()
    SettingRow(tr("Obnovit hovory ze zálohy"), if (checking) tr("Zjišťuji, co v telefonu chybí…") else tr("Doplní do telefonu, co v něm chybí"), onClick = { if (!busy) viewModel.checkMissing() })
} else {
    SettingRow(
        tr("Obnovuji hovory ze zálohy"), restoreLeftText(settings.restoreLeft) + if (settings.wifiOnly) tr(", stahuje se jen přes Wi-Fi") else "",
        trailing = { ActionText(tr("Zastavit")) { viewModel.stopRestoring() } },
    )
}

fun restoreLeftText(left: Int): String = (if (left in 2..4) tr("Zbývají ") else tr("Zbývá ")) + counted(left, "hovor", "hovory", "hovorů")

@Composable
private fun RestoreDialog(missing: Missing, wifiOnly: Boolean, onConfirm: () -> Unit, onDismiss: () -> Unit) = AlertDialog(
    onDismissRequest = onDismiss,
    title = { Text(tr("Obnovit hovory ze zálohy?")) },
    text = { Text(restoreText(missing) + if (wifiOnly) tr(" Stahuje se jen přes Wi-Fi.") else "", Modifier.verticalScroll(rememberScrollState())) },
    confirmButton = { TextButton(onConfirm) { Text(tr("Obnovit")) } },
    dismissButton = { TextButton(onDismiss) { Text(tr("Zrušit")) } },
)

fun restoreText(missing: Missing): String = listOfNotNull(
    (tr("V záloze {0} navíc {1}. " +
        "Vrátí se i ty, které jste v telefonu smazali.", if (missing.calls in 2..4) tr("jsou") else tr("je"), counted(missing.calls, "hovor", "hovory", "hovorů"))).takeIf { missing.calls > 0 },
    tr("Nahrávka v telefonu chybí u {0}, stáhne se znovu.", if (missing.recordings == 1) tr("1 hovoru") else tr("{0} hovorů", missing.recordings)).takeIf { missing.recordings > 0 },
    tr("Soukromé kontakty v záloze nejsou, v novém telefonu je nejdřív nastavte v Nastavení, Soukromí.").takeIf { missing.calls > 0 },
).joinToString(" ")

@Composable
private fun Problem(settings: BackupSettings, failed: Int, viewModel: BackupViewModel) = when {
    settings.needsSignIn -> ProblemCard(settings.problem.orEmpty(), tr("Přihlásit"), onClick = { if (settings.oneDrive) viewModel.connectMicrosoft() else viewModel.connect() })
    settings.problem != null -> ProblemCard(settings.problem, tr("Zkusit znovu"), onClick = { viewModel.retry() })
    failed > 0 -> ProblemCard(tr("Některé hovory se nezálohovaly"), tr("Zkusit znovu"), onClick = { viewModel.retry() })
    else -> {}
}

@Composable
private fun NotConnected(busy: Boolean, connecting: Boolean, onConnect: () -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Icon(AppIcons.Drive, null)
        Text(tr("Google Disk"), Modifier.padding(start = 12.dp), style = MaterialTheme.typography.titleMedium)
    }
    Quiet(
        tr("Po zapnutí zálohy se nahrávky uloží do složky {0}. Jinou složku můžete vybrat po připojení. " +
            "Aplikace na Disku uvidí jen to, co sama vytvořila nebo co jí vyberete.", BackupProcessor.FOLDER_NAME),
        Modifier.padding(top = 6.dp, bottom = 12.dp),
    )
    Button(onConnect, enabled = !busy) { Text(if (connecting) tr("Chvilku") else tr("Připojit Google Disk")) }
}

@Composable
private fun Drive(settings: BackupSettings, counts: BackupCounts?, busy: Boolean, viewModel: BackupViewModel) {
    Row(
        Modifier.fillMaxWidth().toggleable(settings.enabled, role = Role.Switch, onValueChange = viewModel::setEnabled),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(if (settings.oneDrive) AppIcons.Cloud else AppIcons.Drive, null)
        Column(Modifier.weight(1f).padding(horizontal = 12.dp)) {
            Text(settings.service, style = MaterialTheme.typography.titleMedium)
            Quiet(if (settings.oneDrive) tr("ID disku · {0}", settings.account) else settings.account)
        }
        Switch(settings.enabled, onCheckedChange = null)
    }
    if (!settings.enabled) {
        Quiet(tr("Záloha je vypnutá. Zapnutím odešlete i starší hovory kromě soukromých."), Modifier.padding(top = 8.dp))
        return
    }
    if (settings.oneDrive) Quiet(tr("OneDrive · složka aplikace")) else Row(verticalAlignment = Alignment.CenterVertically) {
        Quiet(tr("Složka ") + listOf(settings.folder, settings.ownFolder.ifEmpty { BackupProcessor.FOLDER_NAME }).filter { it.isNotEmpty() }.joinToString(" / "), Modifier.weight(1f))
        ActionText(if (busy) tr("Chvilku") else tr("Změnit"), Modifier.padding(start = 12.dp), enabled = !busy) { viewModel.chooseFolder() }
    }
    if (counts == null || counts.total == 0) return
    val today = rememberToday()
    Quiet(tr("{0} z {1} hovorů zálohováno", counts.done, counts.total) + settings.lastBackupAt?.let { tr(", naposledy ") + momentLabel(it, today) }.orEmpty())
    if (counts.done < counts.total) {
        LinearProgressIndicator({ counts.done.toFloat() / counts.total }, Modifier.fillMaxWidth().padding(vertical = 8.dp))
        if (counts.done + counts.failed < counts.total) Quiet(tr("Zbytek se odešle s další zálohou") + if (settings.wifiOnly) tr(", jen přes Wi-Fi") else "")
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
        Quiet(tr("Připravujeme"))
    }
}
