package cz.hnizdil.callrecorder

import android.content.Intent
import android.os.Bundle
import android.view.View
import android.view.ViewTreeObserver
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.ui.Alignment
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
import cz.hnizdil.callrecorder.processing.checkConnection
import cz.hnizdil.callrecorder.processing.checkTranscriber
import cz.hnizdil.callrecorder.settings.AppSettings
import cz.hnizdil.callrecorder.ui.AppTheme
import cz.hnizdil.callrecorder.ui.LockScreen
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
import cz.hnizdil.callrecorder.ui.settings.NoticesPage
import cz.hnizdil.callrecorder.ui.settings.ModelsPage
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
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout

private sealed interface LockLoadState {
    data object Loading : LockLoadState
    data class Ready(val settings: AppSettings) : LockLoadState
    data object Failed : LockLoadState
}

class MainActivity : ComponentActivity() {
    /** Obrazovka, kterou má otevřít klepnutí na upozornění. */
    private val pendingRoute = mutableStateOf<String?>(null)
    private val lockLoadState = mutableStateOf<LockLoadState>(LockLoadState.Loading)
    private var settingsJob: Job? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        val splashScreen = installSplashScreen()
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        // Aplikace nemá žádné přihlašování; správce hesel by jen nabízel uložení klíčů ke službám.
        window.decorView.importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS
        val container = (application as CallRecorderApp).container
        // Úvodní obrazovka počká na načtení stavu zámku (s timeoutem), ať neproblikne obsah ani nezamrzne při I/O chybě.
        loadLockSettings(container)
        splashScreen.setKeepOnScreenCondition { lockLoadState.value is LockLoadState.Loading }
        if (savedInstanceState == null) {
            // Po otočení displeje zůstává otevřená stejná obrazovka, hovor z upozornění se znovu neotvírá.
            pendingRoute.value = intent.route()
        }
        // Navázání na rozpracované úlohy se spustí až po skutečném prvním vykreslení a i po obnově z ukončeného procesu.
        scheduleRecoveryAfterFirstDraw(container)
        setContent {
            AppTheme {
                Locked(container, lockLoadState, onRetry = { loadLockSettings(container) }) {
                    App(container, pendingRoute)
                }
            }
        }
    }

    private fun loadLockSettings(container: AppContainer) {
        settingsJob?.cancel()
        lockLoadState.value = LockLoadState.Loading
        settingsJob = lifecycleScope.launch {
            val initial = try {
                withTimeout(SETTINGS_LOAD_TIMEOUT_MS) { container.appSettings.current() }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                lockLoadState.value = LockLoadState.Failed
                return@launch
            }
            lockLoadState.value = LockLoadState.Ready(initial)
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                container.appSettings.settings
                    .catch { /* Při chybě ponechat poslední známý stav zámku, nikdy automaticky neodemknout. */ }
                    .collect { lockLoadState.value = LockLoadState.Ready(it) }
            }
        }
    }

    private fun scheduleRecoveryAfterFirstDraw(container: AppContainer) {
        val decor = window.decorView
        var dispatched = false
        decor.viewTreeObserver.addOnDrawListener(
            object : ViewTreeObserver.OnDrawListener {
                override fun onDraw() {
                    if (dispatched) return
                    dispatched = true
                    decor.post {
                        if (decor.viewTreeObserver.isAlive) decor.viewTreeObserver.removeOnDrawListener(this)
                        container.scheduleStartupRecovery()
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
    private fun Locked(
        container: AppContainer,
        state: State<LockLoadState>,
        onRetry: () -> Unit,
        content: @Composable () -> Unit,
    ) {
        when (val loaded = state.value) {
            LockLoadState.Loading -> return
            LockLoadState.Failed -> {
                LaunchedEffect(Unit) { setRecentsScreenshotEnabled(false) }
                Surface(Modifier.fillMaxSize()) {
                    Column(
                        Modifier.fillMaxSize().padding(24.dp),
                        verticalArrangement = Arrangement.spacedBy(16.dp, Alignment.CenterVertically),
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        Text("Nepodařilo se načíst nastavení zabezpečení.", style = MaterialTheme.typography.titleMedium)
                        Button(onRetry) { Text("Zkusit znovu") }
                    }
                }
                return
            }
            is LockLoadState.Ready -> {
                val settings = loaded.settings
                val screens = rememberSaveableStateHolder()
                // V přehledu spuštěných aplikací by jinak zůstal náhled přepisu.
                LaunchedEffect(settings.locked) { setRecentsScreenshotEnabled(!settings.locked) }
                if (settings.locked && !container.lock.unlocked) {
                    LockScreen {
                        // Bez zámku telefonu není čím uživatele ověřit; zrušit ho smí jen ten, kdo ho zná.
                        if (hasScreenLock) confirmOwner("Odemknout Call Recorder", container.lock::unlock) else container.lock.unlock()
                    }
                } else {
                    screens.SaveableStateProvider("app") { content() }
                }
            }
        }
    }

    override fun onResume() {
        super.onResume()
        // Přenos připojení z počítače (infra/pair-phone.ps1) jde jen do ladicí verze.
        if (!BuildConfig.DEBUG) return
        val container = (application as CallRecorderApp).container
        lifecycleScope.launch {
            val imported = withContext(Dispatchers.IO) { container.importAzureSettings() } ?: return@launch
            val message = if (imported) "Připojení k Azure je uložené" else "Připojení k Azure se nepodařilo převzít"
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
        /** Jméno stránky nastavení ([SettingsPage]). */
        const val EXTRA_PAGE = "page"
        /** Otevřít úkoly. */
        const val EXTRA_TASKS = "tasks"
        private const val SETTINGS_LOAD_TIMEOUT_MS = 3_000L
    }
}

private enum class TopLevel(val route: String, val label: String, val icon: ImageVector) {
    CALLS("calls", "Hovory", AppIcons.Phone),
    TASKS("tasks", "Úkoly", AppIcons.Tasks),
    SETTINGS("settings", "Nastavení", AppIcons.Settings),
}

@Composable
private fun App(container: AppContainer, pendingRoute: MutableState<String?>) {
    val nav = rememberNavController()
    val pending by pendingRoute
    LaunchedEffect(pending) {
        val target = pending ?: return@LaunchedEffect
        if (TopLevel.entries.any { it.route == target }) nav.goTop(target) else nav.navigate(target) { launchSingleTop = true }
        pendingRoute.value = null
    }
    // Když se jen nahrává, úkoly nevznikají; dřívější zůstanou po ruce.
    val showTasks by remember {
        combine(container.azureStore.settings, container.database.summaryDao().observeHasOpenTasks()) { settings, hasOpenTasks ->
            settings.transcribes || hasOpenTasks
        }
    }.collectAsStateWithLifecycle(true)
    val route = nav.currentBackStackEntryAsState().value?.destination?.route
    fun open(page: SettingsPage) = nav.navigate(page.route) { launchSingleTop = true }
    // Druhé klepnutí během přechodu by zavřelo i obrazovku pod tím.
    fun back() { if (nav.currentBackStackEntry?.lifecycle?.currentState == Lifecycle.State.RESUMED) nav.popBackStack() }
    Scaffold(
        // Vložené obrazovky mají vlastní lištu, okraje řeší ony.
        contentWindowInsets = WindowInsets(0),
        bottomBar = {
            if (route == null || TopLevel.entries.any { it.route == route }) Column {
                val scheme = MaterialTheme.colorScheme
                HorizontalDivider(color = scheme.outlineVariant)
                NavigationBar(containerColor = scheme.surface, tonalElevation = 0.dp) {
                    TopLevel.entries.filter { it != TopLevel.TASKS || showTasks }.forEach { item ->
                        NavigationBarItem(
                            selected = route == item.route, onClick = { nav.goTop(item.route) },
                            icon = { Icon(item.icon, null) }, label = { Text(item.label, style = MaterialTheme.typography.bodySmall) },
                            colors = NavigationBarItemDefaults.colors(
                                selectedIconColor = scheme.primary, selectedTextColor = scheme.primary, indicatorColor = scheme.surface,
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
                CallListScreen(vm, onOpenCall = { nav.navigate("call/$it") }, onAsk = { nav.navigate("ask") }, onFix = ::open)
            }
            composable("ask") {
                AskScreen(viewModel { AskViewModel(container.archive::ask) }, onOpen = { id, at -> nav.navigate("call/$id" + at?.let { "?at=$it" }.orEmpty()) }, onBack = ::back)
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
                    )
                }
                // Klepnutí na upozornění vymění hovor ve stejné obrazovce; otevřené okno „Smazat“ nesmí přejít na jiný.
                key(id) { CallDetailScreen(vm, at, onOpenPerson = { nav.navigate("person/$id") }, onBack = ::back) }
            }
            composable("person/{id}") { entry ->
                val id = entry.arguments?.getString("id")?.toLongOrNull() ?: return@composable
                val vm = viewModel(key = "person-$id") {
                    PersonViewModel(
                        id, container.callDao, container.database.summaryDao(), container.database.transcriptDao(), container.contactRules,
                        container::levelsOf,
                    )
                }
                PersonScreen(vm, onOpenCall = { nav.navigate("call/$it") }, onBack = ::back)
            }
            composable(TopLevel.TASKS.route) {
                TasksScreen(viewModel { TasksViewModel(container.database.summaryDao()) }, onOpenCall = { nav.navigate("call/$it") })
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
                )
            }
            composable(SettingsPage.GEMINI.route) {
                GeminiPage(
                    container.azureStore,
                    check = { withContext(Dispatchers.IO) { checkTranscriber(container.gemini, it, container.context.cacheDir) } },
                    ::back,
                )
            }
            composable(SettingsPage.BACKUP.route) {
                BackupPage(viewModel { BackupViewModel(container.backupStore, container.database.backupDao(), container.backup, container.restore, container.driveAuth) }, ::back)
            }
            composable(SettingsPage.NOTICES.route) { NoticesPage(container.appSettings, container.reminders, ::back) }
            composable(SettingsPage.PRIVACY.route) { PrivacyPage(container, ::back) }
            composable(SettingsPage.MODELS.route) { ModelsPage(container, ::back) }
            composable(SettingsPage.PROFILE.route) { ProfilePage(container.azureStore, ::back) }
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
