package cz.hnizdil.callrecorder

import android.content.Intent
import android.os.Bundle
import android.view.View
import android.view.ViewTreeObserver
import android.view.WindowManager
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.core.splashscreen.SplashScreen.Companion.installSplashScreen
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.NavHostController
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import cz.hnizdil.callrecorder.i18n.Texts
import cz.hnizdil.callrecorder.i18n.mark
import cz.hnizdil.callrecorder.i18n.tr
import cz.hnizdil.callrecorder.processing.checkConnection
import cz.hnizdil.callrecorder.processing.checkTranscriber
import cz.hnizdil.callrecorder.recording.DirectCallService
import cz.hnizdil.callrecorder.recording.contactChanges
import cz.hnizdil.callrecorder.settings.AppSettings
import cz.hnizdil.callrecorder.ui.AppTheme
import cz.hnizdil.callrecorder.ui.LockScreen
import cz.hnizdil.callrecorder.ui.LockUnknown
import cz.hnizdil.callrecorder.ui.ask.AskScreen
import cz.hnizdil.callrecorder.ui.ask.AskViewModel
import cz.hnizdil.callrecorder.ui.calls.CallListScreen
import cz.hnizdil.callrecorder.ui.calls.CallListViewModel
import cz.hnizdil.callrecorder.ui.components.AppIcons
import cz.hnizdil.callrecorder.ui.confirmOwner
import cz.hnizdil.callrecorder.ui.detail.CallDetailScreen
import cz.hnizdil.callrecorder.ui.detail.CallDetailViewModel
import cz.hnizdil.callrecorder.ui.hasScreenLock
import cz.hnizdil.callrecorder.ui.person.PersonScreen
import cz.hnizdil.callrecorder.ui.person.PersonViewModel
import cz.hnizdil.callrecorder.ui.settings.AboutPage
import cz.hnizdil.callrecorder.ui.settings.AzurePage
import cz.hnizdil.callrecorder.ui.settings.BackupPage
import cz.hnizdil.callrecorder.ui.settings.BackupViewModel
import cz.hnizdil.callrecorder.ui.settings.DirectPage
import cz.hnizdil.callrecorder.ui.settings.GeminiPage
import cz.hnizdil.callrecorder.ui.settings.LanguagePage
import cz.hnizdil.callrecorder.ui.settings.ModelsPage
import cz.hnizdil.callrecorder.ui.settings.NoticesPage
import cz.hnizdil.callrecorder.ui.settings.OpenAiPage
import cz.hnizdil.callrecorder.ui.settings.PrivacyPage
import cz.hnizdil.callrecorder.ui.settings.ProcessingPage
import cz.hnizdil.callrecorder.ui.settings.ProfilePage
import cz.hnizdil.callrecorder.ui.settings.RecordingPage
import cz.hnizdil.callrecorder.ui.settings.SettingsPage
import cz.hnizdil.callrecorder.ui.settings.SettingsScreen
import cz.hnizdil.callrecorder.ui.setup.SetupScreen
import cz.hnizdil.callrecorder.ui.tasks.TasksScreen
import cz.hnizdil.callrecorder.ui.tasks.TasksViewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/** Je aplikace zamčená? Dokud se to neví, nesmí se ukázat žádný obsah. */
private sealed interface LockState {
    data object Loading : LockState
    data class Known(val settings: AppSettings) : LockState
    data object Failed : LockState
}

class MainActivity : ComponentActivity() {
    /** Obrazovka, kterou má otevřít klepnutí na upozornění. */
    private val pendingRoute = mutableStateOf<String?>(null)
    private val lockState = mutableStateOf<LockState>(LockState.Loading)
    private var lockLoading: Job? = null
    private var lockEnabled = false
    private var secureScreens = 0
    private lateinit var shownLanguage: String

    private fun updateSecureFlag() {
        if (lockEnabled || secureScreens > 0) window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        else window.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)
    }

    private fun setScreenSecure(secure: Boolean) {
        secureScreens = (secureScreens + if (secure) 1 else -1).coerceAtLeast(0)
        updateSecureFlag()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        val splash = installSplashScreen()
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        Texts.load(this)
        // Rozepsané obrazovky drží texty v předchozím jazyku.
        savedInstanceState?.getString(STATE_LANGUAGE)?.let { if (it != Texts.language.tag) viewModelStore.clear() }
        shownLanguage = Texts.language.tag
        // Aplikace nemá žádné přihlašování; správce hesel by jen nabízel uložení klíčů ke službám.
        window.decorView.importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS
        val container = (application as CallRecorderApp).container
        loadLock(container)
        lifecycleScope.launch {
            // Nově uložený kontakt se do databáze kontaktů zapíše až po návratu do aplikace, proto se změny sledují.
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                contactChanges(this@MainActivity).collect {
                    withContext(Dispatchers.IO) { runCatching { container.contactSuggestions.refreshNames() } }
                    // Synchronizace kontaktů hlásí změn hodně za sebou.
                    delay(CONTACTS_PAUSE_MS)
                }
            }
        }
        // Úvodní obrazovka počká na stav zámku, jinak by místo ní problikla prázdná plocha.
        splash.setKeepOnScreenCondition { lockState.value is LockState.Loading }
        if (savedInstanceState == null) {
            // Po otočení displeje zůstává otevřená stejná obrazovka, hovor z upozornění se znovu neotvírá.
            pendingRoute.value = intent.route()
            afterFirstDraw { container.appScope.launch(Dispatchers.IO) { container.recoverProcessing() } }
        }
        // Zamčená aplikace cíl z upozornění ještě neotevřela.
        savedInstanceState?.getString(STATE_ROUTE)?.let { pendingRoute.value = it }
        setContent {
            AppTheme { Locked(container, lockState, onRetry = { loadLock(container) }) { App(container, pendingRoute, ::setScreenSecure) } }
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putString(STATE_ROUTE, pendingRoute.value)
        outState.putString(STATE_LANGUAGE, shownLanguage)
    }

    private fun loadLock(container: AppContainer) {
        lockLoading?.cancel()
        lockState.value = LockState.Loading
        lockLoading = lifecycleScope.launch {
            val settings = try {
                withTimeoutOrNull(LOCK_TIMEOUT_MS) { container.appSettings.current() }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                null
            }
            lockState.value = settings?.let(LockState::Known) ?: LockState.Failed
            if (settings == null) return@launch
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                // Při chybě čtení platí poslední známý stav, sama se aplikace neodemkne.
                container.appSettings.settings.catch { }.collect { lockState.value = LockState.Known(it) }
            }
        }
    }

    /** Práce na pozadí nemá zdržovat první vykreslení. */
    private fun afterFirstDraw(block: () -> Unit) {
        val decor = window.decorView
        decor.viewTreeObserver.addOnDrawListener(
            object : ViewTreeObserver.OnDrawListener {
                private var drawn = false

                override fun onDraw() {
                    if (drawn) return
                    drawn = true
                    // Odebrat se posluchač smí až po dokončení kreslení.
                    decor.post {
                        if (decor.viewTreeObserver.isAlive) decor.viewTreeObserver.removeOnDrawListener(this)
                        block()
                    }
                }
            },
        )
    }

    override fun onStart() {
        super.onStart()
        (application as CallRecorderApp).container.lock.returned()
    }

    override fun onStop() {
        super.onStop()
        // Otočení displeje není odchod.
        if (!isChangingConfigurations) (application as CallRecorderApp).container.lock.left()
    }

    /** Se zapnutým zámkem ukáže obsah až po ověření; rozdělaná obrazovka zůstane, jak byla. */
    @Composable
    private fun Locked(container: AppContainer, state: State<LockState>, onRetry: () -> Unit, content: @Composable () -> Unit) {
        val screens = rememberSaveableStateHolder()
        val settings = when (val lock = state.value) {
            LockState.Loading -> return
            LockState.Failed -> return LockUnknown(onRetry)
            is LockState.Known -> lock.settings
        }
        // V přehledu spuštěných aplikací ani na snímku obrazovky by jinak zůstal přepis.
        LaunchedEffect(settings.locked) {
            setRecentsScreenshotEnabled(!settings.locked)
            lockEnabled = settings.locked
            updateSecureFlag()
        }
        if (settings.locked && !container.lock.unlocked) {
            LockScreen {
                // Bez zámku telefonu není čím uživatele ověřit; zrušit ho smí jen ten, kdo ho zná.
                if (hasScreenLock) confirmOwner(tr("Odemknout Call Recorder"), container.lock::unlock) else container.lock.unlock()
            }
        } else {
            screens.SaveableStateProvider("app") { content() }
        }
    }

    override fun onResume() {
        super.onResume()
        // Z popředí Android spuštění služby dovolí vždy; z pozadí jen s baterií bez omezení.
        DirectCallService.recheck(application as CallRecorderApp)
        // Přenos připojení z počítače (infra/pair-phone.ps1) jde jen do ladicí verze.
        if (!BuildConfig.DEBUG) return
        val container = (application as CallRecorderApp).container
        lifecycleScope.launch {
            val imported = withContext(Dispatchers.IO) { container.importAzureSettings() } ?: return@launch
            val message = if (imported) tr("Připojení k Azure je uložené") else tr("Připojení k Azure se nepodařilo převzít")
            Toast.makeText(this@MainActivity, message, Toast.LENGTH_LONG).show()
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        intent.route()?.let { pendingRoute.value = it }
    }

    private fun Intent.route(): String? =
        SettingsPage.entries.firstOrNull { it.name == getStringExtra(EXTRA_PAGE) }?.route
            ?: TopLevel.TASKS.route.takeIf { getBooleanExtra(EXTRA_TASKS, false) }
            ?: getLongExtra(EXTRA_CALL_ID, -1).takeIf { it >= 0 }?.let { "call/$it" }

    companion object {
        const val EXTRA_CALL_ID = "callId"
        private const val CONTACTS_PAUSE_MS = 1_000L
        /** Jméno stránky nastavení ([SettingsPage]). */
        const val EXTRA_PAGE = "page"
        /** Otevřít úkoly. */
        const val EXTRA_TASKS = "tasks"
        private const val STATE_ROUTE = "route"
        private const val STATE_LANGUAGE = "language"
        private const val LOCK_TIMEOUT_MS = 3_000L
    }
}

private enum class TopLevel(val route: String, private val czech: String, val icon: ImageVector) {
    CALLS("calls", mark("Hovory"), AppIcons.Wave),
    TASKS("tasks", mark("Úkoly"), AppIcons.Tasks),
    SETTINGS("settings", mark("Nastavení"), AppIcons.Settings);

    val label: String get() = tr(czech)
}

@Composable
private fun App(container: AppContainer, pendingRoute: MutableState<String?>, onSecure: (Boolean) -> Unit) {
    val nav = rememberNavController()
    val pending by pendingRoute
    LaunchedEffect(pending) {
        val target = pending ?: return@LaunchedEffect
        if (TopLevel.entries.any { it.route == target }) nav.goTop(target) else nav.navigate(target) { launchSingleTop = true }
        pendingRoute.value = null
    }
    // Když se jen nahrává, úkoly nevznikají; dřívější zůstanou po ruce.
    val showTasks by remember {
        combine(container.azureStore.settings, container.database.summaryDao().observeHasOpenTasks()) { settings, open -> settings.transcribes || open }
    }.collectAsStateWithLifecycle(true)
    val route = nav.currentBackStackEntryAsState().value?.destination?.route
    // Druhé klepnutí během přechodu by obrazovku otevřelo dvakrát nebo zavřelo i tu pod ní.
    fun settled() = nav.currentBackStackEntry?.lifecycle?.currentState == Lifecycle.State.RESUMED
    fun go(target: String) { if (settled()) nav.navigate(target) { launchSingleTop = true } }
    fun open(page: SettingsPage) = go(page.route)
    fun back() { if (settled()) nav.popBackStack() }
    Scaffold(
        // Vložené obrazovky mají vlastní lištu, okraje řeší ony.
        contentWindowInsets = WindowInsets(0),
        bottomBar = {
            if (route == null || TopLevel.entries.any { it.route == route }) Column {
                val scheme = MaterialTheme.colorScheme
                HorizontalDivider(color = scheme.outlineVariant)
                NavigationBar(containerColor = scheme.surfaceContainerLow, tonalElevation = 0.dp) {
                    TopLevel.entries.filter { it != TopLevel.TASKS || showTasks || route == it.route }.forEach { item ->
                        NavigationBarItem(
                            selected = route == item.route, onClick = { nav.goTop(item.route) },
                            icon = { Icon(item.icon, null) }, label = {
                                // Vybranou záložku nerozliší jen barva.
                                Text(item.label, style = MaterialTheme.typography.labelSmall, fontWeight = if (route == item.route) FontWeight.Bold else null)
                            },
                            colors = NavigationBarItemDefaults.colors(
                                selectedIconColor = scheme.primary, selectedTextColor = scheme.primary, indicatorColor = scheme.surfaceContainerLow,
                                unselectedIconColor = scheme.onSurfaceVariant, unselectedTextColor = scheme.onSurfaceVariant,
                            ),
                        )
                    }
                }
            }
        },
    ) { padding ->
        NavHost(
            nav, startDestination = TopLevel.CALLS.route, modifier = Modifier.padding(padding).consumeWindowInsets(padding),
            enterTransition = { fadeIn(tween(180)) }, exitTransition = { fadeOut(tween(120)) },
        ) {
            composable(TopLevel.CALLS.route) {
                val vm = viewModel {
                    CallListViewModel(
                        container.callDao, container.database.transcriptDao(), container.database.summaryDao(),
                        container.settingsStore, container.azureStore, container.backupStore, container.database.backupDao(),
                        container.appSettings, container.direct.state.map { container.direct.isSetUp },
                        container.transcription::request, container.summaries::request, container.finalizeScheduler,
                        container.modelStore::isReady, container::levelsOf,
                    )
                }
                CallListScreen(vm, onOpenCall = { go("call/$it") }, onAsk = { go("ask") }, onFix = ::open)
            }
            composable("ask") {
                AskScreen(viewModel { AskViewModel(container.archive::ask) }, onOpen = { id, at -> go("call/$id" + at?.let { "?at=$it" }.orEmpty()) }, onBack = ::back)
            }
            composable("call/{id}?at={at}") { entry ->
                val id = entry.arguments?.getString("id")?.toLongOrNull() ?: return@composable
                val at = entry.arguments?.getString("at")?.toLongOrNull()
                val vm = viewModel(key = "call-$id") {
                    CallDetailViewModel(
                        id, container.callDao, container.storage, container.finalizeScheduler,
                        container.database.transcriptDao(), container.database.summaryDao(),
                        container.transcription::request, container.summaries::request, container.notifications::clearAll,
                        container.azureStore.settings,
                        container.transcription::requestInPhone, container.summaries::requestInPhone, container.modelStore::isReady, container::cancelWork, container::resumeWork, container.localRun,
                        container.database.contactSuggestionDao(),
                    )
                }
                // Klepnutí na upozornění vymění hovor ve stejné obrazovce; otevřené okno „Smazat“ nesmí přejít na jiný.
                key(id) { CallDetailScreen(vm, at, onOpenPerson = { go("person/$id") }, onSetUp = { open(SettingsPage.PROCESSING) }, onBack = ::back) }
            }
            composable("person/{id}") { entry ->
                val id = entry.arguments?.getString("id")?.toLongOrNull() ?: return@composable
                val vm = viewModel(key = "person-$id") {
                    PersonViewModel(
                        id, container.callDao, container.database.summaryDao(), container.database.transcriptDao(), container.contactRules,
                        container::levelsOf, container.azureStore.settings.map { it.transcribes },
                    )
                }
                PersonScreen(vm, onOpenCall = { go("call/$it") }, onBack = ::back)
            }
            composable(TopLevel.TASKS.route) {
                val summarizes by remember {
                    container.azureStore.settings.map { it.transcribes && it.canSummarize(container.modelStore::isReady) }.flowOn(Dispatchers.IO)
                }.collectAsStateWithLifecycle(true)
                TasksScreen(viewModel { TasksViewModel(container.database.summaryDao()) }, summarizes, onOpenCall = { go("call/$it") })
            }
            composable(TopLevel.SETTINGS.route) { SettingsScreen(container, ::open) }
            composable(SettingsPage.RECORDING.route) { RecordingPage(container.settingsStore, container.direct, ::open, ::back) }
            composable(SettingsPage.DIRECT.route) { DirectPage(container.direct, ::open, ::back) }
            composable(SettingsPage.PROCESSING.route) { ProcessingPage(container, ::open, ::back) }
            composable(SettingsPage.AZURE.route) {
                AzurePage(
                    container.azureStore,
                    check = { withContext(Dispatchers.IO) { checkConnection(container.transcriber, container.summarizer, it, container.context.cacheDir) } },
                    ::back,
                    onSecure = onSecure,
                )
            }
            composable(SettingsPage.OPENAI.route) {
                OpenAiPage(container.azureStore, check = { withContext(Dispatchers.IO) { container.luna.check(it) } }, ::back, onSecure = onSecure)
            }
            composable(SettingsPage.GEMINI.route) {
                GeminiPage(
                    container.azureStore,
                    check = { withContext(Dispatchers.IO) { checkTranscriber(container.gemini, it, container.context.cacheDir) } },
                    ::back,
                    onSecure = onSecure,
                )
            }
            composable(SettingsPage.BACKUP.route) {
                BackupPage(viewModel { BackupViewModel(container.backupStore, container.database.backupDao(), container.backup, container.restore, container.driveAuth) }, container.lock::expectReturn, ::back)
            }
            composable(SettingsPage.NOTICES.route) { NoticesPage(container.appSettings, container.reminders, ::back) }
            composable(SettingsPage.PRIVACY.route) { PrivacyPage(container, ::back) }
            composable(SettingsPage.MODELS.route) { ModelsPage(container, onBack = ::back) }
            composable(SettingsPage.SUMMARY_MODELS.route) { ModelsPage(container, forSummary = true, onBack = ::back) }
            composable(SettingsPage.PROFILE.route) { ProfilePage(container.azureStore, ::back) }
            composable(SettingsPage.LANGUAGE.route) { LanguagePage(::back) }
            composable(SettingsPage.PHONE.route) { SetupScreen(::back) }
            composable(SettingsPage.ABOUT.route) { AboutPage(::back) }
        }
    }
}

private fun NavHostController.goTop(route: String) = navigate(route) {
    popUpTo(graph.startDestinationId) { saveState = true }
    launchSingleTop = true
    restoreState = true
}
